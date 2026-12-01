-- Fase 5: temarios versionados, progreso individual e intentos calificados.
--
-- Reglas que la base de datos garantiza aunque falle la aplicación:
-- * Una revisión publicada es inmutable: app_runtime solo puede insertar, nunca actualizar ni borrar.
-- * Cada inscripción se fija a una revisión de su mismo curso, una sola vez.
-- * Avances e intentos enlazan inscripción, revisión fijada y lección de esa misma revisión mediante
--   claves foráneas compuestas: no se pueden cruzar cursos ni revisiones.
-- * La nota se recalcula en el servidor de base de datos a partir de las respuestas, y el número de
--   intento es consecutivo y no supera el máximo de la lección.
-- * Un ejercicio solo se completa con un intento aprobado, y un prerrequisito debe estar completado.

CREATE TABLE nexora.course_revisions (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES nexora.courses(id) ON DELETE RESTRICT,
    number integer NOT NULL,
    published_by uuid NOT NULL DEFAULT nexora.current_user_id() REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    published_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT course_revisions_number_valid CHECK (number >= 1),
    CONSTRAINT course_revisions_course_number_unique UNIQUE (course_id, number),
    CONSTRAINT course_revisions_id_course_unique UNIQUE (id, course_id)
);

CREATE TABLE nexora.revision_modules (
    id uuid PRIMARY KEY,
    revision_id uuid NOT NULL REFERENCES nexora.course_revisions(id) ON DELETE RESTRICT,
    position integer NOT NULL,
    title text NOT NULL,
    CONSTRAINT revision_modules_position_unique UNIQUE (revision_id, position),
    CONSTRAINT revision_modules_id_revision_unique UNIQUE (id, revision_id),
    CONSTRAINT revision_modules_title_valid CHECK (title = btrim(title) AND char_length(title) BETWEEN 1 AND 200),
    CONSTRAINT revision_modules_position_valid CHECK (position >= 0)
);

CREATE TABLE nexora.revision_lessons (
    id uuid PRIMARY KEY,
    revision_id uuid NOT NULL,
    module_id uuid NOT NULL,
    activity_key text NOT NULL,
    position integer NOT NULL,
    title text NOT NULL,
    kind text NOT NULL,
    body text NOT NULL DEFAULT '',
    resource_url text NULL,
    prerequisite_key text NULL,
    exercise jsonb NULL,
    CONSTRAINT revision_lessons_module_fkey FOREIGN KEY (module_id, revision_id)
        REFERENCES nexora.revision_modules(id, revision_id) ON DELETE RESTRICT,
    CONSTRAINT revision_lessons_key_unique UNIQUE (revision_id, activity_key),
    CONSTRAINT revision_lessons_position_unique UNIQUE (revision_id, position),
    CONSTRAINT revision_lessons_id_revision_unique UNIQUE (id, revision_id),
    CONSTRAINT revision_lessons_prerequisite_fkey FOREIGN KEY (revision_id, prerequisite_key)
        REFERENCES nexora.revision_lessons(revision_id, activity_key) ON DELETE RESTRICT,
    CONSTRAINT revision_lessons_key_valid CHECK (activity_key ~ '^[a-z0-9][a-z0-9-]{0,63}$'),
    CONSTRAINT revision_lessons_title_valid CHECK (title = btrim(title) AND char_length(title) BETWEEN 1 AND 200),
    CONSTRAINT revision_lessons_kind_valid CHECK (kind IN ('text', 'exercise')),
    CONSTRAINT revision_lessons_body_valid CHECK (char_length(body) <= 50000),
    CONSTRAINT revision_lessons_resource_valid CHECK (
        resource_url IS NULL OR (resource_url ~ '^https://[^/@[:space:]]+' AND char_length(resource_url) <= 2048)
    ),
    CONSTRAINT revision_lessons_exercise_valid CHECK (
        (kind = 'exercise') = (exercise IS NOT NULL)
        AND (exercise IS NULL OR (
            jsonb_typeof(exercise->'questions') = 'array'
            AND jsonb_array_length(exercise->'questions') BETWEEN 1 AND 50
            AND (exercise->>'maxAttempts')::int BETWEEN 1 AND 20
            AND (exercise->>'passingScorePercent')::int BETWEEN 0 AND 100
        ))
    ),
    CONSTRAINT revision_lessons_no_self_prerequisite CHECK (prerequisite_key IS DISTINCT FROM activity_key)
);

-- Habilita la clave foránea compuesta (inscripción, curso) desde la revisión fijada.
ALTER TABLE nexora.enrollments ADD CONSTRAINT enrollments_id_course_unique UNIQUE (id, course_id);

CREATE TABLE nexora.enrollment_revisions (
    enrollment_id uuid PRIMARY KEY,
    course_id uuid NOT NULL,
    revision_id uuid NOT NULL,
    pinned_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT enrollment_revisions_enrollment_fkey FOREIGN KEY (enrollment_id, course_id)
        REFERENCES nexora.enrollments(id, course_id) ON DELETE RESTRICT,
    CONSTRAINT enrollment_revisions_revision_fkey FOREIGN KEY (revision_id, course_id)
        REFERENCES nexora.course_revisions(id, course_id) ON DELETE RESTRICT,
    CONSTRAINT enrollment_revisions_pair_unique UNIQUE (enrollment_id, revision_id)
);

CREATE TABLE nexora.lesson_completions (
    enrollment_id uuid NOT NULL,
    revision_id uuid NOT NULL,
    lesson_id uuid NOT NULL,
    completed_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT lesson_completions_pkey PRIMARY KEY (enrollment_id, lesson_id),
    CONSTRAINT lesson_completions_pin_fkey FOREIGN KEY (enrollment_id, revision_id)
        REFERENCES nexora.enrollment_revisions(enrollment_id, revision_id) ON DELETE RESTRICT,
    CONSTRAINT lesson_completions_lesson_fkey FOREIGN KEY (lesson_id, revision_id)
        REFERENCES nexora.revision_lessons(id, revision_id) ON DELETE RESTRICT
);

CREATE TABLE nexora.exercise_attempts (
    enrollment_id uuid NOT NULL,
    revision_id uuid NOT NULL,
    lesson_id uuid NOT NULL,
    attempt_number integer NOT NULL,
    answers jsonb NOT NULL,
    score_percent integer NOT NULL,
    passed boolean NOT NULL,
    submitted_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT exercise_attempts_pkey PRIMARY KEY (enrollment_id, lesson_id, attempt_number),
    CONSTRAINT exercise_attempts_pin_fkey FOREIGN KEY (enrollment_id, revision_id)
        REFERENCES nexora.enrollment_revisions(enrollment_id, revision_id) ON DELETE RESTRICT,
    CONSTRAINT exercise_attempts_lesson_fkey FOREIGN KEY (lesson_id, revision_id)
        REFERENCES nexora.revision_lessons(id, revision_id) ON DELETE RESTRICT,
    CONSTRAINT exercise_attempts_number_valid CHECK (attempt_number >= 1),
    CONSTRAINT exercise_attempts_score_valid CHECK (score_percent BETWEEN 0 AND 100),
    CONSTRAINT exercise_attempts_answers_valid CHECK (jsonb_typeof(answers) = 'array')
);

CREATE INDEX idx_course_revisions_latest ON nexora.course_revisions (course_id, number DESC);
CREATE INDEX idx_revision_lessons_module ON nexora.revision_lessons (module_id, position);

ALTER TABLE nexora.course_revisions ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.revision_modules ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.revision_lessons ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.enrollment_revisions ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.lesson_completions ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.exercise_attempts ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON TABLE nexora.course_revisions, nexora.revision_modules, nexora.revision_lessons,
    nexora.enrollment_revisions, nexora.lesson_completions, nexora.exercise_attempts FROM PUBLIC, app_runtime;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON TABLE nexora.course_revisions, nexora.revision_modules, nexora.revision_lessons,
            nexora.enrollment_revisions, nexora.lesson_completions, nexora.exercise_attempts FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON TABLE nexora.course_revisions, nexora.revision_modules, nexora.revision_lessons,
            nexora.enrollment_revisions, nexora.lesson_completions, nexora.exercise_attempts FROM authenticated;
    END IF;
END;
$$;

-- Autoría: formador activo asignado al curso de una empresa activa, con el curso sin archivar.
CREATE FUNCTION nexora.can_author_course(p_course uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT EXISTS (
        SELECT 1
        FROM nexora.courses c
        JOIN nexora.companies co ON co.id = c.company_id AND co.status = 'active'
        JOIN nexora.course_trainers t ON t.course_id = c.id AND t.user_id = nexora.current_user_id()
        JOIN nexora.company_memberships m ON m.company_id = c.company_id AND m.user_id = t.user_id
            AND m.role = 'trainer' AND m.status = 'active'
        WHERE c.id = p_course AND c.status IN ('draft', 'published')
    );
$$;

-- Lectura del temario: autoría del curso o inscripción activa propia.
CREATE FUNCTION nexora.can_read_course_syllabus(p_course uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT nexora.current_user_id() IS NOT NULL AND (
        EXISTS (
            SELECT 1 FROM nexora.enrollments e
            WHERE e.course_id = p_course AND e.user_id = nexora.current_user_id() AND e.status = 'active'
        )
        OR EXISTS (
            SELECT 1
            FROM nexora.course_trainers t
            JOIN nexora.courses c ON c.id = t.course_id
            JOIN nexora.company_memberships m ON m.company_id = c.company_id AND m.user_id = t.user_id
                AND m.role = 'trainer' AND m.status = 'active'
            WHERE t.course_id = p_course AND t.user_id = nexora.current_user_id()
        )
    );
$$;

CREATE FUNCTION nexora.revision_course(p_revision uuid)
RETURNS uuid
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT r.course_id FROM nexora.course_revisions r WHERE r.id = p_revision;
$$;

CREATE FUNCTION nexora.owns_active_enrollment(p_enrollment uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT EXISTS (
        SELECT 1 FROM nexora.enrollments e
        WHERE e.id = p_enrollment AND e.user_id = nexora.current_user_id() AND e.status = 'active'
    );
$$;

GRANT SELECT, INSERT ON TABLE nexora.course_revisions, nexora.revision_modules, nexora.revision_lessons TO app_runtime;
GRANT SELECT, INSERT ON TABLE nexora.enrollment_revisions, nexora.lesson_completions, nexora.exercise_attempts TO app_runtime;

CREATE POLICY course_revisions_select ON nexora.course_revisions FOR SELECT TO app_runtime
    USING (nexora.can_read_course_syllabus(course_id));
CREATE POLICY course_revisions_insert ON nexora.course_revisions FOR INSERT TO app_runtime
    WITH CHECK (published_by = nexora.current_user_id() AND nexora.can_author_course(course_id));
CREATE POLICY revision_modules_select ON nexora.revision_modules FOR SELECT TO app_runtime
    USING (nexora.can_read_course_syllabus(nexora.revision_course(revision_id)));
CREATE POLICY revision_modules_insert ON nexora.revision_modules FOR INSERT TO app_runtime
    WITH CHECK (nexora.can_author_course(nexora.revision_course(revision_id)));
CREATE POLICY revision_lessons_select ON nexora.revision_lessons FOR SELECT TO app_runtime
    USING (nexora.can_read_course_syllabus(nexora.revision_course(revision_id)));
CREATE POLICY revision_lessons_insert ON nexora.revision_lessons FOR INSERT TO app_runtime
    WITH CHECK (nexora.can_author_course(nexora.revision_course(revision_id)));

CREATE POLICY enrollment_revisions_own ON nexora.enrollment_revisions FOR ALL TO app_runtime
    USING (nexora.owns_active_enrollment(enrollment_id))
    WITH CHECK (nexora.owns_active_enrollment(enrollment_id));
CREATE POLICY lesson_completions_own ON nexora.lesson_completions FOR ALL TO app_runtime
    USING (nexora.owns_active_enrollment(enrollment_id))
    WITH CHECK (nexora.owns_active_enrollment(enrollment_id));
CREATE POLICY exercise_attempts_own ON nexora.exercise_attempts FOR ALL TO app_runtime
    USING (nexora.owns_active_enrollment(enrollment_id))
    WITH CHECK (nexora.owns_active_enrollment(enrollment_id));

-- Un nuevo avance o intento exige curso publicado y empresa activa. Los archivados quedan en solo lectura.
CREATE FUNCTION nexora.enrollment_accepts_progress(p_enrollment uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT EXISTS (
        SELECT 1 FROM nexora.enrollments e
        JOIN nexora.courses c ON c.id = e.course_id AND c.status = 'published'
        JOIN nexora.companies co ON co.id = c.company_id AND co.status = 'active'
        WHERE e.id = p_enrollment
    );
$$;

CREATE FUNCTION nexora.guard_lesson_completion()
RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    lesson_row nexora.revision_lessons%ROWTYPE;
BEGIN
    IF NOT nexora.enrollment_accepts_progress(NEW.enrollment_id) THEN
        RAISE EXCEPTION 'course does not accept new progress' USING ERRCODE = '23514';
    END IF;
    SELECT l.* INTO lesson_row FROM nexora.revision_lessons l WHERE l.id = NEW.lesson_id;
    IF lesson_row.prerequisite_key IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM nexora.lesson_completions c
        JOIN nexora.revision_lessons p ON p.id = c.lesson_id
        WHERE c.enrollment_id = NEW.enrollment_id AND p.revision_id = NEW.revision_id
          AND p.activity_key = lesson_row.prerequisite_key
    ) THEN
        RAISE EXCEPTION 'prerequisite not completed' USING ERRCODE = '23514';
    END IF;
    IF lesson_row.kind = 'exercise' AND NOT EXISTS (
        SELECT 1 FROM nexora.exercise_attempts a
        WHERE a.enrollment_id = NEW.enrollment_id AND a.lesson_id = NEW.lesson_id AND a.passed
    ) THEN
        RAISE EXCEPTION 'exercise requires a passed attempt' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER lesson_completions_guard
    BEFORE INSERT ON nexora.lesson_completions
    FOR EACH ROW EXECUTE FUNCTION nexora.guard_lesson_completion();

-- Recalcula la nota desde las respuestas y exige el siguiente número de intento dentro del máximo.
CREATE FUNCTION nexora.guard_exercise_attempt()
RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    rules jsonb;
    question_count integer;
    correct integer;
    previous integer;
BEGIN
    IF NOT nexora.enrollment_accepts_progress(NEW.enrollment_id) THEN
        RAISE EXCEPTION 'course does not accept new progress' USING ERRCODE = '23514';
    END IF;
    SELECT l.exercise INTO rules FROM nexora.revision_lessons l WHERE l.id = NEW.lesson_id AND l.kind = 'exercise';
    IF rules IS NULL THEN
        RAISE EXCEPTION 'lesson is not an exercise' USING ERRCODE = '23514';
    END IF;

    -- Serializa los intentos de la misma inscripción en la misma lección.
    PERFORM pg_advisory_xact_lock(hashtextextended('attempt:' || NEW.enrollment_id::text || ':' || NEW.lesson_id::text, 0));
    SELECT count(*) INTO previous FROM nexora.exercise_attempts a
    WHERE a.enrollment_id = NEW.enrollment_id AND a.lesson_id = NEW.lesson_id;
    IF NEW.attempt_number <> previous + 1 OR NEW.attempt_number > (rules->>'maxAttempts')::int THEN
        RAISE EXCEPTION 'attempt number out of sequence or above the limit' USING ERRCODE = '23514';
    END IF;
    IF EXISTS (SELECT 1 FROM nexora.exercise_attempts a
               WHERE a.enrollment_id = NEW.enrollment_id AND a.lesson_id = NEW.lesson_id AND a.passed) THEN
        RAISE EXCEPTION 'exercise already passed' USING ERRCODE = '23514';
    END IF;

    question_count := jsonb_array_length(rules->'questions');
    IF jsonb_array_length(NEW.answers) <> question_count THEN
        RAISE EXCEPTION 'one answer per question is required' USING ERRCODE = '23514';
    END IF;
    SELECT count(*) INTO correct
    FROM jsonb_array_elements(rules->'questions') WITH ORDINALITY AS q(question, idx)
    WHERE (q.question->>'correctOption')::int = (NEW.answers->>(q.idx::int - 1))::int;

    NEW.score_percent := correct * 100 / question_count;
    NEW.passed := NEW.score_percent >= (rules->>'passingScorePercent')::int;
    RETURN NEW;
END;
$$;

CREATE TRIGGER exercise_attempts_guard
    BEFORE INSERT ON nexora.exercise_attempts
    FOR EACH ROW EXECUTE FUNCTION nexora.guard_exercise_attempt();

-- Contexto de autoría, bloqueado en el orden empresa y después curso, como lock_course_change.
-- Solo responde a miembros activos de la empresa del curso.
CREATE FUNCTION nexora.lock_course_authoring(p_company uuid, p_course uuid)
RETURNS TABLE (course_status text, assigned_active_trainer boolean, latest_revision integer)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
BEGIN
    IF nexora.current_user_id() IS NULL OR NOT nexora.is_active_company_member(p_company) THEN RETURN; END IF;
    PERFORM 1 FROM nexora.companies co WHERE co.id = p_company FOR SHARE;
    RETURN QUERY
    SELECT c.status, nexora.can_author_course(c.id),
        (SELECT max(r.number) FROM nexora.course_revisions r WHERE r.course_id = c.id)
    FROM nexora.courses c
    WHERE c.id = p_course AND c.company_id = p_company
    FOR UPDATE OF c;
END;
$$;

-- Inscripción activa propia en el curso, bloqueada para serializar avances e intentos.
CREATE FUNCTION nexora.lock_learner_enrollment(p_course uuid)
RETURNS TABLE (enrollment_id uuid, course_status text, company_active boolean, pinned_revision uuid)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
BEGIN
    IF nexora.current_user_id() IS NULL THEN RETURN; END IF;
    RETURN QUERY
    SELECT e.id, c.status, co.status = 'active', p.revision_id
    FROM nexora.enrollments e
    JOIN nexora.courses c ON c.id = e.course_id
    JOIN nexora.companies co ON co.id = c.company_id
    LEFT JOIN nexora.enrollment_revisions p ON p.enrollment_id = e.id
    WHERE e.course_id = p_course AND e.user_id = nexora.current_user_id() AND e.status = 'active'
    FOR UPDATE OF e;
END;
$$;

REVOKE ALL ON FUNCTION nexora.can_author_course(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.can_read_course_syllabus(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.revision_course(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.owns_active_enrollment(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.enrollment_accepts_progress(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.guard_lesson_completion() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.guard_exercise_attempt() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.lock_course_authoring(uuid, uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.lock_learner_enrollment(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.can_author_course(uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.can_read_course_syllabus(uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.revision_course(uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.owns_active_enrollment(uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.lock_course_authoring(uuid, uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.lock_learner_enrollment(uuid) TO app_runtime;
