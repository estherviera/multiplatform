-- Fase 6: comunidad de curso (publicaciones, comentarios, reacciones, reportes) y chat 1:1 con tutor.
--
-- Reglas que la base de datos garantiza aunque falle la aplicación:
-- * Leen la comunidad el alumnado con inscripción activa y los formadores activos asignados al curso.
--   Escriben solo si el curso está publicado y la empresa activa; un curso archivado queda en solo lectura.
-- * Publicaciones y comentarios son inmutables para app_runtime. Retirar contenido pasa por una función que
--   exige ser autor o formador del curso. El texto retirado se conserva como prueba y la API no lo devuelve.
-- * Un comentario cuelga de una publicación del mismo curso (un solo nivel), y nadie reacciona, comenta ni
--   reporta contenido retirado. No se puede reportar el contenido propio y hay un reporte por persona y contenido.
-- * Cada conversación une una inscripción activa con un formador asignado. El número de mensaje lo asigna la
--   base de datos bajo bloqueo de la conversación. Si el formador deja de estar activo y asignado pierde el
--   acceso; el alumno conserva la lectura pero nadie escribe.

CREATE TABLE nexora.community_items (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES nexora.courses(id) ON DELETE RESTRICT,
    kind text NOT NULL,
    parent_id uuid NULL,
    author_id uuid NOT NULL DEFAULT nexora.current_user_id() REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    title text NULL,
    body text NOT NULL,
    links jsonb NOT NULL DEFAULT '[]'::jsonb,
    status text NOT NULL DEFAULT 'visible',
    created_at timestamptz NOT NULL DEFAULT now(),
    removed_by uuid NULL REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    removed_at timestamptz NULL,
    CONSTRAINT community_items_id_course_unique UNIQUE (id, course_id),
    CONSTRAINT community_items_parent_fkey FOREIGN KEY (parent_id, course_id)
        REFERENCES nexora.community_items(id, course_id) ON DELETE RESTRICT,
    CONSTRAINT community_items_kind_valid CHECK (kind IN ('post', 'comment')),
    CONSTRAINT community_items_shape_valid CHECK (
        (kind = 'post' AND parent_id IS NULL AND title IS NOT NULL AND char_length(body) <= 10000)
        OR (kind = 'comment' AND parent_id IS NOT NULL AND title IS NULL AND char_length(body) <= 4000)
    ),
    CONSTRAINT community_items_title_valid CHECK (title IS NULL OR (title = btrim(title) AND char_length(title) BETWEEN 1 AND 200)),
    CONSTRAINT community_items_body_valid CHECK (body = btrim(body) AND char_length(body) >= 1),
    CONSTRAINT community_items_links_valid CHECK (
        jsonb_typeof(links) = 'array' AND jsonb_array_length(links) <= 5
    ),
    CONSTRAINT community_items_status_valid CHECK (status IN ('visible', 'removed')),
    CONSTRAINT community_items_removal_valid CHECK (
        (status = 'visible' AND removed_by IS NULL AND removed_at IS NULL)
        OR (status = 'removed' AND removed_by IS NOT NULL AND removed_at IS NOT NULL)
    )
);

CREATE INDEX idx_community_posts_feed ON nexora.community_items (course_id, created_at DESC, id) WHERE kind = 'post';
CREATE INDEX idx_community_comments_parent ON nexora.community_items (parent_id, created_at, id) WHERE kind = 'comment';

CREATE TABLE nexora.community_reactions (
    item_id uuid NOT NULL,
    course_id uuid NOT NULL,
    user_id uuid NOT NULL DEFAULT nexora.current_user_id() REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    kind text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT community_reactions_pkey PRIMARY KEY (item_id, user_id, kind),
    CONSTRAINT community_reactions_item_fkey FOREIGN KEY (item_id, course_id)
        REFERENCES nexora.community_items(id, course_id) ON DELETE RESTRICT,
    CONSTRAINT community_reactions_kind_valid CHECK (kind IN ('like', 'useful', 'insightful'))
);

CREATE TABLE nexora.content_reports (
    id uuid PRIMARY KEY,
    item_id uuid NOT NULL,
    course_id uuid NOT NULL,
    reporter_id uuid NOT NULL DEFAULT nexora.current_user_id() REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    reason text NOT NULL,
    details text NULL,
    status text NOT NULL DEFAULT 'open',
    created_at timestamptz NOT NULL DEFAULT now(),
    resolved_by uuid NULL REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    resolved_at timestamptz NULL,
    CONSTRAINT content_reports_item_fkey FOREIGN KEY (item_id, course_id)
        REFERENCES nexora.community_items(id, course_id) ON DELETE RESTRICT,
    CONSTRAINT content_reports_one_per_reporter UNIQUE (item_id, reporter_id),
    CONSTRAINT content_reports_reason_valid CHECK (reason IN ('spam', 'abuse', 'off_topic', 'other')),
    CONSTRAINT content_reports_details_valid CHECK (details IS NULL OR (details = btrim(details) AND char_length(details) BETWEEN 1 AND 500)),
    CONSTRAINT content_reports_status_valid CHECK (status IN ('open', 'dismissed', 'actioned')),
    CONSTRAINT content_reports_resolution_valid CHECK (
        (status = 'open' AND resolved_by IS NULL AND resolved_at IS NULL)
        OR (status <> 'open' AND resolved_by IS NOT NULL AND resolved_at IS NOT NULL)
    )
);

CREATE INDEX idx_content_reports_open ON nexora.content_reports (course_id, created_at, id) WHERE status = 'open';

CREATE TABLE nexora.tutor_conversations (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL,
    enrollment_id uuid NOT NULL,
    student_id uuid NOT NULL REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    tutor_id uuid NOT NULL REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT tutor_conversations_enrollment_fkey FOREIGN KEY (enrollment_id, course_id)
        REFERENCES nexora.enrollments(id, course_id) ON DELETE RESTRICT,
    CONSTRAINT tutor_conversations_pair_unique UNIQUE (enrollment_id, tutor_id),
    CONSTRAINT tutor_conversations_distinct_people CHECK (student_id <> tutor_id)
);

CREATE INDEX idx_tutor_conversations_student ON nexora.tutor_conversations (student_id, created_at, id);
CREATE INDEX idx_tutor_conversations_tutor ON nexora.tutor_conversations (tutor_id, created_at, id);

CREATE TABLE nexora.tutor_messages (
    conversation_id uuid NOT NULL REFERENCES nexora.tutor_conversations(id) ON DELETE RESTRICT,
    seq integer NOT NULL,
    sender_id uuid NOT NULL DEFAULT nexora.current_user_id() REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    body text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT tutor_messages_pkey PRIMARY KEY (conversation_id, seq),
    CONSTRAINT tutor_messages_seq_valid CHECK (seq >= 1),
    CONSTRAINT tutor_messages_body_valid CHECK (body = btrim(body) AND char_length(body) BETWEEN 1 AND 4000)
);

CREATE TABLE nexora.tutor_conversation_reads (
    conversation_id uuid NOT NULL REFERENCES nexora.tutor_conversations(id) ON DELETE RESTRICT,
    user_id uuid NOT NULL DEFAULT nexora.current_user_id() REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    last_read_seq integer NOT NULL DEFAULT 0,
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT tutor_conversation_reads_pkey PRIMARY KEY (conversation_id, user_id),
    CONSTRAINT tutor_conversation_reads_seq_valid CHECK (last_read_seq >= 0)
);

ALTER TABLE nexora.community_items ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.community_reactions ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.content_reports ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.tutor_conversations ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.tutor_messages ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.tutor_conversation_reads ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON TABLE nexora.community_items, nexora.community_reactions, nexora.content_reports,
    nexora.tutor_conversations, nexora.tutor_messages, nexora.tutor_conversation_reads FROM PUBLIC, app_runtime;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON TABLE nexora.community_items, nexora.community_reactions, nexora.content_reports,
            nexora.tutor_conversations, nexora.tutor_messages, nexora.tutor_conversation_reads FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON TABLE nexora.community_items, nexora.community_reactions, nexora.content_reports,
            nexora.tutor_conversations, nexora.tutor_messages, nexora.tutor_conversation_reads FROM authenticated;
    END IF;
END;
$$;

-- Formador activo asignado al curso: miembro activo con rol trainer de una empresa activa.
CREATE FUNCTION nexora.is_course_moderator(p_course uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT nexora.current_user_id() IS NOT NULL AND EXISTS (
        SELECT 1
        FROM nexora.course_trainers t
        JOIN nexora.courses c ON c.id = t.course_id
        JOIN nexora.companies co ON co.id = c.company_id AND co.status = 'active'
        JOIN nexora.company_memberships m ON m.company_id = c.company_id AND m.user_id = t.user_id
            AND m.role = 'trainer' AND m.status = 'active'
        WHERE t.course_id = p_course AND t.user_id = nexora.current_user_id()
    );
$$;

CREATE FUNCTION nexora.is_course_student(p_course uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT nexora.current_user_id() IS NOT NULL AND EXISTS (
        SELECT 1 FROM nexora.enrollments e
        WHERE e.course_id = p_course AND e.user_id = nexora.current_user_id() AND e.status = 'active'
    );
$$;

CREATE FUNCTION nexora.can_read_community(p_course uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT nexora.is_course_student(p_course) OR nexora.is_course_moderator(p_course);
$$;

CREATE FUNCTION nexora.can_write_community(p_course uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT nexora.can_read_community(p_course) AND EXISTS (
        SELECT 1 FROM nexora.courses c
        JOIN nexora.companies co ON co.id = c.company_id AND co.status = 'active'
        WHERE c.id = p_course AND c.status = 'published'
    );
$$;

-- Tutor válido: formador activo asignado al curso (misma regla que la moderación, evaluada para otra persona).
CREATE FUNCTION nexora.is_active_course_trainer(p_course uuid, p_user uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT EXISTS (
        SELECT 1
        FROM nexora.course_trainers t
        JOIN nexora.courses c ON c.id = t.course_id
        JOIN nexora.companies co ON co.id = c.company_id AND co.status = 'active'
        JOIN nexora.company_memberships m ON m.company_id = c.company_id AND m.user_id = t.user_id
            AND m.role = 'trainer' AND m.status = 'active'
        WHERE t.course_id = p_course AND t.user_id = p_user
    );
$$;

-- Lectura de una conversación: el alumno con inscripción activa, o el tutor mientras siga activo y asignado.
CREATE FUNCTION nexora.can_read_conversation(p_conversation uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT nexora.current_user_id() IS NOT NULL AND EXISTS (
        SELECT 1 FROM nexora.tutor_conversations v
        WHERE v.id = p_conversation AND (
            (v.student_id = nexora.current_user_id() AND nexora.owns_active_enrollment(v.enrollment_id))
            OR (v.tutor_id = nexora.current_user_id() AND nexora.is_active_course_trainer(v.course_id, v.tutor_id))
        )
    );
$$;

CREATE FUNCTION nexora.owns_active_enrollment_of(p_enrollment uuid, p_user uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT EXISTS (
        SELECT 1 FROM nexora.enrollments e
        WHERE e.id = p_enrollment AND e.user_id = p_user AND e.status = 'active'
    );
$$;

-- Escritura: ambos extremos siguen vigentes y el curso está publicado con la empresa activa.
CREATE FUNCTION nexora.can_write_conversation(p_conversation uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT nexora.can_read_conversation(p_conversation) AND EXISTS (
        SELECT 1 FROM nexora.tutor_conversations v
        JOIN nexora.courses c ON c.id = v.course_id AND c.status = 'published'
        JOIN nexora.companies co ON co.id = c.company_id AND co.status = 'active'
        WHERE v.id = p_conversation
          AND nexora.owns_active_enrollment_of(v.enrollment_id, v.student_id)
          AND nexora.is_active_course_trainer(v.course_id, v.tutor_id)
    );
$$;

GRANT SELECT, INSERT ON TABLE nexora.community_items TO app_runtime;
GRANT SELECT, INSERT, DELETE ON TABLE nexora.community_reactions TO app_runtime;
GRANT SELECT, INSERT ON TABLE nexora.content_reports TO app_runtime;
GRANT SELECT, INSERT ON TABLE nexora.tutor_conversations, nexora.tutor_messages TO app_runtime;
GRANT SELECT, INSERT ON TABLE nexora.tutor_conversation_reads TO app_runtime;
GRANT UPDATE (last_read_seq, updated_at) ON TABLE nexora.tutor_conversation_reads TO app_runtime;

CREATE POLICY community_items_select ON nexora.community_items FOR SELECT TO app_runtime
    USING (nexora.can_read_community(course_id));
CREATE POLICY community_items_insert ON nexora.community_items FOR INSERT TO app_runtime
    WITH CHECK (author_id = nexora.current_user_id() AND nexora.can_write_community(course_id));
CREATE POLICY community_reactions_select ON nexora.community_reactions FOR SELECT TO app_runtime
    USING (nexora.can_read_community(course_id));
CREATE POLICY community_reactions_insert ON nexora.community_reactions FOR INSERT TO app_runtime
    WITH CHECK (user_id = nexora.current_user_id() AND nexora.can_write_community(course_id));
CREATE POLICY community_reactions_delete ON nexora.community_reactions FOR DELETE TO app_runtime
    USING (user_id = nexora.current_user_id() AND nexora.can_write_community(course_id));
CREATE POLICY content_reports_select ON nexora.content_reports FOR SELECT TO app_runtime
    USING (reporter_id = nexora.current_user_id() OR nexora.is_course_moderator(course_id));
CREATE POLICY content_reports_insert ON nexora.content_reports FOR INSERT TO app_runtime
    WITH CHECK (reporter_id = nexora.current_user_id() AND status = 'open'
                AND nexora.can_write_community(course_id));

CREATE POLICY tutor_conversations_select ON nexora.tutor_conversations FOR SELECT TO app_runtime
    USING (nexora.can_read_conversation(id));
CREATE POLICY tutor_conversations_insert ON nexora.tutor_conversations FOR INSERT TO app_runtime
    WITH CHECK (student_id = nexora.current_user_id() AND nexora.owns_active_enrollment(enrollment_id));
CREATE POLICY tutor_messages_select ON nexora.tutor_messages FOR SELECT TO app_runtime
    USING (nexora.can_read_conversation(conversation_id));
CREATE POLICY tutor_messages_insert ON nexora.tutor_messages FOR INSERT TO app_runtime
    WITH CHECK (sender_id = nexora.current_user_id() AND nexora.can_write_conversation(conversation_id));
CREATE POLICY tutor_conversation_reads_own ON nexora.tutor_conversation_reads FOR ALL TO app_runtime
    USING (user_id = nexora.current_user_id() AND nexora.can_read_conversation(conversation_id))
    WITH CHECK (user_id = nexora.current_user_id() AND nexora.can_read_conversation(conversation_id));

-- Un comentario cuelga de una publicación visible; el contenido retirado no admite más actividad.
CREATE FUNCTION nexora.guard_community_item()
RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
BEGIN
    IF NEW.status <> 'visible' OR NEW.removed_by IS NOT NULL OR NEW.removed_at IS NOT NULL THEN
        RAISE EXCEPTION 'new content must be visible' USING ERRCODE = '23514';
    END IF;
    IF NEW.kind = 'comment' AND NOT EXISTS (
        SELECT 1 FROM nexora.community_items p
        WHERE p.id = NEW.parent_id AND p.course_id = NEW.course_id AND p.kind = 'post' AND p.status = 'visible'
    ) THEN
        RAISE EXCEPTION 'comments attach to visible posts of the same course' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER community_items_guard
    BEFORE INSERT ON nexora.community_items
    FOR EACH ROW EXECUTE FUNCTION nexora.guard_community_item();

CREATE FUNCTION nexora.guard_community_reaction()
RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM nexora.community_items i WHERE i.id = NEW.item_id AND i.status = 'visible') THEN
        RAISE EXCEPTION 'removed content accepts no reactions' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER community_reactions_guard
    BEFORE INSERT ON nexora.community_reactions
    FOR EACH ROW EXECUTE FUNCTION nexora.guard_community_reaction();

CREATE FUNCTION nexora.guard_content_report()
RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    item_row nexora.community_items%ROWTYPE;
BEGIN
    SELECT i.* INTO item_row FROM nexora.community_items i WHERE i.id = NEW.item_id;
    IF item_row.status <> 'visible' OR item_row.author_id = NEW.reporter_id THEN
        RAISE EXCEPTION 'only visible content of other people can be reported' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER content_reports_guard
    BEFORE INSERT ON nexora.content_reports
    FOR EACH ROW EXECUTE FUNCTION nexora.guard_content_report();

-- La conversación une al alumno de la inscripción con un formador activo asignado, nunca con él mismo.
CREATE FUNCTION nexora.guard_tutor_conversation()
RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
BEGIN
    IF NOT nexora.owns_active_enrollment_of(NEW.enrollment_id, NEW.student_id)
       OR NOT nexora.is_active_course_trainer(NEW.course_id, NEW.tutor_id)
       OR NOT EXISTS (SELECT 1 FROM nexora.courses c JOIN nexora.companies co ON co.id = c.company_id AND co.status = 'active'
                      WHERE c.id = NEW.course_id AND c.status = 'published') THEN
        RAISE EXCEPTION 'conversation needs an active enrollment, an active assigned tutor and a published course' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER tutor_conversations_guard
    BEFORE INSERT ON nexora.tutor_conversations
    FOR EACH ROW EXECUTE FUNCTION nexora.guard_tutor_conversation();

-- Numera el mensaje bajo bloqueo de la conversación: consecutivo y sin huecos aunque haya envíos simultáneos.
CREATE FUNCTION nexora.guard_tutor_message()
RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
BEGIN
    PERFORM 1 FROM nexora.tutor_conversations v WHERE v.id = NEW.conversation_id FOR UPDATE;
    SELECT coalesce(max(m.seq), 0) + 1 INTO NEW.seq FROM nexora.tutor_messages m WHERE m.conversation_id = NEW.conversation_id;
    RETURN NEW;
END;
$$;

CREATE TRIGGER tutor_messages_guard
    BEFORE INSERT ON nexora.tutor_messages
    FOR EACH ROW EXECUTE FUNCTION nexora.guard_tutor_message();

-- La marca de lectura solo avanza y nunca supera el último mensaje.
CREATE FUNCTION nexora.guard_tutor_read()
RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    last_seq integer;
BEGIN
    SELECT coalesce(max(m.seq), 0) INTO last_seq FROM nexora.tutor_messages m WHERE m.conversation_id = NEW.conversation_id;
    NEW.last_read_seq := least(NEW.last_read_seq, last_seq);
    IF TG_OP = 'UPDATE' THEN
        NEW.last_read_seq := greatest(NEW.last_read_seq, OLD.last_read_seq);
    END IF;
    NEW.updated_at := now();
    RETURN NEW;
END;
$$;

CREATE TRIGGER tutor_conversation_reads_guard
    BEFORE INSERT OR UPDATE ON nexora.tutor_conversation_reads
    FOR EACH ROW EXECUTE FUNCTION nexora.guard_tutor_read();

-- Retira contenido: solo su autor o un formador del curso. Devuelve falso si no procede.
CREATE FUNCTION nexora.remove_community_item(p_item uuid, p_at timestamptz)
RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    item_row nexora.community_items%ROWTYPE;
BEGIN
    SELECT i.* INTO item_row FROM nexora.community_items i WHERE i.id = p_item FOR UPDATE;
    IF NOT FOUND OR NOT nexora.can_read_community(item_row.course_id)
       OR NOT (item_row.author_id = nexora.current_user_id() OR nexora.is_course_moderator(item_row.course_id)) THEN
        RETURN false;
    END IF;
    UPDATE nexora.community_items
       SET status = 'removed', removed_by = nexora.current_user_id(), removed_at = p_at
     WHERE id = p_item AND status = 'visible';
    RETURN true;
END;
$$;

-- Cierra un reporte abierto: solo un formador del curso.
CREATE FUNCTION nexora.resolve_content_report(p_report uuid, p_status text, p_at timestamptz)
RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    report_row nexora.content_reports%ROWTYPE;
BEGIN
    IF p_status NOT IN ('dismissed', 'actioned') THEN RETURN false; END IF;
    SELECT r.* INTO report_row FROM nexora.content_reports r WHERE r.id = p_report FOR UPDATE;
    IF NOT FOUND OR report_row.status <> 'open' OR NOT nexora.is_course_moderator(report_row.course_id) THEN
        RETURN false;
    END IF;
    UPDATE nexora.content_reports
       SET status = p_status, resolved_by = nexora.current_user_id(), resolved_at = p_at
     WHERE id = p_report;
    RETURN true;
END;
$$;

-- Rol del llamante en la comunidad. Con p_lock bloquea el curso en modo compartido para serializar
-- con la publicación y el archivado; las lecturas pasan p_lock = false (transacción de solo lectura).
CREATE FUNCTION nexora.lock_community_access(p_course uuid, p_lock boolean)
RETURNS TABLE (course_status text, company_active boolean, is_student boolean, is_moderator boolean)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
BEGIN
    IF nexora.current_user_id() IS NULL THEN RETURN; END IF;
    IF p_lock THEN
        PERFORM 1 FROM nexora.courses c WHERE c.id = p_course FOR SHARE;
    END IF;
    RETURN QUERY
    SELECT c.status, co.status = 'active', nexora.is_course_student(c.id), nexora.is_course_moderator(c.id)
    FROM nexora.courses c JOIN nexora.companies co ON co.id = c.company_id
    WHERE c.id = p_course;
END;
$$;

-- Inscripción activa propia y tutores posibles (formadores activos asignados), con el curso bloqueado en
-- modo compartido para que no se archive entre la comprobación y la creación.
CREATE FUNCTION nexora.lock_tutor_opening(p_course uuid)
RETURNS TABLE (enrollment_id uuid, course_status text, company_active boolean, tutor_ids uuid[], primary_tutor uuid)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
BEGIN
    IF nexora.current_user_id() IS NULL THEN RETURN; END IF;
    PERFORM 1 FROM nexora.courses c WHERE c.id = p_course FOR SHARE;
    RETURN QUERY
    SELECT e.id, c.status, co.status = 'active',
        coalesce((SELECT array_agg(t.user_id ORDER BY t.user_id) FROM nexora.course_trainers t
                  WHERE t.course_id = c.id AND nexora.is_active_course_trainer(c.id, t.user_id)), '{}'::uuid[]),
        c.primary_trainer_id
    FROM nexora.enrollments e
    JOIN nexora.courses c ON c.id = e.course_id
    JOIN nexora.companies co ON co.id = c.company_id
    WHERE e.course_id = p_course AND e.user_id = nexora.current_user_id() AND e.status = 'active';
END;
$$;

-- Acceso del llamante a una conversación. Con p_lock bloquea su fila para serializar el envío.
CREATE FUNCTION nexora.lock_tutor_conversation(p_conversation uuid, p_lock boolean)
RETURNS TABLE (id uuid, course_id uuid, enrollment_id uuid, student_id uuid, tutor_id uuid, created_at timestamptz,
               caller_is_student boolean, can_write boolean)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
BEGIN
    IF nexora.current_user_id() IS NULL OR NOT nexora.can_read_conversation(p_conversation) THEN RETURN; END IF;
    IF p_lock THEN
        PERFORM 1 FROM nexora.tutor_conversations v WHERE v.id = p_conversation FOR UPDATE;
    END IF;
    RETURN QUERY
    SELECT v.id, v.course_id, v.enrollment_id, v.student_id, v.tutor_id, v.created_at,
           v.student_id = nexora.current_user_id(), nexora.can_write_conversation(v.id)
    FROM nexora.tutor_conversations v WHERE v.id = p_conversation;
END;
$$;

REVOKE ALL ON FUNCTION nexora.is_course_moderator(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.is_course_student(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.can_read_community(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.can_write_community(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.is_active_course_trainer(uuid, uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.can_read_conversation(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.can_write_conversation(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.owns_active_enrollment_of(uuid, uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.guard_community_item() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.guard_community_reaction() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.guard_content_report() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.guard_tutor_conversation() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.guard_tutor_message() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.guard_tutor_read() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.remove_community_item(uuid, timestamptz) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.resolve_content_report(uuid, text, timestamptz) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.lock_community_access(uuid, boolean) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.lock_tutor_opening(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.lock_tutor_conversation(uuid, boolean) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.is_course_moderator(uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.is_course_student(uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.can_read_community(uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.can_write_community(uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.is_active_course_trainer(uuid, uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.can_read_conversation(uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.can_write_conversation(uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.owns_active_enrollment_of(uuid, uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.remove_community_item(uuid, timestamptz) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.resolve_content_report(uuid, text, timestamptz) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.lock_community_access(uuid, boolean) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.lock_tutor_opening(uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.lock_tutor_conversation(uuid, boolean) TO app_runtime;
