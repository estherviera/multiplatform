-- Fase 3 (corrección): un curso publicado cuyo formador principal deja de estar activo quedaba
-- bloqueado, porque solo el principal puede archivar y la sustitución del principal estaba limitada
-- a borradores. La administración de la empresa puede ahora asignar formadores y sustituir al
-- principal también en cursos publicados. Clasificar y retirar formadores siguen limitados a borradores.

CREATE OR REPLACE FUNCTION nexora.lock_course_change(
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
        course_row.price_minor, course_row.currency;
END;
$$;

REVOKE ALL ON FUNCTION nexora.lock_course_change(uuid, uuid, text, uuid, uuid, uuid[]) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.lock_course_change(uuid, uuid, text, uuid, uuid, uuid[]) TO app_runtime;
