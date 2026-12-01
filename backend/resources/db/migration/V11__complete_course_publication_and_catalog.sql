-- Fase 3: clasificación, equipo docente, publicación y catálogo.
CREATE TABLE nexora.course_categories (
    id uuid PRIMARY KEY,
    label text NOT NULL UNIQUE
);
CREATE TABLE nexora.course_topics (
    id uuid PRIMARY KEY,
    label text NOT NULL UNIQUE
);
INSERT INTO nexora.course_categories VALUES
    ('10000000-0000-4000-8000-000000000001', 'Tecnología'),
    ('10000000-0000-4000-8000-000000000002', 'Negocio'),
    ('10000000-0000-4000-8000-000000000003', 'Desarrollo profesional');
INSERT INTO nexora.course_topics VALUES
    ('20000000-0000-4000-8000-000000000001', 'Programación'),
    ('20000000-0000-4000-8000-000000000002', 'Marketing'),
    ('20000000-0000-4000-8000-000000000003', 'Productividad');

ALTER TABLE nexora.courses
    DROP CONSTRAINT courses_status_valid,
    ADD CONSTRAINT courses_status_valid CHECK (status IN ('draft', 'published', 'archived')),
    ADD COLUMN visibility text NOT NULL DEFAULT 'private'
        CHECK (visibility IN ('public', 'unlisted', 'private')),
    ADD COLUMN category_id uuid REFERENCES nexora.course_categories(id),
    ADD COLUMN primary_trainer_id uuid,
    ADD COLUMN price_minor bigint NOT NULL DEFAULT 0 CHECK (price_minor >= 0),
    ADD COLUMN currency text NOT NULL DEFAULT 'EUR' CHECK (currency ~ '^[A-Z]{3}$'),
    ADD CONSTRAINT courses_primary_assignment_fkey FOREIGN KEY (id, primary_trainer_id)
        REFERENCES nexora.course_trainers(course_id, user_id),
    ADD CONSTRAINT published_courses_require_primary CHECK (status <> 'published' OR primary_trainer_id IS NOT NULL),
    ADD CONSTRAINT draft_courses_are_private CHECK (status <> 'draft' OR visibility = 'private');

CREATE TABLE nexora.course_topic_links (
    course_id uuid NOT NULL REFERENCES nexora.courses(id) ON DELETE CASCADE,
    topic_id uuid NOT NULL REFERENCES nexora.course_topics(id),
    PRIMARY KEY (course_id, topic_id)
);
ALTER TABLE nexora.course_topic_links ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE nexora.course_topic_links, nexora.course_categories, nexora.course_topics FROM PUBLIC;
GRANT SELECT ON TABLE nexora.course_categories, nexora.course_topics TO app_runtime;

CREATE INDEX courses_public_catalog_idx ON nexora.courses (id) WHERE status = 'published' AND visibility = 'public';
CREATE INDEX courses_public_company_idx ON nexora.courses (company_id, id) WHERE status = 'published' AND visibility = 'public';
CREATE INDEX courses_public_category_idx ON nexora.courses (category_id, id) WHERE status = 'published' AND visibility = 'public';
CREATE INDEX course_topic_links_topic_idx ON nexora.course_topic_links (topic_id, course_id);

-- Resolve and lock in company -> course order. The actor is always taken from the authenticated
-- transaction. Only the exact capabilities below cross the app_runtime RLS boundary.
CREATE FUNCTION nexora.lock_course_change(
    p_company uuid, p_course uuid, p_operation text, p_target uuid, p_category uuid, p_topics uuid[]
)
RETURNS TABLE (
    title text, course_status text, course_visibility text, category_id uuid, topic_ids uuid[],
    trainer_ids uuid[], primary_trainer_id uuid, actor_role text, actor_assigned boolean,
    references_available boolean, target_active boolean, primary_active boolean,
    price_minor bigint, currency text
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
    -- Reject outsiders before locking; re-check the membership under lock.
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
       (p_operation IN ('classify', 'publish', 'archive') AND member_role <> 'trainer') THEN RETURN; END IF;

    SELECT c.* INTO course_row FROM nexora.courses c
    WHERE c.company_id = p_company AND c.id = p_course FOR UPDATE;
    IF NOT FOUND THEN RETURN; END IF;
    IF p_operation IN ('classify', 'assign', 'remove', 'primary') AND course_row.status <> 'draft' THEN RETURN; END IF;

    SELECT EXISTS (SELECT 1 FROM nexora.course_trainers t WHERE t.course_id = p_course AND t.user_id = actor)
    INTO actor_is_assigned;
    IF member_role = 'trainer' AND NOT actor_is_assigned THEN RETURN; END IF;

    -- Lock relevant membership rows so eligibility remains valid until commit.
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
        course_row.price_minor, course_row.currency;
END;
$$;

CREATE FUNCTION nexora.apply_course_change(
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
            IF state.course_status <> 'draft' OR state.primary_trainer_id IS DISTINCT FROM actor
                OR NOT state.primary_active OR p_visibility IS NULL OR p_visibility NOT IN ('public', 'unlisted', 'private')
                OR p_price IS NULL OR p_price < 0 OR p_currency IS NULL OR p_currency !~ '^[A-Z]{3}$'
            THEN RETURN false; END IF;
            UPDATE nexora.courses SET status = 'published', visibility = p_visibility,
                price_minor = p_price, currency = p_currency WHERE id = p_course;
        WHEN 'archive' THEN
            IF state.course_status <> 'published' OR state.primary_trainer_id IS DISTINCT FROM actor
                OR NOT state.primary_active THEN RETURN false; END IF;
            UPDATE nexora.courses SET status = 'archived' WHERE id = p_course;
        ELSE RETURN false;
    END CASE;

    RETURN true;
END;
$$;

REVOKE ALL ON FUNCTION nexora.lock_course_change(uuid, uuid, text, uuid, uuid, uuid[]) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.apply_course_change(uuid, uuid, text, uuid, uuid, uuid[], text, bigint, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.lock_course_change(uuid, uuid, text, uuid, uuid, uuid[]) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.apply_course_change(uuid, uuid, text, uuid, uuid, uuid[], text, bigint, text) TO app_runtime;

-- The owner-backed barrier view exposes a fixed public projection, independent of user identity.
CREATE VIEW nexora.public_course_catalog WITH (security_barrier = true) AS
SELECT c.id, c.company_id, company.name AS company_name, c.title, c.category_id, c.price_minor, c.currency,
    ARRAY(SELECT l.topic_id FROM nexora.course_topic_links l WHERE l.course_id = c.id ORDER BY l.topic_id) AS topic_ids
FROM nexora.courses c
JOIN nexora.companies company ON company.id = c.company_id
WHERE c.status = 'published' AND c.visibility = 'public' AND company.status = 'active';

REVOKE ALL ON TABLE nexora.public_course_catalog FROM PUBLIC;
GRANT SELECT ON TABLE nexora.public_course_catalog TO app_runtime;
