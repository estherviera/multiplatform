-- Fase 3 v1.9: edición del título solo por formadores activos asignados.
-- La política SELECT de V9 sigue permitiendo al creador insertar su primera asignación.

GRANT SELECT (course_id, company_id, user_id) ON TABLE nexora.course_trainers TO app_runtime;
GRANT SELECT (title), UPDATE (title) ON TABLE nexora.courses TO app_runtime;

CREATE POLICY course_trainers_select_own_active
    ON nexora.course_trainers FOR SELECT TO app_runtime
    USING (
        user_id = nexora.current_user_id()
        AND nexora.is_active_company_trainer(company_id)
    );

CREATE FUNCTION nexora.is_assigned_active_course_trainer(target_company_id uuid, target_course_id uuid)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY INVOKER
SET search_path = pg_catalog
AS $$
    SELECT EXISTS (
        SELECT 1
        FROM nexora.course_trainers AS assignment
        WHERE assignment.company_id = target_company_id
          AND assignment.course_id = target_course_id
          AND assignment.user_id = nexora.current_user_id()
    );
$$;

REVOKE ALL ON FUNCTION nexora.is_assigned_active_course_trainer(uuid, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.is_assigned_active_course_trainer(uuid, uuid) TO app_runtime;

CREATE POLICY courses_select_assigned_draft
    ON nexora.courses FOR SELECT TO app_runtime
    USING (status = 'draft' AND nexora.is_assigned_active_course_trainer(company_id, id));

CREATE POLICY courses_update_title_assigned_draft
    ON nexora.courses FOR UPDATE TO app_runtime
    USING (status = 'draft' AND nexora.is_assigned_active_course_trainer(company_id, id))
    WITH CHECK (status = 'draft' AND nexora.is_assigned_active_course_trainer(company_id, id));
