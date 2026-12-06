-- Fase 8 · Incremento 8D: bandeja duradera de notificaciones in-app y preferencias de usuario (T20).
-- Aditiva sobre V1–V20.
-- Garantías de seguridad:
-- * `app_runtime` solo lee sus propias notificaciones (`SELECT`) y marca lectura vía funciones acotadas
--   `SECURITY DEFINER` (`mark_notification_read`, `mark_all_notifications_read`). No tiene `INSERT/UPDATE/DELETE`
--   directo sobre `nexora.notifications`.
-- * Las notificaciones se generan exclusivamente en PostgreSQL mediante triggers `SECURITY DEFINER` propiedad
--   de `app_migrator` con `search_path = pg_catalog`, respetando las preferencias del destinatario y sin copiar
--   correos, tokens ni cuerpos privados o moderables de mensajes/comentarios.

CREATE TABLE nexora.notification_preferences (
    user_id uuid PRIMARY KEY REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    in_app_enabled boolean NOT NULL DEFAULT true,
    invitation_events_enabled boolean NOT NULL DEFAULT true,
    certificate_events_enabled boolean NOT NULL DEFAULT true,
    community_events_enabled boolean NOT NULL DEFAULT true,
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE nexora.notifications (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    recipient_user_id uuid NOT NULL REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    company_id uuid NULL REFERENCES nexora.companies(id) ON DELETE RESTRICT,
    course_id uuid NULL REFERENCES nexora.courses(id) ON DELETE RESTRICT,
    kind text NOT NULL CHECK (kind IN ('company_invitation', 'certificate_issued', 'community_comment')),
    title text NOT NULL CHECK (
        title = btrim(title)
        AND char_length(title) BETWEEN 1 AND 120
    ),
    body text NOT NULL CHECK (
        body = btrim(body)
        AND char_length(body) BETWEEN 1 AND 300
    ),
    target_type text NOT NULL CHECK (target_type IN ('company_invitation', 'course_certificate', 'community_comment')),
    target_id text NOT NULL CHECK (
        target_id = btrim(target_id)
        AND char_length(target_id) BETWEEN 1 AND 128
    ),
    read_at timestamptz NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT notifications_dedupe_unique UNIQUE (recipient_user_id, kind, target_id),
    CONSTRAINT notifications_read_not_before_created CHECK (read_at IS NULL OR read_at >= created_at)
);

CREATE INDEX idx_notifications_recipient_created
    ON nexora.notifications (recipient_user_id, created_at DESC, id ASC);

CREATE INDEX idx_notifications_recipient_unread
    ON nexora.notifications (recipient_user_id, created_at DESC, id ASC)
    WHERE read_at IS NULL;

ALTER TABLE nexora.notification_preferences ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.notifications ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON TABLE nexora.notification_preferences, nexora.notifications FROM PUBLIC, app_runtime;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON TABLE nexora.notification_preferences, nexora.notifications FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON TABLE nexora.notification_preferences, nexora.notifications FROM authenticated;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_platform') THEN
        REVOKE ALL ON TABLE nexora.notification_preferences, nexora.notifications FROM app_platform;
    END IF;
END;
$$;

GRANT SELECT ON TABLE nexora.notification_preferences TO app_runtime;
GRANT INSERT (
    user_id,
    in_app_enabled,
    invitation_events_enabled,
    certificate_events_enabled,
    community_events_enabled,
    updated_at
) ON TABLE nexora.notification_preferences TO app_runtime;
GRANT UPDATE (
    in_app_enabled,
    invitation_events_enabled,
    certificate_events_enabled,
    community_events_enabled,
    updated_at
) ON TABLE nexora.notification_preferences TO app_runtime;

CREATE POLICY notification_preferences_select_own
    ON nexora.notification_preferences
    FOR SELECT
    TO app_runtime
    USING (nexora.current_user_id() IS NOT NULL AND user_id = nexora.current_user_id());

CREATE POLICY notification_preferences_insert_own
    ON nexora.notification_preferences
    FOR INSERT
    TO app_runtime
    WITH CHECK (nexora.current_user_id() IS NOT NULL AND user_id = nexora.current_user_id());

CREATE POLICY notification_preferences_update_own
    ON nexora.notification_preferences
    FOR UPDATE
    TO app_runtime
    USING (nexora.current_user_id() IS NOT NULL AND user_id = nexora.current_user_id())
    WITH CHECK (nexora.current_user_id() IS NOT NULL AND user_id = nexora.current_user_id());

-- `nexora.notifications`: solo SELECT propio bajo RLS; creación solo por triggers del servidor
-- y lectura marcada solo vía funciones SECURITY DEFINER acotadas.
GRANT SELECT ON TABLE nexora.notifications TO app_runtime;

CREATE POLICY notifications_select_own
    ON nexora.notifications
    FOR SELECT
    TO app_runtime
    USING (nexora.current_user_id() IS NOT NULL AND recipient_user_id = nexora.current_user_id());

CREATE FUNCTION nexora.mark_notification_read(p_notification_id uuid)
RETURNS TABLE (
    id uuid,
    recipient_user_id uuid,
    company_id uuid,
    course_id uuid,
    kind text,
    title text,
    body text,
    target_type text,
    target_id text,
    read_at timestamptz,
    created_at timestamptz
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
DECLARE
    v_actor uuid := nexora.current_user_id();
BEGIN
    IF v_actor IS NULL OR p_notification_id IS NULL THEN
        RAISE EXCEPTION USING ERRCODE = '42501', MESSAGE = 'unauthenticated_notification_actor';
    END IF;

    RETURN QUERY
    UPDATE nexora.notifications n
    SET read_at = COALESCE(n.read_at, GREATEST(now(), n.created_at))
    WHERE n.id = p_notification_id
      AND n.recipient_user_id = v_actor
    RETURNING
        n.id,
        n.recipient_user_id,
        n.company_id,
        n.course_id,
        n.kind,
        n.title,
        n.body,
        n.target_type,
        n.target_id,
        n.read_at,
        n.created_at;
END;
$$;

CREATE FUNCTION nexora.mark_all_notifications_read()
RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
DECLARE
    v_actor uuid := nexora.current_user_id();
    v_updated integer;
BEGIN
    IF v_actor IS NULL THEN
        RAISE EXCEPTION USING ERRCODE = '42501', MESSAGE = 'unauthenticated_notification_actor';
    END IF;

    UPDATE nexora.notifications n
    SET read_at = GREATEST(now(), n.created_at)
    WHERE n.recipient_user_id = v_actor
      AND n.read_at IS NULL;

    GET DIAGNOSTICS v_updated = ROW_COUNT;
    RETURN v_updated;
END;
$$;

CREATE FUNCTION nexora.notify_on_company_invitation()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
DECLARE
    v_in_app boolean := true;
    v_inv_enabled boolean := true;
    v_company_name text;
BEGIN
    SELECT COALESCE(p.in_app_enabled, true), COALESCE(p.invitation_events_enabled, true)
    INTO v_in_app, v_inv_enabled
    FROM nexora.notification_preferences p
    WHERE p.user_id = NEW.invitee_user_id;

    IF NOT COALESCE(v_in_app, true) OR NOT COALESCE(v_inv_enabled, true) THEN
        RETURN NULL;
    END IF;

    SELECT c.name INTO v_company_name
    FROM nexora.companies c
    WHERE c.id = NEW.company_id;

    INSERT INTO nexora.notifications (
        recipient_user_id,
        company_id,
        course_id,
        kind,
        title,
        body,
        target_type,
        target_id
    )
    VALUES (
        NEW.invitee_user_id,
        NEW.company_id,
        NULL,
        'company_invitation',
        btrim('Invitación a ' || btrim(left(btrim(COALESCE(v_company_name, 'empresa')), 80))),
        btrim('Has recibido una invitación para unirte con rol ' || NEW.role || '.'),
        'company_invitation',
        NEW.id::text
    )
    ON CONFLICT (recipient_user_id, kind, target_id) DO NOTHING;

    RETURN NULL;
END;
$$;

CREATE FUNCTION nexora.notify_on_course_certificate()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
DECLARE
    v_in_app boolean := true;
    v_cert_enabled boolean := true;
BEGIN
    SELECT COALESCE(p.in_app_enabled, true), COALESCE(p.certificate_events_enabled, true)
    INTO v_in_app, v_cert_enabled
    FROM nexora.notification_preferences p
    WHERE p.user_id = NEW.user_id;

    IF NOT COALESCE(v_in_app, true) OR NOT COALESCE(v_cert_enabled, true) THEN
        RETURN NULL;
    END IF;

    INSERT INTO nexora.notifications (
        recipient_user_id,
        company_id,
        course_id,
        kind,
        title,
        body,
        target_type,
        target_id
    )
    VALUES (
        NEW.user_id,
        NEW.company_id,
        NEW.course_id,
        'certificate_issued',
        'Certificado emitido',
        btrim('Tu certificado de ' || btrim(left(btrim(NEW.course_title_snapshot), 120)) || ' (' || NEW.certificate_number || ') está disponible.'),
        'course_certificate',
        NEW.id::text
    )
    ON CONFLICT (recipient_user_id, kind, target_id) DO NOTHING;

    RETURN NULL;
END;
$$;

CREATE FUNCTION nexora.notify_on_community_comment()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
DECLARE
    v_parent_author_id uuid;
    v_company_id uuid;
    v_course_title text;
    v_in_app boolean := true;
    v_community_enabled boolean := true;
BEGIN
    IF NEW.kind <> 'comment' OR NEW.parent_id IS NULL OR NEW.status <> 'visible' THEN
        RETURN NULL;
    END IF;

    SELECT p.author_id, c.company_id, c.title
    INTO v_parent_author_id, v_company_id, v_course_title
    FROM nexora.community_items p
    JOIN nexora.courses c ON c.id = p.course_id
    WHERE p.id = NEW.parent_id
      AND p.course_id = NEW.course_id
      AND p.status = 'visible';

    IF NOT FOUND OR v_parent_author_id IS NULL OR v_parent_author_id = NEW.author_id THEN
        RETURN NULL;
    END IF;

    SELECT COALESCE(np.in_app_enabled, true), COALESCE(np.community_events_enabled, true)
    INTO v_in_app, v_community_enabled
    FROM nexora.notification_preferences np
    WHERE np.user_id = v_parent_author_id;

    IF NOT COALESCE(v_in_app, true) OR NOT COALESCE(v_community_enabled, true) THEN
        RETURN NULL;
    END IF;

    INSERT INTO nexora.notifications (
        recipient_user_id,
        company_id,
        course_id,
        kind,
        title,
        body,
        target_type,
        target_id
    )
    VALUES (
        v_parent_author_id,
        v_company_id,
        NEW.course_id,
        'community_comment',
        'Nuevo comentario en comunidad',
        btrim('Han respondido a tu publicación en ' || btrim(left(btrim(COALESCE(v_course_title, 'un curso')), 120)) || '.'),
        'community_comment',
        NEW.id::text
    )
    ON CONFLICT (recipient_user_id, kind, target_id) DO NOTHING;

    RETURN NULL;
END;
$$;

CREATE TRIGGER trg_company_invitations_notify
    AFTER INSERT ON nexora.company_invitations
    FOR EACH ROW EXECUTE FUNCTION nexora.notify_on_company_invitation();

CREATE TRIGGER trg_course_certificates_notify
    AFTER INSERT ON nexora.course_certificates
    FOR EACH ROW EXECUTE FUNCTION nexora.notify_on_course_certificate();

CREATE TRIGGER trg_community_items_notify_comment
    AFTER INSERT ON nexora.community_items
    FOR EACH ROW EXECUTE FUNCTION nexora.notify_on_community_comment();

REVOKE ALL ON FUNCTION nexora.mark_notification_read(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.mark_all_notifications_read() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.notify_on_company_invitation() FROM PUBLIC, app_runtime;
REVOKE ALL ON FUNCTION nexora.notify_on_course_certificate() FROM PUBLIC, app_runtime;
REVOKE ALL ON FUNCTION nexora.notify_on_community_comment() FROM PUBLIC, app_runtime;

DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON FUNCTION nexora.mark_notification_read(uuid) FROM anon;
        REVOKE ALL ON FUNCTION nexora.mark_all_notifications_read() FROM anon;
        REVOKE ALL ON FUNCTION nexora.notify_on_company_invitation() FROM anon;
        REVOKE ALL ON FUNCTION nexora.notify_on_course_certificate() FROM anon;
        REVOKE ALL ON FUNCTION nexora.notify_on_community_comment() FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON FUNCTION nexora.mark_notification_read(uuid) FROM authenticated;
        REVOKE ALL ON FUNCTION nexora.mark_all_notifications_read() FROM authenticated;
        REVOKE ALL ON FUNCTION nexora.notify_on_company_invitation() FROM authenticated;
        REVOKE ALL ON FUNCTION nexora.notify_on_course_certificate() FROM authenticated;
        REVOKE ALL ON FUNCTION nexora.notify_on_community_comment() FROM authenticated;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_platform') THEN
        REVOKE ALL ON FUNCTION nexora.mark_notification_read(uuid) FROM app_platform;
        REVOKE ALL ON FUNCTION nexora.mark_all_notifications_read() FROM app_platform;
        REVOKE ALL ON FUNCTION nexora.notify_on_company_invitation() FROM app_platform;
        REVOKE ALL ON FUNCTION nexora.notify_on_course_certificate() FROM app_platform;
        REVOKE ALL ON FUNCTION nexora.notify_on_community_comment() FROM app_platform;
    END IF;
END;
$$;

GRANT EXECUTE ON FUNCTION nexora.mark_notification_read(uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.mark_all_notifications_read() TO app_runtime;
