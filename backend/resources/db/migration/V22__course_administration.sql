-- The inventory is private. Both entry points expose explicit, different scopes.
CREATE VIEW nexora.course_admin_inventory AS
SELECT c.id, c.company_id, co.name AS company_name, co.status AS company_status,
       c.title, c.status, c.visibility, c.category_id, c.primary_trainer_id, c.price_minor, c.currency,
       ARRAY(SELECT l.topic_id FROM nexora.course_topic_links l WHERE l.course_id = c.id ORDER BY l.topic_id) AS topic_ids,
       ARRAY(SELECT t.user_id FROM nexora.course_trainers t WHERE t.course_id = c.id ORDER BY t.user_id) AS trainer_ids,
       EXISTS (
           SELECT 1 FROM nexora.company_memberships m
           WHERE m.company_id = c.company_id AND m.user_id = c.primary_trainer_id
             AND m.role = 'trainer' AND m.status = 'active'
       ) AS primary_active
FROM nexora.courses c JOIN nexora.companies co ON co.id = c.company_id;
REVOKE ALL ON nexora.course_admin_inventory FROM PUBLIC, anon, authenticated, app_runtime, app_platform;

CREATE FUNCTION nexora.list_staff_courses(p_company uuid, p_search text, p_limit integer, p_offset integer)
RETURNS TABLE (course nexora.course_admin_inventory, actor_role text)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT c, m.role
    FROM nexora.course_admin_inventory c
    JOIN nexora.company_memberships m ON m.company_id = c.company_id
        AND m.user_id = nexora.current_user_id() AND m.status = 'active'
    WHERE c.company_status = 'active' AND (p_company IS NULL OR c.company_id = p_company)
        AND (m.role = 'company_admin' OR (m.role = 'trainer' AND EXISTS (
            SELECT 1 FROM nexora.course_trainers t WHERE t.course_id = c.id AND t.user_id = m.user_id
        )))
        AND (p_search IS NULL OR strpos(lower(c.title), lower(p_search)) > 0
                              OR strpos(lower(c.company_name), lower(p_search)) > 0)
    ORDER BY c.id
    LIMIT least(101, greatest(0, coalesce(p_limit, 0))) OFFSET least(10000, greatest(0, coalesce(p_offset, 0)));
$$;

CREATE FUNCTION nexora.list_course_admin_trainers(p_company uuid, p_limit integer, p_offset integer)
RETURNS TABLE (id uuid, display_name text)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT m.user_id, p.display_name
    FROM nexora.company_memberships m JOIN nexora.profiles p ON p.id = m.user_id
    WHERE m.company_id = p_company AND nexora.is_active_company_admin(p_company)
        AND m.role = 'trainer' AND m.status = 'active'
    ORDER BY p.display_name, m.user_id
    LIMIT least(101, greatest(0, coalesce(p_limit, 0))) OFFSET least(10000, greatest(0, coalesce(p_offset, 0)));
$$;

CREATE FUNCTION nexora_platform.list_admin_courses(p_company uuid, p_search text, p_limit integer, p_offset integer)
RETURNS SETOF nexora.course_admin_inventory
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT c.* FROM nexora.course_admin_inventory c
    WHERE (p_company IS NULL OR c.company_id = p_company)
      AND (p_search IS NULL OR strpos(lower(c.title), lower(p_search)) > 0
                            OR strpos(lower(c.company_name), lower(p_search)) > 0)
    ORDER BY c.id
    LIMIT least(101, greatest(0, coalesce(p_limit, 0))) OFFSET least(10000, greatest(0, coalesce(p_offset, 0)));
$$;

CREATE FUNCTION nexora_platform.change_admin_course(
    p_actor uuid, p_company uuid, p_course uuid, p_operation text, p_title text, p_visibility text,
    p_price bigint, p_currency text, p_category uuid, p_topics uuid[], p_modules jsonb, p_correlation text
) RETURNS text
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    current_course nexora.courses%ROWTYPE;
    revision_id uuid;
    revision_number integer;
    module jsonb;
BEGIN
    IF p_actor IS NULL OR p_operation IS NULL OR p_operation NOT IN ('rename', 'classify', 'revise', 'publish', 'archive') THEN
        RETURN 'invalid_course_change';
    END IF;
    -- Same lock order as tenant course mutations.
    PERFORM 1 FROM nexora.companies co WHERE co.id = p_company AND co.status = 'active' FOR UPDATE;
    IF NOT FOUND THEN RETURN 'course_not_found'; END IF;
    SELECT c.* INTO current_course FROM nexora.courses c
    WHERE c.company_id = p_company AND c.id = p_course FOR UPDATE;
    IF NOT FOUND THEN RETURN 'course_not_found'; END IF;

    IF p_operation IN ('rename', 'classify', 'publish') AND current_course.status <> 'draft' THEN
        RETURN 'course_not_draft';
    END IF;
    IF p_operation = 'archive' AND current_course.status <> 'published' THEN
        RETURN 'course_not_published';
    END IF;
    IF p_operation = 'revise' AND current_course.status = 'archived' THEN
        RETURN 'course_archived';
    END IF;
    IF p_operation IN ('publish', 'archive') THEN
        PERFORM 1 FROM nexora.company_memberships m
        WHERE m.company_id = p_company AND m.user_id = current_course.primary_trainer_id
            AND m.status = 'active' AND m.role = 'trainer' FOR SHARE;
        IF NOT FOUND THEN RETURN 'active_primary_trainer_required'; END IF;
    END IF;

    CASE p_operation
        WHEN 'rename' THEN
            IF p_title IS NULL OR char_length(btrim(p_title)) NOT BETWEEN 1 AND 160 THEN
                RETURN 'invalid_course_change';
            END IF;
            UPDATE nexora.courses SET title = btrim(p_title) WHERE id = p_course;
        WHEN 'classify' THEN
            IF p_topics IS NULL OR cardinality(p_topics) > 100
                OR (p_category IS NOT NULL AND NOT EXISTS (SELECT 1 FROM nexora.course_categories WHERE id = p_category))
                OR EXISTS (SELECT FROM unnest(p_topics) t(id) WHERE NOT EXISTS (SELECT 1 FROM nexora.course_topics WHERE id = t.id)) THEN
                RETURN 'invalid_classification';
            END IF;
            UPDATE nexora.courses SET category_id = p_category WHERE id = p_course;
            DELETE FROM nexora.course_topic_links WHERE course_id = p_course;
            INSERT INTO nexora.course_topic_links (course_id, topic_id)
                SELECT DISTINCT p_course, id FROM unnest(p_topics) t(id);
        WHEN 'revise' THEN
            IF NOT EXISTS (SELECT 1 FROM nexora.profiles WHERE id = p_actor) THEN
                RETURN 'platform_profile_required';
            END IF;
            IF jsonb_typeof(p_modules) IS DISTINCT FROM 'array' OR octet_length(p_modules::text) > 2097152 THEN
                RETURN 'invalid_course_change';
            END IF;
            IF jsonb_array_length(p_modules) NOT BETWEEN 1 AND 50 OR EXISTS (
                SELECT FROM jsonb_array_elements(p_modules) m WHERE jsonb_typeof(m->'lessons') IS DISTINCT FROM 'array'
            ) THEN RETURN 'invalid_course_change'; END IF;
            IF (SELECT sum(jsonb_array_length(m->'lessons')) FROM jsonb_array_elements(p_modules) m) NOT BETWEEN 1 AND 500 THEN
                RETURN 'invalid_course_change';
            END IF;

            revision_id := gen_random_uuid();
            SELECT coalesce(max(number), 0) + 1 INTO revision_number FROM nexora.course_revisions WHERE course_id = p_course;
            INSERT INTO nexora.course_revisions (id, course_id, number, published_by)
                VALUES (revision_id, p_course, revision_number, p_actor);
            FOR module IN SELECT value FROM jsonb_array_elements(p_modules) LOOP
                INSERT INTO nexora.revision_modules (id, revision_id, position, title)
                    VALUES ((module->>'id')::uuid, revision_id, (module->>'position')::int, module->>'title');
                INSERT INTO nexora.revision_lessons (
                    id, revision_id, module_id, activity_key, position, title, kind, body, resource_url, prerequisite_key, exercise
                )
                    SELECT (l->>'id')::uuid, revision_id, (module->>'id')::uuid, l->>'activityKey', (l->>'position')::int,
                        l->>'title', lower(l->>'kind'), l->>'body', l->>'resourceUrl', l->>'prerequisiteKey', nullif(l->'exercise', 'null'::jsonb)
                    FROM jsonb_array_elements(module->'lessons') l ORDER BY (l->>'position')::int;
            END LOOP;
        WHEN 'publish' THEN
            IF p_visibility IS NULL OR p_visibility NOT IN ('public', 'private', 'unlisted')
                OR p_price IS NULL OR p_price < 0 OR p_currency IS NULL OR p_currency !~ '^[A-Z]{3}$' THEN
                RETURN 'invalid_course_change';
            END IF;
            UPDATE nexora.courses SET status = 'published', visibility = p_visibility,
                price_minor = p_price, currency = p_currency WHERE id = p_course;
        WHEN 'archive' THEN
            UPDATE nexora.courses SET status = 'archived' WHERE id = p_course;
    END CASE;
    INSERT INTO nexora.audit_events (actor_user_id, company_id, action, target_type, target_id, outcome, correlation_id)
    VALUES (p_actor, p_company, 'platform.course.' || p_operation, 'course', p_course::text,
            'succeeded', nullif(btrim(left(p_correlation, 64)), ''));
    RETURN 'ok';
END;
$$;

REVOKE ALL ON FUNCTION nexora.list_staff_courses(uuid, text, integer, integer),
    nexora.list_course_admin_trainers(uuid, integer, integer) FROM PUBLIC, anon, authenticated, app_platform;
GRANT EXECUTE ON FUNCTION nexora.list_staff_courses(uuid, text, integer, integer),
    nexora.list_course_admin_trainers(uuid, integer, integer) TO app_runtime;
REVOKE ALL ON FUNCTION nexora_platform.list_admin_courses(uuid, text, integer, integer),
    nexora_platform.change_admin_course(uuid, uuid, uuid, text, text, text, bigint, text, uuid, uuid[], jsonb, text)
    FROM PUBLIC, anon, authenticated, app_runtime;
GRANT EXECUTE ON FUNCTION nexora_platform.list_admin_courses(uuid, text, integer, integer),
    nexora_platform.change_admin_course(uuid, uuid, uuid, text, text, text, bigint, text, uuid, uuid[], jsonb, text) TO app_platform;
