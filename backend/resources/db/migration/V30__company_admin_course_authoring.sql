-- El organizador (company_admin) crea, edita y publica los cursos de su empresa sin validación previa.
-- Reglas explícitas: no se amplían is_active_company_trainer, is_course_moderator,
-- is_active_course_trainer ni can_read_course_syllabus, porque la comunidad y la tutoría siguen
-- siendo de los formadores asignados. El organizador no se asigna como formador al crear un borrador.
-- Un curso publicado puede quedar sin formador principal: la tutoría responde tutor_not_available.
-- Publicar exige que la revisión vigente (la de mayor número) tenga al menos una lección.

-- 1. Capacidades del organizador sobre los cursos de su empresa activa.
CREATE FUNCTION nexora.is_company_admin_of_course(p_course uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT nexora.current_user_id() IS NOT NULL AND EXISTS (
        SELECT 1
        FROM nexora.courses c
        JOIN nexora.companies co ON co.id = c.company_id AND co.status = 'active'
        JOIN nexora.company_memberships m ON m.company_id = c.company_id
            AND m.user_id = nexora.current_user_id() AND m.role = 'company_admin' AND m.status = 'active'
        WHERE c.id = p_course
    );
$$;

-- Escritura (título, temario, PDF): como can_author_course, solo con el curso sin archivar.
CREATE FUNCTION nexora.can_manage_company_course(p_course uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT nexora.is_company_admin_of_course(p_course) AND EXISTS (
        SELECT 1 FROM nexora.courses c WHERE c.id = p_course AND c.status IN ('draft', 'published')
    );
$$;

REVOKE ALL ON FUNCTION nexora.is_company_admin_of_course(uuid), nexora.can_manage_company_course(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.is_company_admin_of_course(uuid), nexora.can_manage_company_course(uuid) TO app_runtime;

-- 2. Borradores: los crea un formador o un organizador activo; el organizador los ve y renombra.
DROP POLICY courses_select_own_draft ON nexora.courses;
CREATE POLICY courses_select_own_draft ON nexora.courses
    FOR SELECT TO app_runtime
    USING (
        created_by = nexora.current_user_id()
        AND status = 'draft'
        AND (nexora.is_active_company_trainer(company_id) OR nexora.is_active_company_admin(company_id))
    );

DROP POLICY courses_insert_own_draft ON nexora.courses;
CREATE POLICY courses_insert_own_draft ON nexora.courses
    FOR INSERT TO app_runtime
    WITH CHECK (
        created_by = nexora.current_user_id()
        AND status = 'draft'
        AND (nexora.is_active_company_trainer(company_id) OR nexora.is_active_company_admin(company_id))
    );

CREATE POLICY courses_select_company_admin_draft ON nexora.courses
    FOR SELECT TO app_runtime
    USING (status = 'draft' AND nexora.is_active_company_admin(company_id));

CREATE POLICY courses_update_title_company_admin_draft ON nexora.courses
    FOR UPDATE TO app_runtime
    USING (status = 'draft' AND nexora.is_active_company_admin(company_id))
    WITH CHECK (status = 'draft' AND nexora.is_active_company_admin(company_id));

-- 3. Temario: el organizador lo lee (también archivado, en solo lectura) y publica revisiones.
DROP POLICY course_revisions_select ON nexora.course_revisions;
CREATE POLICY course_revisions_select ON nexora.course_revisions FOR SELECT TO app_runtime
    USING (nexora.can_read_course_syllabus(course_id) OR nexora.is_company_admin_of_course(course_id));
DROP POLICY course_revisions_insert ON nexora.course_revisions;
CREATE POLICY course_revisions_insert ON nexora.course_revisions FOR INSERT TO app_runtime
    WITH CHECK (published_by = nexora.current_user_id()
        AND (nexora.can_author_course(course_id) OR nexora.can_manage_company_course(course_id)));
DROP POLICY revision_modules_select ON nexora.revision_modules;
CREATE POLICY revision_modules_select ON nexora.revision_modules FOR SELECT TO app_runtime
    USING (nexora.can_read_course_syllabus(nexora.revision_course(revision_id))
        OR nexora.is_company_admin_of_course(nexora.revision_course(revision_id)));
DROP POLICY revision_modules_insert ON nexora.revision_modules;
CREATE POLICY revision_modules_insert ON nexora.revision_modules FOR INSERT TO app_runtime
    WITH CHECK (nexora.can_author_course(nexora.revision_course(revision_id))
        OR nexora.can_manage_company_course(nexora.revision_course(revision_id)));
DROP POLICY revision_lessons_select ON nexora.revision_lessons;
CREATE POLICY revision_lessons_select ON nexora.revision_lessons FOR SELECT TO app_runtime
    USING (nexora.can_read_course_syllabus(nexora.revision_course(revision_id))
        OR nexora.is_company_admin_of_course(nexora.revision_course(revision_id)));
DROP POLICY revision_lessons_insert ON nexora.revision_lessons;
CREATE POLICY revision_lessons_insert ON nexora.revision_lessons FOR INSERT TO app_runtime
    WITH CHECK (nexora.can_author_course(nexora.revision_course(revision_id))
        OR nexora.can_manage_company_course(nexora.revision_course(revision_id)));

-- Mismo contrato que V14; assigned_active_trainer significa ahora «puede editar el temario».
CREATE OR REPLACE FUNCTION nexora.lock_course_authoring(p_company uuid, p_course uuid)
RETURNS TABLE (course_status text, assigned_active_trainer boolean, latest_revision integer)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
BEGIN
    IF nexora.current_user_id() IS NULL OR NOT nexora.is_active_company_member(p_company) THEN RETURN; END IF;
    PERFORM 1 FROM nexora.companies co WHERE co.id = p_company FOR SHARE;
    RETURN QUERY
    SELECT c.status, nexora.can_author_course(c.id) OR nexora.can_manage_company_course(c.id),
        (SELECT max(r.number) FROM nexora.course_revisions r WHERE r.course_id = c.id)
    FROM nexora.courses c
    WHERE c.id = p_course AND c.company_id = p_company
    FOR UPDATE OF c;
END;
$$;

-- PDF de lecciones: el organizador puede adjuntarlos como el formador asignado (copia de V16).
CREATE OR REPLACE FUNCTION nexora.private_media_course(p_scope text, p_target uuid, p_seq integer, p_write boolean)
RETURNS uuid LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    actor uuid := nexora.current_user_id();
    permitted_course uuid;
BEGIN
    IF actor IS NULL THEN RETURN NULL; END IF;
    IF p_scope = 'lesson' AND p_seq = 0 THEN
        SELECT r.course_id INTO permitted_course
        FROM nexora.revision_lessons l
        JOIN nexora.course_revisions r ON r.id = l.revision_id
        WHERE l.id = p_target AND (
            nexora.can_author_course(r.course_id)
            OR nexora.can_manage_company_course(r.course_id)
            OR (NOT p_write AND EXISTS (
                SELECT 1 FROM nexora.enrollment_revisions er JOIN nexora.enrollments e ON e.id = er.enrollment_id
                WHERE er.revision_id = r.id AND e.user_id = actor AND e.status = 'active'
            ))
        );
    ELSIF p_scope = 'community' AND p_seq = 0 THEN
        SELECT i.course_id INTO permitted_course FROM nexora.community_items i
        WHERE i.id = p_target AND i.status = 'visible' AND CASE WHEN p_write
            THEN i.author_id = actor AND nexora.can_write_community(i.course_id)
            ELSE nexora.can_read_community(i.course_id) END;
    ELSIF p_scope = 'message' AND p_seq > 0 THEN
        SELECT v.course_id INTO permitted_course
        FROM nexora.tutor_messages m JOIN nexora.tutor_conversations v ON v.id = m.conversation_id
        WHERE v.id = p_target AND m.seq = p_seq AND CASE WHEN p_write
            THEN m.sender_id = actor AND nexora.can_write_conversation(v.id)
            ELSE nexora.can_read_conversation(v.id) END;
    END IF;
    RETURN permitted_course;
END;
$$;

-- 4. Revisión vigente utilizable: la de mayor número tiene al menos una lección.
CREATE FUNCTION nexora.latest_revision_usable(p_course uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT EXISTS (
        SELECT 1 FROM nexora.revision_lessons l
        WHERE l.revision_id = (
            SELECT r.id FROM nexora.course_revisions r WHERE r.course_id = p_course ORDER BY r.number DESC LIMIT 1
        )
    );
$$;
REVOKE ALL ON FUNCTION nexora.latest_revision_usable(uuid) FROM PUBLIC, anon, authenticated, app_runtime, app_platform;

-- 5. Publicación sin formador principal obligatorio.
ALTER TABLE nexora.courses DROP CONSTRAINT published_courses_require_primary;

-- Cambia el tipo de retorno (latest_revision_usable): hay que recrearla.
DROP FUNCTION nexora.lock_course_change(uuid, uuid, text, uuid, uuid, uuid[]);
CREATE FUNCTION nexora.lock_course_change(
    p_company uuid, p_course uuid, p_operation text, p_target uuid, p_category uuid, p_topics uuid[]
)
RETURNS TABLE (
    title text, course_status text, course_visibility text, category_id uuid, topic_ids uuid[],
    trainer_ids uuid[], primary_trainer_id uuid, actor_role text, actor_assigned boolean,
    references_available boolean, target_active boolean, primary_active boolean,
    price_minor bigint, currency text, latest_revision_usable boolean
)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    actor uuid := nexora.current_user_id();
    member_role text;
    actor_is_assigned boolean;
    course_row nexora.courses%ROWTYPE;
BEGIN
    IF actor IS NULL OR p_operation IS NULL OR p_operation NOT IN ('classify', 'assign', 'remove', 'primary', 'publish', 'archive') THEN
        RETURN;
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM nexora.company_memberships m
        WHERE m.company_id = p_company AND m.user_id = actor AND m.status = 'active'
    ) THEN RETURN; END IF;
    PERFORM 1 FROM nexora.companies c WHERE c.id = p_company AND c.status = 'active' FOR UPDATE;
    IF NOT FOUND THEN RETURN; END IF;

    SELECT m.role INTO member_role FROM nexora.company_memberships m
    WHERE m.company_id = p_company AND m.user_id = actor AND m.status = 'active' FOR SHARE;
    IF NOT FOUND OR
       (p_operation IN ('assign', 'remove', 'primary') AND member_role <> 'company_admin') OR
       (p_operation IN ('classify', 'publish', 'archive') AND member_role NOT IN ('trainer', 'company_admin')) THEN RETURN; END IF;

    SELECT c.* INTO course_row FROM nexora.courses c
    WHERE c.company_id = p_company AND c.id = p_course FOR UPDATE;
    IF NOT FOUND THEN RETURN; END IF;
    IF p_operation IN ('classify', 'remove') AND course_row.status <> 'draft' THEN RETURN; END IF;
    IF p_operation IN ('assign', 'primary') AND course_row.status NOT IN ('draft', 'published') THEN RETURN; END IF;

    SELECT EXISTS (SELECT 1 FROM nexora.course_trainers t WHERE t.course_id = p_course AND t.user_id = actor)
    INTO actor_is_assigned;
    IF member_role = 'trainer' AND NOT actor_is_assigned THEN RETURN; END IF;

    PERFORM 1 FROM nexora.company_memberships m
    WHERE m.company_id = p_company AND m.user_id IN (p_target, course_row.primary_trainer_id)
    ORDER BY m.user_id FOR SHARE;

    RETURN QUERY SELECT course_row.title, course_row.status, course_row.visibility, course_row.category_id,
        ARRAY(SELECT l.topic_id FROM nexora.course_topic_links l WHERE l.course_id = p_course ORDER BY l.topic_id),
        ARRAY(SELECT t.user_id FROM nexora.course_trainers t WHERE t.course_id = p_course ORDER BY t.user_id),
        course_row.primary_trainer_id, member_role, actor_is_assigned,
        (p_category IS NULL OR EXISTS (SELECT 1 FROM nexora.course_categories cat WHERE cat.id = p_category))
        AND NOT EXISTS (
            SELECT 1 FROM unnest(p_topics) AS item(id)
            WHERE NOT EXISTS (SELECT 1 FROM nexora.course_topics topic WHERE topic.id = item.id)
        ),
        EXISTS (SELECT 1 FROM nexora.company_memberships m WHERE m.company_id = p_company
            AND m.user_id = p_target AND m.status = 'active' AND m.role = 'trainer'),
        EXISTS (SELECT 1 FROM nexora.company_memberships m WHERE m.company_id = p_company
            AND m.user_id = course_row.primary_trainer_id AND m.status = 'active' AND m.role = 'trainer'),
        course_row.price_minor, course_row.currency,
        nexora.latest_revision_usable(p_course);
END;
$$;

CREATE OR REPLACE FUNCTION nexora.apply_course_change(
    p_company uuid, p_course uuid, p_operation text, p_target uuid, p_category uuid, p_topics uuid[],
    p_visibility text, p_price bigint, p_currency text
)
RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    state record;
    actor uuid := nexora.current_user_id();
BEGIN
    SELECT * INTO state FROM nexora.lock_course_change(p_company, p_course, p_operation, p_target, p_category, p_topics);
    IF NOT FOUND THEN RETURN false; END IF;

    CASE p_operation
        WHEN 'classify' THEN
            IF NOT state.references_available OR p_topics IS NULL OR cardinality(p_topics) > 100 THEN RETURN false; END IF;
            UPDATE nexora.courses SET category_id = p_category WHERE id = p_course;
            DELETE FROM nexora.course_topic_links WHERE course_id = p_course;
            INSERT INTO nexora.course_topic_links (course_id, topic_id)
                SELECT p_course, id FROM (SELECT DISTINCT unnest(p_topics) AS id) AS unique_topics;
        WHEN 'assign' THEN
            IF NOT state.target_active THEN RETURN false; END IF;
            INSERT INTO nexora.course_trainers (course_id, company_id, user_id)
                VALUES (p_course, p_company, p_target) ON CONFLICT (course_id, user_id) DO NOTHING;
        WHEN 'remove' THEN
            UPDATE nexora.courses SET primary_trainer_id = NULL WHERE id = p_course AND primary_trainer_id = p_target;
            DELETE FROM nexora.course_trainers WHERE course_id = p_course AND user_id = p_target;
        WHEN 'primary' THEN
            IF NOT state.target_active OR NOT (p_target = ANY(state.trainer_ids)) THEN RETURN false; END IF;
            UPDATE nexora.courses SET primary_trainer_id = p_target WHERE id = p_course;
        WHEN 'publish' THEN
            IF state.course_status <> 'draft' OR NOT state.latest_revision_usable
                OR p_visibility IS NULL OR p_visibility NOT IN ('public', 'unlisted', 'private')
                OR p_price IS NULL OR p_price < 0 OR p_currency IS NULL OR p_currency !~ '^[A-Z]{3}$'
            THEN RETURN false; END IF;
            -- El formador solo publica como principal activo; el organizador no necesita principal.
            IF state.actor_role = 'trainer' AND (state.primary_trainer_id IS DISTINCT FROM actor OR NOT state.primary_active)
            THEN RETURN false; END IF;
            UPDATE nexora.courses SET status = 'published', visibility = p_visibility,
                price_minor = p_price, currency = p_currency WHERE id = p_course;
        WHEN 'archive' THEN
            IF state.course_status <> 'published' THEN RETURN false; END IF;
            IF state.actor_role = 'trainer' AND (state.primary_trainer_id IS DISTINCT FROM actor OR NOT state.primary_active)
            THEN RETURN false; END IF;
            UPDATE nexora.courses SET status = 'archived' WHERE id = p_course;
        ELSE RETURN false;
    END CASE;

    RETURN true;
END;
$$;

REVOKE ALL ON FUNCTION nexora.lock_course_change(uuid, uuid, text, uuid, uuid, uuid[]) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.lock_course_change(uuid, uuid, text, uuid, uuid, uuid[]) TO app_runtime;

-- 6. Publicación global con la misma exigencia de temario (copia de V22 con la comprobación añadida).
CREATE OR REPLACE FUNCTION nexora_platform.change_admin_course(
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
    -- Misma regla que la publicación de la empresa: la revisión vigente debe tener lecciones.
    IF p_operation = 'publish' AND NOT nexora.latest_revision_usable(p_course) THEN
        RETURN 'course_revision_required';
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
