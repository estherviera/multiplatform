CREATE TABLE nexora.private_media (
    id uuid PRIMARY KEY,
    course_id uuid NOT NULL REFERENCES nexora.courses(id) ON DELETE RESTRICT,
    scope text NOT NULL CHECK (scope IN ('lesson', 'community', 'message')),
    target_id uuid NOT NULL,
    message_seq integer NOT NULL CHECK (message_seq >= 0),
    uploader_id uuid NOT NULL REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    content_type text NOT NULL CHECK (content_type IN ('image/png','image/jpeg','application/pdf','video/mp4')),
    size_bytes integer NOT NULL CHECK (size_bytes BETWEEN 1 AND 5242880),
    created_at timestamptz NOT NULL DEFAULT now(),
    published boolean NOT NULL DEFAULT false,
    CHECK ((scope = 'message') = (message_seq > 0))
);

CREATE INDEX private_media_target_idx ON nexora.private_media(scope, target_id, message_seq);
CREATE INDEX private_media_course_idx ON nexora.private_media(course_id);

-- Returns a course only when the current identity has access to the exact target.
CREATE FUNCTION nexora.private_media_course(p_scope text, p_target uuid, p_seq integer, p_write boolean)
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

ALTER TABLE nexora.private_media ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE nexora.private_media FROM PUBLIC, anon, authenticated, app_runtime;
GRANT SELECT (id, scope, target_id, message_seq, content_type, size_bytes, created_at) ON nexora.private_media TO app_runtime;
CREATE POLICY private_media_read ON nexora.private_media FOR SELECT TO app_runtime
    USING (published AND course_id = nexora.private_media_course(scope, target_id, message_seq, false));

CREATE FUNCTION nexora.reserve_private_media(
    p_id uuid, p_scope text, p_target uuid, p_seq integer, p_type text, p_size integer
) RETURNS text LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    course uuid;
BEGIN
    course := nexora.private_media_course(p_scope, p_target, p_seq, true);
    IF course IS NULL THEN RETURN 'missing'; END IF;
    PERFORM pg_advisory_xact_lock(hashtextextended('private_media:' || course::text, 0));
    IF nexora.private_media_course(p_scope, p_target, p_seq, true) IS DISTINCT FROM course THEN
        RETURN 'missing';
    END IF;
    IF (SELECT count(*) FROM nexora.private_media m WHERE m.scope = p_scope AND m.target_id = p_target AND m.message_seq = p_seq) >= 5
       OR (SELECT coalesce(sum(m.size_bytes), 0) FROM nexora.private_media m WHERE m.course_id = course)
             + p_size > 52428800 THEN
        RETURN 'quota';
    END IF;
    INSERT INTO nexora.private_media (id, course_id, scope, target_id, message_seq, uploader_id, content_type, size_bytes)
    VALUES (p_id, course, p_scope, p_target, p_seq, nexora.current_user_id(), p_type, p_size);
    RETURN 'created';
END;
$$;

CREATE FUNCTION nexora.publish_private_media(p_id uuid)
RETURNS boolean LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    UPDATE nexora.private_media m SET published = true
    WHERE m.id = p_id AND m.uploader_id = nexora.current_user_id() AND NOT m.published
      AND m.course_id = nexora.private_media_course(m.scope, m.target_id, m.message_seq, true);
    RETURN FOUND;
END;
$$;

CREATE FUNCTION nexora.release_unstored_private_media(p_id uuid)
RETURNS void LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog AS $$
    DELETE FROM nexora.private_media m
    WHERE m.id = p_id AND m.uploader_id = nexora.current_user_id() AND NOT m.published;
$$;

REVOKE ALL ON FUNCTION nexora.release_unstored_private_media(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.release_unstored_private_media(uuid) TO app_runtime;
REVOKE ALL ON FUNCTION nexora.private_media_course(text, uuid, integer, boolean) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.reserve_private_media(uuid, text, uuid, integer, text, integer) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.publish_private_media(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.private_media_course(text, uuid, integer, boolean),
    nexora.reserve_private_media(uuid, text, uuid, integer, text, integer),
    nexora.publish_private_media(uuid) TO app_runtime;
