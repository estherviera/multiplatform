-- Fase 3: borradores y primera asignación de formador.

CREATE TABLE nexora.courses (
    id uuid PRIMARY KEY,
    company_id uuid NOT NULL REFERENCES nexora.companies(id) ON DELETE RESTRICT,
    created_by uuid NOT NULL DEFAULT nexora.current_user_id(),
    title text NOT NULL,
    status text NOT NULL DEFAULT 'draft',
    CONSTRAINT courses_company_id_unique UNIQUE (company_id, id),
    CONSTRAINT courses_creator_membership_fkey FOREIGN KEY (company_id, created_by)
        REFERENCES nexora.company_memberships(company_id, user_id) ON DELETE RESTRICT,
    CONSTRAINT courses_title_valid CHECK (title <> '' AND title = btrim(title)),
    CONSTRAINT courses_status_valid CHECK (status = 'draft')
);

CREATE TABLE nexora.course_trainers (
    course_id uuid NOT NULL,
    company_id uuid NOT NULL,
    user_id uuid NOT NULL,
    CONSTRAINT course_trainers_pkey PRIMARY KEY (course_id, user_id),
    CONSTRAINT course_trainers_course_fkey FOREIGN KEY (company_id, course_id)
        REFERENCES nexora.courses(company_id, id) ON DELETE RESTRICT,
    CONSTRAINT course_trainers_membership_fkey FOREIGN KEY (company_id, user_id)
        REFERENCES nexora.company_memberships(company_id, user_id) ON DELETE RESTRICT
);

CREATE INDEX idx_course_trainers_membership
    ON nexora.course_trainers (company_id, user_id);

ALTER TABLE nexora.courses ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.course_trainers ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON TABLE nexora.courses, nexora.course_trainers FROM PUBLIC, app_runtime;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON TABLE nexora.courses, nexora.course_trainers FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON TABLE nexora.courses, nexora.course_trainers FROM authenticated;
    END IF;
END;
$$;

-- Reuses the existing membership RLS, which excludes inactive companies and memberships.
CREATE FUNCTION nexora.is_active_company_trainer(target_company_id uuid)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY INVOKER
SET search_path = pg_catalog
AS $$
    SELECT EXISTS (
        SELECT 1
        FROM nexora.company_memberships AS membership
        WHERE membership.company_id = target_company_id
          AND membership.user_id = nexora.current_user_id()
          AND membership.role = 'trainer'
          AND membership.status = 'active'
    );
$$;

REVOKE ALL ON FUNCTION nexora.is_active_company_trainer(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.is_active_company_trainer(uuid) TO app_runtime;

GRANT SELECT (id, company_id, created_by, status) ON TABLE nexora.courses TO app_runtime;
GRANT INSERT (id, company_id, title, status) ON TABLE nexora.courses TO app_runtime;
GRANT INSERT (course_id, company_id, user_id) ON TABLE nexora.course_trainers TO app_runtime;

CREATE POLICY courses_select_own_draft ON nexora.courses
    FOR SELECT TO app_runtime
    USING (
        created_by = nexora.current_user_id()
        AND status = 'draft'
        AND nexora.is_active_company_trainer(company_id)
    );

CREATE POLICY courses_insert_own_draft ON nexora.courses
    FOR INSERT TO app_runtime
    WITH CHECK (
        created_by = nexora.current_user_id()
        AND status = 'draft'
        AND nexora.is_active_company_trainer(company_id)
    );

-- The current increment only allows the creator to assign themselves to their own draft.
CREATE POLICY course_trainers_insert_creator ON nexora.course_trainers
    FOR INSERT TO app_runtime
    WITH CHECK (
        user_id = nexora.current_user_id()
        AND EXISTS (
            SELECT 1
            FROM nexora.courses AS course
            WHERE course.company_id = course_trainers.company_id
              AND course.id = course_trainers.course_id
              AND course.created_by = course_trainers.user_id
              AND course.status = 'draft'
        )
    );
