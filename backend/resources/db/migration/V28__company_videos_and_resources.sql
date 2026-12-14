-- Fase 1 (Android sobre Supabase) · vídeos y biblioteca de recursos por empresa.
-- Aditiva sobre V1–V27.
--
-- Vídeos (`company_videos`):
-- * Los suben `company_admin` o `trainer` activos. Ktor comprueba tipo y tamaño, recibe el MP4 en un temporal
--   acotado, lo analiza con ClamAV, lo sube a un bucket privado de Storage y lo marca `published`.
-- * `upload_key` (UUID del cliente) es única por empresa: un reintento con la misma clave devuelve el vídeo ya
--   publicado, reinicia desde cero el mismo registro si quedó `failed` o abandonado (concesión vencida), o
--   responde «en curso» si otra subida mantiene viva la concesión. `attempt` impide que un intento antiguo
--   pise uno nuevo. No hay reanudación por rangos de bytes.
-- * Solo los miembros activos ven los vídeos publicados; quienes gestionan ven también los pendientes.
-- * La comprobación de cuota suma vídeos (no fallidos), recursos y adjuntos privados frente al límite del
--   proyecto que pasa Ktor (1 GB en Supabase Free por defecto).
--
-- Recursos (`company_resources`): PDF o imagen guardados en Storage (`media_id`) o enlace HTTPS. Los crean
-- formadores y administradores activos; los editan o borran su autor (si sigue gestionando) o un administrador.
-- Altas, publicaciones y borrados se auditan.

CREATE FUNCTION nexora.can_manage_company_media(p_company uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT nexora.current_user_id() IS NOT NULL AND EXISTS (
        SELECT 1
        FROM nexora.companies c
        JOIN nexora.company_memberships m ON m.company_id = c.id
        WHERE c.id = p_company
          AND c.status = 'active'
          AND m.user_id = nexora.current_user_id()
          AND m.status = 'active'
          AND m.role IN ('company_admin', 'trainer')
    );
$$;

CREATE TABLE nexora.company_videos (
    id uuid PRIMARY KEY,
    company_id uuid NOT NULL REFERENCES nexora.companies(id) ON DELETE RESTRICT,
    author_id uuid NOT NULL REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    upload_key uuid NOT NULL,
    title text NOT NULL,
    description text NULL,
    storage_path text NULL,
    content_type text NOT NULL DEFAULT 'video/mp4',
    size_bytes bigint NOT NULL,
    status text NOT NULL DEFAULT 'uploading',
    attempt integer NOT NULL DEFAULT 1,
    lease_expires_at timestamptz NULL,
    failure_reason text NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    published_at timestamptz NULL,
    CONSTRAINT company_videos_upload_key_unique UNIQUE (company_id, upload_key),
    CONSTRAINT company_videos_title_valid CHECK (
        title = btrim(title) AND char_length(title) BETWEEN 1 AND 200 AND title !~ '[<>[:cntrl:]]'
    ),
    CONSTRAINT company_videos_description_valid CHECK (
        description IS NULL OR (description = btrim(description) AND char_length(description) BETWEEN 1 AND 2000)
    ),
    CONSTRAINT company_videos_content_type_valid CHECK (content_type = 'video/mp4'),
    -- Cota dura de la tabla; el límite operativo (20 MB por defecto) lo aplica Ktor.
    CONSTRAINT company_videos_size_valid CHECK (size_bytes BETWEEN 1 AND 104857600),
    CONSTRAINT company_videos_status_valid CHECK (status IN ('uploading', 'scanning', 'published', 'failed')),
    CONSTRAINT company_videos_attempt_valid CHECK (attempt >= 1),
    CONSTRAINT company_videos_storage_path_valid CHECK (
        storage_path IS NULL OR (
            char_length(storage_path) BETWEEN 1 AND 512
            AND storage_path ~ '^[A-Za-z0-9][A-Za-z0-9._/-]*$'
            AND position('..' in storage_path) = 0
        )
    ),
    CONSTRAINT company_videos_published_shape CHECK (
        (status = 'published') = (storage_path IS NOT NULL AND published_at IS NOT NULL)
    ),
    CONSTRAINT company_videos_lease_shape CHECK (
        (status IN ('uploading', 'scanning')) = (lease_expires_at IS NOT NULL)
    ),
    CONSTRAINT company_videos_failure_reason_valid CHECK (
        failure_reason IS NULL OR failure_reason ~ '^[a-z_]{1,40}$'
    ),
    CONSTRAINT company_videos_updated_after_created CHECK (updated_at >= created_at)
);

CREATE INDEX idx_company_videos_company_created ON nexora.company_videos (company_id, created_at DESC, id);

CREATE TABLE nexora.company_resources (
    id uuid PRIMARY KEY,
    company_id uuid NOT NULL REFERENCES nexora.companies(id) ON DELETE RESTRICT,
    author_id uuid NOT NULL REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    title text NOT NULL,
    kind text NOT NULL,
    url text NULL,
    media_id uuid NULL UNIQUE,
    content_type text NULL,
    size_bytes integer NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT company_resources_title_valid CHECK (
        title = btrim(title) AND char_length(title) BETWEEN 1 AND 200 AND title !~ '[<>[:cntrl:]]'
    ),
    CONSTRAINT company_resources_kind_valid CHECK (kind IN ('pdf', 'image', 'link')),
    CONSTRAINT company_resources_shape_valid CHECK (
        (kind = 'link' AND url IS NOT NULL AND media_id IS NULL AND content_type IS NULL AND size_bytes IS NULL)
        OR (kind = 'pdf' AND url IS NULL AND media_id IS NOT NULL AND content_type = 'application/pdf'
            AND size_bytes BETWEEN 1 AND 5242880)
        OR (kind = 'image' AND url IS NULL AND media_id IS NOT NULL AND content_type IN ('image/png', 'image/jpeg')
            AND size_bytes BETWEEN 1 AND 5242880)
    ),
    CONSTRAINT company_resources_url_valid CHECK (
        url IS NULL OR (char_length(url) BETWEEN 9 AND 2048 AND url ~ '^https://[^[:space:][:cntrl:]]+$')
    ),
    CONSTRAINT company_resources_updated_after_created CHECK (updated_at >= created_at)
);

CREATE INDEX idx_company_resources_company_created ON nexora.company_resources (company_id, created_at DESC, id);

ALTER TABLE nexora.company_videos ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.company_resources ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON TABLE nexora.company_videos, nexora.company_resources FROM PUBLIC, app_runtime;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON TABLE nexora.company_videos, nexora.company_resources FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON TABLE nexora.company_videos, nexora.company_resources FROM authenticated;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_platform') THEN
        REVOKE ALL ON TABLE nexora.company_videos, nexora.company_resources FROM app_platform;
    END IF;
END;
$$;

-- Lectura directa bajo RLS; toda escritura pasa por funciones acotadas.
GRANT SELECT ON TABLE nexora.company_videos, nexora.company_resources TO app_runtime;

CREATE POLICY company_videos_select ON nexora.company_videos FOR SELECT TO app_runtime
    USING (nexora.is_active_company_member(company_id)
           AND (status = 'published' OR nexora.can_manage_company_media(company_id)));
CREATE POLICY company_resources_select ON nexora.company_resources FOR SELECT TO app_runtime
    USING (nexora.is_active_company_member(company_id));

CREATE FUNCTION nexora.media_correlation_id()
RETURNS text LANGUAGE sql STABLE SET search_path = pg_catalog AS $$
    SELECT NULLIF(btrim(left(btrim(coalesce(current_setting('app.correlation_id', true), '')), 64)), '')
$$;

-- Bytes ocupados en Storage por Nexora: vídeos no fallidos, recursos con archivo y adjuntos privados.
CREATE FUNCTION nexora.storage_usage_bytes()
RETURNS bigint LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT coalesce((SELECT sum(v.size_bytes) FROM nexora.company_videos v WHERE v.status <> 'failed'), 0)
         + coalesce((SELECT sum(r.size_bytes) FROM nexora.company_resources r WHERE r.media_id IS NOT NULL), 0)
         + coalesce((SELECT sum(m.size_bytes) FROM nexora.private_media m), 0)
$$;

-- Uso de Storage para quien gestiona medios de la empresa: total de la empresa y del proyecto.
CREATE FUNCTION nexora.company_storage_usage(p_company uuid)
RETURNS TABLE (company_bytes bigint, project_bytes bigint)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF NOT nexora.can_manage_company_media(p_company) THEN RETURN; END IF;
    RETURN QUERY SELECT
        coalesce((SELECT sum(v.size_bytes) FROM nexora.company_videos v
                  WHERE v.company_id = p_company AND v.status <> 'failed'), 0)::bigint
          + coalesce((SELECT sum(r.size_bytes) FROM nexora.company_resources r
                      WHERE r.company_id = p_company AND r.media_id IS NOT NULL), 0)::bigint,
        nexora.storage_usage_bytes();
END;
$$;

-- Inicia (o reinicia) la subida de un vídeo con una clave de idempotencia.
-- Resultados: created | restarted | published | in_progress | key_conflict | quota | forbidden | missing.
-- `previous_path` es el objeto de un intento anterior que conviene borrar de Storage.
CREATE FUNCTION nexora.begin_company_video_upload(
    p_company uuid, p_id uuid, p_key uuid, p_title text, p_description text, p_size bigint,
    p_lease_seconds integer, p_quota_bytes bigint
)
RETURNS TABLE (outcome text, video_id uuid, attempt integer, previous_path text)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    v_actor uuid := nexora.current_user_id();
    v_row nexora.company_videos%ROWTYPE;
    v_previous text;
BEGIN
    IF v_actor IS NULL OR NOT nexora.is_active_company_member(p_company) THEN
        RETURN QUERY SELECT 'missing'::text, NULL::uuid, NULL::integer, NULL::text; RETURN;
    END IF;
    IF NOT nexora.can_manage_company_media(p_company) THEN
        RETURN QUERY SELECT 'forbidden'::text, NULL::uuid, NULL::integer, NULL::text; RETURN;
    END IF;
    IF p_lease_seconds NOT BETWEEN 10 AND 3600 THEN
        RAISE EXCEPTION 'invalid lease' USING ERRCODE = '22023';
    END IF;
    -- Serializa por empresa (misma clave y cuota) y globalmente la cuota del proyecto.
    PERFORM pg_advisory_xact_lock(hashtextextended('company_videos:' || p_company::text, 0));
    PERFORM pg_advisory_xact_lock(hashtextextended('nexora_storage_quota', 0));

    SELECT v.* INTO v_row FROM nexora.company_videos v
    WHERE v.company_id = p_company AND v.upload_key = p_key FOR UPDATE;

    IF FOUND THEN
        IF v_row.author_id <> v_actor THEN
            RETURN QUERY SELECT 'key_conflict'::text, NULL::uuid, NULL::integer, NULL::text; RETURN;
        END IF;
        IF v_row.status = 'published' THEN
            RETURN QUERY SELECT 'published'::text, v_row.id, v_row.attempt, NULL::text; RETURN;
        END IF;
        IF v_row.status IN ('uploading', 'scanning') AND v_row.lease_expires_at > now() THEN
            RETURN QUERY SELECT 'in_progress'::text, v_row.id, v_row.attempt, NULL::text; RETURN;
        END IF;
        IF (nexora.storage_usage_bytes()
             - (CASE WHEN v_row.status = 'failed' THEN 0 ELSE v_row.size_bytes END) + p_size > p_quota_bytes) THEN
            RETURN QUERY SELECT 'quota'::text, NULL::uuid, NULL::integer, NULL::text; RETURN;
        END IF;
        v_previous := v_row.storage_path;
        UPDATE nexora.company_videos v
           SET status = 'uploading', attempt = v.attempt + 1, title = p_title, description = p_description,
               size_bytes = p_size, storage_path = NULL, published_at = NULL, failure_reason = NULL,
               lease_expires_at = now() + make_interval(secs => p_lease_seconds),
               updated_at = greatest(now(), v.created_at)
         WHERE v.id = v_row.id
         RETURNING v.* INTO v_row;
        RETURN QUERY SELECT 'restarted'::text, v_row.id, v_row.attempt, v_previous; RETURN;
    END IF;

    IF nexora.storage_usage_bytes() + p_size > p_quota_bytes THEN
        RETURN QUERY SELECT 'quota'::text, NULL::uuid, NULL::integer, NULL::text; RETURN;
    END IF;
    INSERT INTO nexora.company_videos (id, company_id, author_id, upload_key, title, description, size_bytes, lease_expires_at)
    VALUES (p_id, p_company, v_actor, p_key, p_title, p_description, p_size, now() + make_interval(secs => p_lease_seconds))
    RETURNING * INTO v_row;
    RETURN QUERY SELECT 'created'::text, v_row.id, v_row.attempt, NULL::text;
END;
$$;

-- Avanza un intento vivo: renueva la concesión (`uploading`/`scanning`), lo publica o lo marca fallido.
-- Solo el autor y solo el intento vigente; publicar exige seguir gestionando medios en la empresa.
CREATE FUNCTION nexora.advance_company_video_upload(
    p_id uuid, p_attempt integer, p_status text, p_storage_path text, p_failure text, p_lease_seconds integer
)
RETURNS boolean LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    v_row nexora.company_videos%ROWTYPE;
BEGIN
    SELECT v.* INTO v_row FROM nexora.company_videos v WHERE v.id = p_id FOR UPDATE;
    IF NOT FOUND OR v_row.author_id IS DISTINCT FROM nexora.current_user_id() OR v_row.attempt <> p_attempt
       OR v_row.status NOT IN ('uploading', 'scanning') THEN
        RETURN false;
    END IF;
    IF p_status IN ('uploading', 'scanning') THEN
        IF p_lease_seconds NOT BETWEEN 10 AND 3600 THEN RETURN false; END IF;
        UPDATE nexora.company_videos v
           SET status = p_status, lease_expires_at = now() + make_interval(secs => p_lease_seconds),
               updated_at = greatest(now(), v.created_at)
         WHERE v.id = p_id;
    ELSIF p_status = 'published' THEN
        IF NOT nexora.can_manage_company_media(v_row.company_id) THEN RETURN false; END IF;
        UPDATE nexora.company_videos v
           SET status = 'published', storage_path = p_storage_path, lease_expires_at = NULL,
               published_at = now(), updated_at = greatest(now(), v.created_at)
         WHERE v.id = p_id;
        INSERT INTO nexora.audit_events (actor_user_id, company_id, action, target_type, target_id, outcome, correlation_id, metadata)
        VALUES (v_row.author_id, v_row.company_id, 'company_video.published', 'company_video', p_id::text, 'succeeded',
                nexora.media_correlation_id(), jsonb_build_object('sizeBytes', v_row.size_bytes, 'attempt', v_row.attempt));
    ELSIF p_status = 'failed' THEN
        UPDATE nexora.company_videos v
           SET status = 'failed', lease_expires_at = NULL, failure_reason = p_failure,
               updated_at = greatest(now(), v.created_at)
         WHERE v.id = p_id;
    ELSE
        RETURN false;
    END IF;
    RETURN true;
END;
$$;

-- Borra un vídeo: un company_admin activo, o su autor mientras siga gestionando medios. Devuelve la ruta
-- del objeto para borrarlo de Storage; si hay una subida viva no se borra (`in_progress`).
CREATE FUNCTION nexora.delete_company_video(p_company uuid, p_id uuid)
RETURNS TABLE (outcome text, storage_path text)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    v_row nexora.company_videos%ROWTYPE;
    v_actor uuid := nexora.current_user_id();
BEGIN
    SELECT v.* INTO v_row FROM nexora.company_videos v WHERE v.id = p_id AND v.company_id = p_company FOR UPDATE;
    IF NOT FOUND OR v_actor IS NULL OR NOT nexora.is_active_company_member(p_company)
       OR (v_row.status <> 'published' AND NOT nexora.can_manage_company_media(p_company)) THEN
        RETURN QUERY SELECT 'missing'::text, NULL::text; RETURN;
    END IF;
    IF NOT (nexora.is_active_company_admin(p_company)
            OR (v_row.author_id = v_actor AND nexora.can_manage_company_media(p_company))) THEN
        RETURN QUERY SELECT 'forbidden'::text, NULL::text; RETURN;
    END IF;
    IF v_row.status IN ('uploading', 'scanning') AND v_row.lease_expires_at > now() THEN
        RETURN QUERY SELECT 'in_progress'::text, NULL::text; RETURN;
    END IF;
    DELETE FROM nexora.company_videos v WHERE v.id = p_id;
    INSERT INTO nexora.audit_events (actor_user_id, company_id, action, target_type, target_id, outcome, correlation_id, metadata)
    VALUES (v_actor, p_company, 'company_video.deleted', 'company_video', p_id::text, 'succeeded',
            nexora.media_correlation_id(), jsonb_build_object('status', v_row.status));
    RETURN QUERY SELECT 'deleted'::text, v_row.storage_path;
END;
$$;

-- Alta de recurso (enlace o archivo ya analizado y guardado). Resultados: created | quota | forbidden | missing.
CREATE FUNCTION nexora.create_company_resource(
    p_company uuid, p_id uuid, p_title text, p_kind text, p_url text, p_media uuid, p_type text, p_size integer,
    p_quota_bytes bigint
)
RETURNS text LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    v_actor uuid := nexora.current_user_id();
BEGIN
    IF v_actor IS NULL OR NOT nexora.is_active_company_member(p_company) THEN RETURN 'missing'; END IF;
    IF NOT nexora.can_manage_company_media(p_company) THEN RETURN 'forbidden'; END IF;
    IF p_media IS NOT NULL THEN
        PERFORM pg_advisory_xact_lock(hashtextextended('nexora_storage_quota', 0));
        IF nexora.storage_usage_bytes() + coalesce(p_size, 0) > p_quota_bytes THEN RETURN 'quota'; END IF;
    END IF;
    INSERT INTO nexora.company_resources (id, company_id, author_id, title, kind, url, media_id, content_type, size_bytes)
    VALUES (p_id, p_company, v_actor, p_title, p_kind, p_url, p_media, p_type, p_size);
    INSERT INTO nexora.audit_events (actor_user_id, company_id, action, target_type, target_id, outcome, correlation_id, metadata)
    VALUES (v_actor, p_company, 'company_resource.created', 'company_resource', p_id::text, 'succeeded',
            nexora.media_correlation_id(), jsonb_build_object('kind', p_kind));
    RETURN 'created';
END;
$$;

-- Edita título (y URL de un enlace) o borra un recurso. Resultados: updated | deleted | forbidden | missing | invalid.
-- Al borrar devuelve el `media_id` para retirarlo de Storage.
CREATE FUNCTION nexora.change_company_resource(
    p_company uuid, p_id uuid, p_action text, p_title text, p_url text
)
RETURNS TABLE (outcome text, media_id uuid)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    v_row nexora.company_resources%ROWTYPE;
    v_actor uuid := nexora.current_user_id();
BEGIN
    SELECT r.* INTO v_row FROM nexora.company_resources r WHERE r.id = p_id AND r.company_id = p_company FOR UPDATE;
    IF NOT FOUND OR v_actor IS NULL OR NOT nexora.is_active_company_member(p_company) THEN
        RETURN QUERY SELECT 'missing'::text, NULL::uuid; RETURN;
    END IF;
    IF NOT (nexora.is_active_company_admin(p_company)
            OR (v_row.author_id = v_actor AND nexora.can_manage_company_media(p_company))) THEN
        RETURN QUERY SELECT 'forbidden'::text, NULL::uuid; RETURN;
    END IF;
    IF p_action = 'update' THEN
        IF p_url IS NOT NULL AND v_row.kind <> 'link' THEN
            RETURN QUERY SELECT 'invalid'::text, NULL::uuid; RETURN;
        END IF;
        UPDATE nexora.company_resources r
           SET title = coalesce(p_title, r.title), url = coalesce(p_url, r.url),
               updated_at = greatest(now(), r.created_at)
         WHERE r.id = p_id;
        INSERT INTO nexora.audit_events (actor_user_id, company_id, action, target_type, target_id, outcome, correlation_id)
        VALUES (v_actor, p_company, 'company_resource.updated', 'company_resource', p_id::text, 'succeeded',
                nexora.media_correlation_id());
        RETURN QUERY SELECT 'updated'::text, NULL::uuid; RETURN;
    ELSIF p_action = 'delete' THEN
        DELETE FROM nexora.company_resources r WHERE r.id = p_id;
        INSERT INTO nexora.audit_events (actor_user_id, company_id, action, target_type, target_id, outcome, correlation_id, metadata)
        VALUES (v_actor, p_company, 'company_resource.deleted', 'company_resource', p_id::text, 'succeeded',
                nexora.media_correlation_id(), jsonb_build_object('kind', v_row.kind));
        RETURN QUERY SELECT 'deleted'::text, v_row.media_id; RETURN;
    END IF;
    RETURN QUERY SELECT 'invalid'::text, NULL::uuid;
END;
$$;

REVOKE ALL ON FUNCTION nexora.can_manage_company_media(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.media_correlation_id() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.storage_usage_bytes() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.company_storage_usage(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.begin_company_video_upload(uuid, uuid, uuid, text, text, bigint, integer, bigint) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.advance_company_video_upload(uuid, integer, text, text, text, integer) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.delete_company_video(uuid, uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.create_company_resource(uuid, uuid, text, text, text, uuid, text, integer, bigint) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.change_company_resource(uuid, uuid, text, text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.can_manage_company_media(uuid),
    nexora.company_storage_usage(uuid),
    nexora.begin_company_video_upload(uuid, uuid, uuid, text, text, bigint, integer, bigint),
    nexora.advance_company_video_upload(uuid, integer, text, text, text, integer),
    nexora.delete_company_video(uuid, uuid),
    nexora.create_company_resource(uuid, uuid, text, text, text, uuid, text, integer, bigint),
    nexora.change_company_resource(uuid, uuid, text, text, text) TO app_runtime;
