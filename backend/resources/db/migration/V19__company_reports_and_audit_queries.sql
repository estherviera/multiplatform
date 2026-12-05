-- Fase 8 · Incremento 8B: informes académicos de solo lectura por empresa/curso con auditoría
-- durable automática y consultas acotadas de nexora.audit_events bajo RLS (T19).
-- Aditiva sobre V1–V18.

CREATE INDEX IF NOT EXISTS idx_enrollments_course_created
    ON nexora.enrollments (course_id, created_at DESC, id ASC);

CREATE INDEX IF NOT EXISTS idx_lesson_completions_enrollment
    ON nexora.lesson_completions (enrollment_id, revision_id);

CREATE INDEX IF NOT EXISTS idx_exercise_attempts_enrollment_lesson
    ON nexora.exercise_attempts (enrollment_id, lesson_id, score_percent DESC);

-- Verifica pertenencia de un curso a una empresa activa, solo visible para miembros activos de esa empresa.
CREATE FUNCTION nexora.course_exists_in_company(
    p_company_id uuid,
    p_course_id uuid
)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
    SELECT p_company_id IS NOT NULL
       AND p_course_id IS NOT NULL
       AND nexora.is_active_company_member(p_company_id)
       AND EXISTS (
           SELECT 1
           FROM nexora.courses c
           WHERE c.id = p_course_id
             AND c.company_id = p_company_id
       );
$$;

-- Autorización de informes de progreso por curso: company_admin activo de la empresa
-- o formador activo asignado expresamente a ese curso.
CREATE FUNCTION nexora.can_read_course_report(
    p_company_id uuid,
    p_course_id uuid
)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
    SELECT nexora.current_user_id() IS NOT NULL
       AND nexora.course_exists_in_company(p_company_id, p_course_id)
       AND (
           nexora.is_active_company_admin(p_company_id)
           OR EXISTS (
               SELECT 1
               FROM nexora.company_memberships m
               JOIN nexora.course_trainers t
                 ON t.company_id = m.company_id
                AND t.user_id = m.user_id
               WHERE m.company_id = p_company_id
                 AND m.user_id = nexora.current_user_id()
                 AND m.role = 'trainer'
                 AND m.status = 'active'
                 AND t.course_id = p_course_id
           )
       );
$$;

-- Resumen agregado por cursos de la empresa (solo company_admin activo), con auditoría obligatoria.
CREATE FUNCTION nexora.report_company_overview(
    p_company_id uuid,
    p_from timestamptz DEFAULT NULL,
    p_to timestamptz DEFAULT NULL,
    p_correlation_id text DEFAULT NULL
)
RETURNS TABLE (
    course_id uuid,
    course_title text,
    course_status text,
    course_visibility text,
    enrollment_count bigint,
    completed_count bigint,
    average_progress_percent integer,
    average_exercise_score_percent integer
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
DECLARE
    v_actor uuid := nexora.current_user_id();
    v_corr text;
BEGIN
    IF v_actor IS NULL OR p_company_id IS NULL OR NOT nexora.is_active_company_admin(p_company_id) THEN
        RAISE EXCEPTION 'company_admin_required' USING ERRCODE = '42501';
    END IF;

    IF p_from IS NOT NULL AND p_to IS NOT NULL AND p_from > p_to THEN
        RAISE EXCEPTION 'invalid_date_range' USING ERRCODE = '22023';
    END IF;

    v_corr := NULLIF(btrim(left(btrim(COALESCE(p_correlation_id, current_setting('app.correlation_id', true))), 64)), '');

    INSERT INTO nexora.audit_events (
        actor_user_id, company_id, action, target_type, target_id, outcome, correlation_id, metadata
    )
    VALUES (
        v_actor,
        p_company_id,
        'report.company_overview_viewed',
        'company_report',
        p_company_id::text,
        'succeeded',
        v_corr,
        jsonb_strip_nulls(jsonb_build_object('from', p_from, 'to', p_to))
    );

    RETURN QUERY
    WITH scoped_enrollments AS (
        SELECT e.id AS enrollment_id,
               e.course_id,
               er.revision_id
        FROM nexora.enrollments e
        JOIN nexora.courses c ON c.id = e.course_id
        LEFT JOIN nexora.enrollment_revisions er ON er.enrollment_id = e.id
        WHERE c.company_id = p_company_id
          AND (p_from IS NULL OR e.created_at >= p_from)
          AND (p_to IS NULL OR e.created_at <= p_to)
    ),
    revision_totals AS (
        SELECT rl.revision_id,
               COUNT(*)::integer AS total_lessons
        FROM nexora.revision_lessons rl
        GROUP BY rl.revision_id
    ),
    completion_totals AS (
        SELECT lc.enrollment_id,
               lc.revision_id,
               COUNT(*)::integer AS completed_lessons
        FROM nexora.lesson_completions lc
        GROUP BY lc.enrollment_id, lc.revision_id
    ),
    enrollment_metrics AS (
        SELECT se.enrollment_id,
               se.course_id,
               COALESCE(rt.total_lessons, 0) AS total_lessons,
               COALESCE(ct.completed_lessons, 0) AS completed_lessons,
               CASE
                   WHEN COALESCE(rt.total_lessons, 0) > 0
                       THEN LEAST(100, (COALESCE(ct.completed_lessons, 0) * 100) / rt.total_lessons)
                   ELSE 0
               END AS progress_percent
        FROM scoped_enrollments se
        LEFT JOIN revision_totals rt ON rt.revision_id = se.revision_id
        LEFT JOIN completion_totals ct
               ON ct.enrollment_id = se.enrollment_id
              AND ct.revision_id = se.revision_id
    ),
    best_exercise_scores AS (
        SELECT se.course_id,
               ea.enrollment_id,
               ea.lesson_id,
               MAX(ea.score_percent) AS best_score
        FROM nexora.exercise_attempts ea
        JOIN scoped_enrollments se ON se.enrollment_id = ea.enrollment_id
        GROUP BY se.course_id, ea.enrollment_id, ea.lesson_id
    ),
    course_scores AS (
        SELECT bes.course_id,
               FLOOR(AVG(bes.best_score))::integer AS avg_score
        FROM best_exercise_scores bes
        GROUP BY bes.course_id
    )
    SELECT c.id AS course_id,
           c.title AS course_title,
           c.status AS course_status,
           c.visibility AS course_visibility,
           COUNT(em.enrollment_id)::bigint AS enrollment_count,
           COUNT(*) FILTER (
               WHERE em.total_lessons > 0 AND em.completed_lessons >= em.total_lessons
           )::bigint AS completed_count,
           COALESCE(FLOOR(AVG(em.progress_percent))::integer, 0) AS average_progress_percent,
           cs.avg_score AS average_exercise_score_percent
    FROM nexora.courses c
    LEFT JOIN enrollment_metrics em ON em.course_id = c.id
    LEFT JOIN course_scores cs ON cs.course_id = c.id
    WHERE c.company_id = p_company_id
    GROUP BY c.id, c.title, c.status, c.visibility, cs.avg_score
    ORDER BY c.title ASC, c.id ASC;
END;
$$;

-- Conteo de alumnos únicos en la empresa (sin auditoría duplicada porque acompaña al resumen).
CREATE FUNCTION nexora.report_company_active_learners(
    p_company_id uuid,
    p_from timestamptz DEFAULT NULL,
    p_to timestamptz DEFAULT NULL
)
RETURNS bigint
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
BEGIN
    IF nexora.current_user_id() IS NULL OR p_company_id IS NULL OR NOT nexora.is_active_company_admin(p_company_id) THEN
        RAISE EXCEPTION 'company_admin_required' USING ERRCODE = '42501';
    END IF;

    IF p_from IS NOT NULL AND p_to IS NOT NULL AND p_from > p_to THEN
        RAISE EXCEPTION 'invalid_date_range' USING ERRCODE = '22023';
    END IF;

    RETURN (
        SELECT COUNT(DISTINCT e.user_id)::bigint
        FROM nexora.enrollments e
        JOIN nexora.courses c ON c.id = e.course_id
        WHERE c.company_id = p_company_id
          AND e.status = 'active'
          AND (p_from IS NULL OR e.created_at >= p_from)
          AND (p_to IS NULL OR e.created_at <= p_to)
    );
END;
$$;

-- Informe paginado de progreso y calificaciones por inscripción de un curso (admin o formador asignado),
-- con minimización de datos (nunca expone emails, chats privados ni respuestas) y auditoría obligatoria.
CREATE FUNCTION nexora.report_course_progress(
    p_company_id uuid,
    p_course_id uuid,
    p_from timestamptz DEFAULT NULL,
    p_to timestamptz DEFAULT NULL,
    p_limit integer DEFAULT 20,
    p_offset integer DEFAULT 0,
    p_correlation_id text DEFAULT NULL
)
RETURNS TABLE (
    enrollment_id uuid,
    user_id uuid,
    display_name text,
    enrollment_source text,
    enrolled_at timestamptz,
    revision_number integer,
    completed_lessons integer,
    total_lessons integer,
    progress_percent integer,
    exercise_attempts_count integer,
    passed_exercises_count integer,
    best_average_score_percent integer
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
DECLARE
    v_actor uuid := nexora.current_user_id();
    v_corr text;
BEGIN
    IF v_actor IS NULL OR NOT nexora.can_read_course_report(p_company_id, p_course_id) THEN
        RAISE EXCEPTION 'course_report_forbidden' USING ERRCODE = '42501';
    END IF;

    IF p_from IS NOT NULL AND p_to IS NOT NULL AND p_from > p_to THEN
        RAISE EXCEPTION 'invalid_date_range' USING ERRCODE = '22023';
    END IF;

    IF p_limit IS NULL OR p_limit < 1 OR p_limit > 101 OR p_offset IS NULL OR p_offset < 0 OR p_offset > 10000 THEN
        RAISE EXCEPTION 'invalid_pagination' USING ERRCODE = '22023';
    END IF;

    v_corr := NULLIF(btrim(left(btrim(COALESCE(p_correlation_id, current_setting('app.correlation_id', true))), 64)), '');

    INSERT INTO nexora.audit_events (
        actor_user_id, company_id, action, target_type, target_id, outcome, correlation_id, metadata
    )
    VALUES (
        v_actor,
        p_company_id,
        'report.course_progress_viewed',
        'course_report',
        p_course_id::text,
        'succeeded',
        v_corr,
        jsonb_strip_nulls(
            jsonb_build_object(
                'courseId', p_course_id,
                'from', p_from,
                'to', p_to,
                'limit', p_limit,
                'offset', p_offset
            )
        )
    );

    RETURN QUERY
    WITH page_enrollments AS (
        SELECT e.id AS enrollment_id,
               e.user_id,
               p.display_name,
               e.source AS enrollment_source,
               e.created_at AS enrolled_at,
               er.revision_id,
               cr.number AS revision_number
        FROM nexora.enrollments e
        JOIN nexora.profiles p ON p.id = e.user_id
        LEFT JOIN nexora.enrollment_revisions er ON er.enrollment_id = e.id
        LEFT JOIN nexora.course_revisions cr ON cr.id = er.revision_id
        WHERE e.course_id = p_course_id
          AND (p_from IS NULL OR e.created_at >= p_from)
          AND (p_to IS NULL OR e.created_at <= p_to)
        ORDER BY e.created_at DESC, e.id ASC
        LIMIT p_limit OFFSET p_offset
    ),
    attempt_best AS (
        SELECT ea.enrollment_id,
               ea.lesson_id,
               MAX(ea.score_percent) AS best_score
        FROM nexora.exercise_attempts ea
        JOIN page_enrollments pe ON pe.enrollment_id = ea.enrollment_id
        GROUP BY ea.enrollment_id, ea.lesson_id
    ),
    attempt_stats AS (
        SELECT ea.enrollment_id,
               COUNT(*)::integer AS attempts_count,
               COUNT(DISTINCT CASE WHEN ea.passed THEN ea.lesson_id END)::integer AS passed_count
        FROM nexora.exercise_attempts ea
        JOIN page_enrollments pe ON pe.enrollment_id = ea.enrollment_id
        GROUP BY ea.enrollment_id
    ),
    attempt_avg AS (
        SELECT ab.enrollment_id,
               FLOOR(AVG(ab.best_score))::integer AS avg_score
        FROM attempt_best ab
        GROUP BY ab.enrollment_id
    )
    SELECT pe.enrollment_id,
           pe.user_id,
           pe.display_name,
           pe.enrollment_source,
           pe.enrolled_at,
           pe.revision_number,
           COALESCE(
               (SELECT COUNT(*)::integer
                FROM nexora.lesson_completions lc
                WHERE lc.enrollment_id = pe.enrollment_id AND lc.revision_id = pe.revision_id),
               0
           ) AS completed_lessons,
           COALESCE(
               (SELECT COUNT(*)::integer
                FROM nexora.revision_lessons rl
                WHERE rl.revision_id = pe.revision_id),
               0
           ) AS total_lessons,
           CASE
               WHEN pe.revision_id IS NULL THEN 0
               WHEN COALESCE((SELECT COUNT(*) FROM nexora.revision_lessons rl WHERE rl.revision_id = pe.revision_id), 0) = 0 THEN 0
               ELSE LEAST(
                   100,
                   (
                       COALESCE((SELECT COUNT(*) FROM nexora.lesson_completions lc WHERE lc.enrollment_id = pe.enrollment_id AND lc.revision_id = pe.revision_id), 0) * 100
                   ) / (SELECT COUNT(*) FROM nexora.revision_lessons rl WHERE rl.revision_id = pe.revision_id)
               )::integer
           END AS progress_percent,
           COALESCE(ast.attempts_count, 0) AS exercise_attempts_count,
           COALESCE(ast.passed_count, 0) AS passed_exercises_count,
           aavg.avg_score AS best_average_score_percent
    FROM page_enrollments pe
    LEFT JOIN attempt_stats ast ON ast.enrollment_id = pe.enrollment_id
    LEFT JOIN attempt_avg aavg ON aavg.enrollment_id = pe.enrollment_id
    ORDER BY pe.enrolled_at DESC, pe.enrollment_id ASC;
END;
$$;

REVOKE ALL ON FUNCTION nexora.course_exists_in_company(uuid, uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.can_read_course_report(uuid, uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.report_company_overview(uuid, timestamptz, timestamptz, text) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.report_company_active_learners(uuid, timestamptz, timestamptz) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.report_course_progress(uuid, uuid, timestamptz, timestamptz, integer, integer, text) FROM PUBLIC;

DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON FUNCTION nexora.course_exists_in_company(uuid, uuid) FROM anon;
        REVOKE ALL ON FUNCTION nexora.can_read_course_report(uuid, uuid) FROM anon;
        REVOKE ALL ON FUNCTION nexora.report_company_overview(uuid, timestamptz, timestamptz, text) FROM anon;
        REVOKE ALL ON FUNCTION nexora.report_company_active_learners(uuid, timestamptz, timestamptz) FROM anon;
        REVOKE ALL ON FUNCTION nexora.report_course_progress(uuid, uuid, timestamptz, timestamptz, integer, integer, text) FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON FUNCTION nexora.course_exists_in_company(uuid, uuid) FROM authenticated;
        REVOKE ALL ON FUNCTION nexora.can_read_course_report(uuid, uuid) FROM authenticated;
        REVOKE ALL ON FUNCTION nexora.report_company_overview(uuid, timestamptz, timestamptz, text) FROM authenticated;
        REVOKE ALL ON FUNCTION nexora.report_company_active_learners(uuid, timestamptz, timestamptz) FROM authenticated;
        REVOKE ALL ON FUNCTION nexora.report_course_progress(uuid, uuid, timestamptz, timestamptz, integer, integer, text) FROM authenticated;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_platform') THEN
        REVOKE ALL ON FUNCTION nexora.course_exists_in_company(uuid, uuid) FROM app_platform;
        REVOKE ALL ON FUNCTION nexora.can_read_course_report(uuid, uuid) FROM app_platform;
        REVOKE ALL ON FUNCTION nexora.report_company_overview(uuid, timestamptz, timestamptz, text) FROM app_platform;
        REVOKE ALL ON FUNCTION nexora.report_company_active_learners(uuid, timestamptz, timestamptz) FROM app_platform;
        REVOKE ALL ON FUNCTION nexora.report_course_progress(uuid, uuid, timestamptz, timestamptz, integer, integer, text) FROM app_platform;
    END IF;
END;
$$;

GRANT EXECUTE ON FUNCTION nexora.course_exists_in_company(uuid, uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.can_read_course_report(uuid, uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.report_company_overview(uuid, timestamptz, timestamptz, text) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.report_company_active_learners(uuid, timestamptz, timestamptz) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.report_course_progress(uuid, uuid, timestamptz, timestamptz, integer, integer, text) TO app_runtime;
