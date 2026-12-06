-- Fase 8 · Incremento 8C: certificados internos inmutables asociados a matrícula y revisión
-- fijada, emisión atómica e idempotente al completar el 100 % y preservación histórica tras
-- nuevas revisiones o archivo del curso (T20). Aditiva sobre V1–V19.

CREATE TABLE nexora.course_certificates (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    certificate_number text NOT NULL UNIQUE,
    enrollment_id uuid NOT NULL UNIQUE,
    course_id uuid NOT NULL REFERENCES nexora.courses(id) ON DELETE RESTRICT,
    company_id uuid NOT NULL REFERENCES nexora.companies(id) ON DELETE RESTRICT,
    user_id uuid NOT NULL REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    revision_id uuid NOT NULL,
    revision_number integer NOT NULL CHECK (revision_number >= 1),
    course_title_snapshot text NOT NULL CHECK (
        course_title_snapshot = btrim(course_title_snapshot)
        AND char_length(course_title_snapshot) BETWEEN 1 AND 200
    ),
    company_name_snapshot text NOT NULL CHECK (
        company_name_snapshot = btrim(company_name_snapshot)
        AND char_length(company_name_snapshot) BETWEEN 1 AND 120
    ),
    learner_name_snapshot text NOT NULL CHECK (
        learner_name_snapshot = btrim(learner_name_snapshot)
        AND char_length(learner_name_snapshot) BETWEEN 1 AND 120
    ),
    completed_lessons integer NOT NULL CHECK (completed_lessons >= 1),
    total_lessons integer NOT NULL CHECK (total_lessons >= 1 AND completed_lessons = total_lessons),
    average_exercise_score_percent integer NULL CHECK (
        average_exercise_score_percent IS NULL
        OR average_exercise_score_percent BETWEEN 0 AND 100
    ),
    issued_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT course_certificates_number_valid CHECK (certificate_number ~ '^NX-[0-9]{4}-[A-F0-9]{10}$'),
    CONSTRAINT course_certificates_enrollment_course_fkey FOREIGN KEY (enrollment_id, course_id)
        REFERENCES nexora.enrollments(id, course_id) ON DELETE RESTRICT,
    CONSTRAINT course_certificates_enrollment_revision_fkey FOREIGN KEY (enrollment_id, revision_id)
        REFERENCES nexora.enrollment_revisions(enrollment_id, revision_id) ON DELETE RESTRICT,
    CONSTRAINT course_certificates_company_course_fkey FOREIGN KEY (company_id, course_id)
        REFERENCES nexora.courses(company_id, id) ON DELETE RESTRICT
);

CREATE INDEX idx_course_certificates_user_issued
    ON nexora.course_certificates (user_id, issued_at DESC, id ASC);

CREATE INDEX idx_course_certificates_company_issued
    ON nexora.course_certificates (company_id, issued_at DESC, id ASC);

CREATE INDEX idx_course_certificates_company_course_issued
    ON nexora.course_certificates (company_id, course_id, issued_at DESC, id ASC);

ALTER TABLE nexora.course_certificates ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON TABLE nexora.course_certificates FROM PUBLIC, app_runtime;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON TABLE nexora.course_certificates FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON TABLE nexora.course_certificates FROM authenticated;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_platform') THEN
        REVOKE ALL ON TABLE nexora.course_certificates FROM app_platform;
    END IF;
END;
$$;

-- Solo lectura controlada por RLS; nunca INSERT/UPDATE/DELETE directo desde app_runtime.
GRANT SELECT ON TABLE nexora.course_certificates TO app_runtime;

CREATE POLICY course_certificates_select_own
    ON nexora.course_certificates
    FOR SELECT
    TO app_runtime
    USING (nexora.current_user_id() IS NOT NULL AND user_id = nexora.current_user_id());

CREATE POLICY course_certificates_select_company_admin
    ON nexora.course_certificates
    FOR SELECT
    TO app_runtime
    USING (nexora.is_active_company_admin(company_id));

CREATE FUNCTION nexora.issue_course_certificate(
    p_enrollment_id uuid,
    p_correlation_id text DEFAULT NULL
)
RETURNS TABLE (
    id uuid,
    certificate_number text,
    enrollment_id uuid,
    course_id uuid,
    company_id uuid,
    user_id uuid,
    revision_id uuid,
    revision_number integer,
    course_title_snapshot text,
    company_name_snapshot text,
    learner_name_snapshot text,
    completed_lessons integer,
    total_lessons integer,
    average_exercise_score_percent integer,
    issued_at timestamptz,
    created boolean
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
DECLARE
    v_actor uuid := nexora.current_user_id();
    v_course_id uuid;
    v_company_id uuid;
    v_revision_id uuid;
    v_revision_number integer;
    v_course_title text;
    v_company_name text;
    v_learner_name text;
    v_total_lessons integer;
    v_completed_lessons integer;
    v_avg_score integer;
    v_cert_id uuid;
    v_cert_number text;
    v_now timestamptz;
    v_corr text;
    v_existing nexora.course_certificates%ROWTYPE;
BEGIN
    IF v_actor IS NULL THEN
        RAISE EXCEPTION 'authentication_required' USING ERRCODE = '42501';
    END IF;
    IF p_enrollment_id IS NULL THEN
        RETURN;
    END IF;

    -- Serializa sobre la matrícula activa propia del actor.
    SELECT e.course_id
    INTO v_course_id
    FROM nexora.enrollments e
    WHERE e.id = p_enrollment_id
      AND e.user_id = v_actor
      AND e.status = 'active'
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN;
    END IF;

    -- Repetición idempotente si el certificado ya fue emitido.
    SELECT cert.*
    INTO v_existing
    FROM nexora.course_certificates cert
    WHERE cert.enrollment_id = p_enrollment_id;

    IF FOUND THEN
        RETURN QUERY SELECT
            v_existing.id,
            v_existing.certificate_number,
            v_existing.enrollment_id,
            v_existing.course_id,
            v_existing.company_id,
            v_existing.user_id,
            v_existing.revision_id,
            v_existing.revision_number,
            v_existing.course_title_snapshot,
            v_existing.company_name_snapshot,
            v_existing.learner_name_snapshot,
            v_existing.completed_lessons,
            v_existing.total_lessons,
            v_existing.average_exercise_score_percent,
            v_existing.issued_at,
            false;
        RETURN;
    END IF;

    SELECT er.revision_id,
           cr.number,
           c.company_id,
           btrim(left(btrim(c.title), 200)),
           btrim(left(btrim(co.name), 120)),
           btrim(left(btrim(p.display_name), 120))
    INTO v_revision_id,
         v_revision_number,
         v_company_id,
         v_course_title,
         v_company_name,
         v_learner_name
    FROM nexora.enrollment_revisions er
    JOIN nexora.course_revisions cr ON cr.id = er.revision_id
    JOIN nexora.courses c ON c.id = er.course_id
    JOIN nexora.companies co ON co.id = c.company_id
    JOIN nexora.profiles p ON p.id = v_actor
    WHERE er.enrollment_id = p_enrollment_id;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'course_not_completed' USING ERRCODE = 'P0001';
    END IF;

    SELECT COUNT(*)::integer
    INTO v_total_lessons
    FROM nexora.revision_lessons rl
    WHERE rl.revision_id = v_revision_id;

    SELECT COUNT(*)::integer
    INTO v_completed_lessons
    FROM nexora.lesson_completions lc
    WHERE lc.enrollment_id = p_enrollment_id
      AND lc.revision_id = v_revision_id;

    IF v_total_lessons = 0 OR v_completed_lessons < v_total_lessons OR EXISTS (
        SELECT 1
        FROM nexora.revision_lessons rl
        WHERE rl.revision_id = v_revision_id
          AND rl.kind = 'exercise'
          AND NOT EXISTS (
              SELECT 1
              FROM nexora.exercise_attempts ea
              WHERE ea.enrollment_id = p_enrollment_id
                AND ea.revision_id = v_revision_id
                AND ea.lesson_id = rl.id
                AND ea.passed = true
          )
    ) THEN
        RAISE EXCEPTION 'course_not_completed' USING ERRCODE = 'P0001';
    END IF;

    SELECT FLOOR(AVG(best.max_score))::integer
    INTO v_avg_score
    FROM (
        SELECT MAX(ea.score_percent) AS max_score
        FROM nexora.exercise_attempts ea
        WHERE ea.enrollment_id = p_enrollment_id
          AND ea.revision_id = v_revision_id
        GROUP BY ea.lesson_id
    ) AS best;

    v_cert_id := gen_random_uuid();
    v_now := now();
    v_cert_number := 'NX-' || to_char(v_now AT TIME ZONE 'UTC', 'YYYY') || '-' || upper(substring(replace(v_cert_id::text, '-', ''), 1, 10));
    v_corr := NULLIF(btrim(left(btrim(COALESCE(p_correlation_id, current_setting('app.correlation_id', true))), 64)), '');

    INSERT INTO nexora.course_certificates (
        id,
        certificate_number,
        enrollment_id,
        course_id,
        company_id,
        user_id,
        revision_id,
        revision_number,
        course_title_snapshot,
        company_name_snapshot,
        learner_name_snapshot,
        completed_lessons,
        total_lessons,
        average_exercise_score_percent,
        issued_at
    )
    VALUES (
        v_cert_id,
        v_cert_number,
        p_enrollment_id,
        v_course_id,
        v_company_id,
        v_actor,
        v_revision_id,
        v_revision_number,
        v_course_title,
        v_company_name,
        v_learner_name,
        v_completed_lessons,
        v_total_lessons,
        v_avg_score,
        v_now
    );

    INSERT INTO nexora.audit_events (
        actor_user_id, company_id, action, target_type, target_id, outcome, correlation_id, metadata
    )
    VALUES (
        v_actor,
        v_company_id,
        'certificate.issued',
        'course_certificate',
        v_cert_id::text,
        'succeeded',
        v_corr,
        jsonb_build_object(
            'enrollmentId', p_enrollment_id,
            'courseId', v_course_id,
            'revisionNumber', v_revision_number,
            'certificateNumber', v_cert_number
        )
    );

    RETURN QUERY SELECT
        v_cert_id,
        v_cert_number,
        p_enrollment_id,
        v_course_id,
        v_company_id,
        v_actor,
        v_revision_id,
        v_revision_number,
        v_course_title,
        v_company_name,
        v_learner_name,
        v_completed_lessons,
        v_total_lessons,
        v_avg_score,
        v_now,
        true;
END;
$$;

REVOKE ALL ON FUNCTION nexora.issue_course_certificate(uuid, text) FROM PUBLIC;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON FUNCTION nexora.issue_course_certificate(uuid, text) FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON FUNCTION nexora.issue_course_certificate(uuid, text) FROM authenticated;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_platform') THEN
        REVOKE ALL ON FUNCTION nexora.issue_course_certificate(uuid, text) FROM app_platform;
    END IF;
END;
$$;
GRANT EXECUTE ON FUNCTION nexora.issue_course_certificate(uuid, text) TO app_runtime;
