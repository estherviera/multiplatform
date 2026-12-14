-- Fase 1 (Android sobre Supabase) · muro por empresa (publicaciones, comentarios, reacciones y denuncias).
-- Aditiva sobre V1–V26. Sigue el modelo de la comunidad de curso (V15/V17):
-- * Leen y escriben los miembros activos de una empresa activa (`is_active_company_member`).
-- * Modera el `company_admin` activo: retira contenido ajeno y resuelve denuncias. Ambas acciones se auditan.
-- * Publicaciones y comentarios son inmutables para app_runtime; retirar pasa por una función que exige ser
--   autor o administrador. El texto retirado se conserva como prueba y la API no lo devuelve.
-- * Un comentario cuelga de una publicación visible de la misma empresa (un nivel). Nadie reacciona, comenta
--   ni denuncia contenido retirado, ni denuncia lo propio; una denuncia por persona y contenido.
-- * Un comentario notifica al autor de la publicación (preferencia `community_events_enabled`).

CREATE TABLE nexora.company_feed_items (
    id uuid PRIMARY KEY,
    company_id uuid NOT NULL REFERENCES nexora.companies(id) ON DELETE RESTRICT,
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
    CONSTRAINT company_feed_items_id_company_unique UNIQUE (id, company_id),
    CONSTRAINT company_feed_items_parent_fkey FOREIGN KEY (parent_id, company_id)
        REFERENCES nexora.company_feed_items(id, company_id) ON DELETE RESTRICT,
    CONSTRAINT company_feed_items_kind_valid CHECK (kind IN ('post', 'comment')),
    CONSTRAINT company_feed_items_shape_valid CHECK (
        (kind = 'post' AND parent_id IS NULL AND char_length(body) <= 10000)
        OR (kind = 'comment' AND parent_id IS NOT NULL AND title IS NULL AND char_length(body) <= 4000)
    ),
    CONSTRAINT company_feed_items_title_valid CHECK (
        title IS NULL OR (title = btrim(title) AND char_length(title) BETWEEN 1 AND 200)
    ),
    CONSTRAINT company_feed_items_body_valid CHECK (body = btrim(body) AND char_length(body) >= 1),
    CONSTRAINT company_feed_items_links_valid CHECK (jsonb_typeof(links) = 'array' AND jsonb_array_length(links) <= 5),
    CONSTRAINT company_feed_items_status_valid CHECK (status IN ('visible', 'removed')),
    CONSTRAINT company_feed_items_removal_valid CHECK (
        (status = 'visible' AND removed_by IS NULL AND removed_at IS NULL)
        OR (status = 'removed' AND removed_by IS NOT NULL AND removed_at IS NOT NULL)
    )
);

CREATE INDEX idx_company_feed_posts ON nexora.company_feed_items (company_id, created_at DESC, id) WHERE kind = 'post';
CREATE INDEX idx_company_feed_comments ON nexora.company_feed_items (parent_id, created_at, id) WHERE kind = 'comment';

CREATE TABLE nexora.company_feed_reactions (
    item_id uuid NOT NULL,
    company_id uuid NOT NULL,
    user_id uuid NOT NULL DEFAULT nexora.current_user_id() REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    kind text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT company_feed_reactions_pkey PRIMARY KEY (item_id, user_id, kind),
    CONSTRAINT company_feed_reactions_item_fkey FOREIGN KEY (item_id, company_id)
        REFERENCES nexora.company_feed_items(id, company_id) ON DELETE RESTRICT,
    CONSTRAINT company_feed_reactions_kind_valid CHECK (kind IN ('like', 'useful', 'insightful'))
);

CREATE TABLE nexora.company_feed_reports (
    id uuid PRIMARY KEY,
    item_id uuid NOT NULL,
    company_id uuid NOT NULL,
    reporter_id uuid NOT NULL DEFAULT nexora.current_user_id() REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    reason text NOT NULL,
    details text NULL,
    status text NOT NULL DEFAULT 'open',
    created_at timestamptz NOT NULL DEFAULT now(),
    resolved_by uuid NULL REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    resolved_at timestamptz NULL,
    CONSTRAINT company_feed_reports_item_fkey FOREIGN KEY (item_id, company_id)
        REFERENCES nexora.company_feed_items(id, company_id) ON DELETE RESTRICT,
    CONSTRAINT company_feed_reports_one_per_reporter UNIQUE (item_id, reporter_id),
    CONSTRAINT company_feed_reports_reason_valid CHECK (reason IN ('spam', 'abuse', 'off_topic', 'other')),
    CONSTRAINT company_feed_reports_details_valid CHECK (
        details IS NULL OR (details = btrim(details) AND char_length(details) BETWEEN 1 AND 500)
    ),
    CONSTRAINT company_feed_reports_status_valid CHECK (status IN ('open', 'dismissed', 'actioned')),
    CONSTRAINT company_feed_reports_resolution_valid CHECK (
        (status = 'open' AND resolved_by IS NULL AND resolved_at IS NULL)
        OR (status <> 'open' AND resolved_by IS NOT NULL AND resolved_at IS NOT NULL)
    )
);

CREATE INDEX idx_company_feed_reports_open ON nexora.company_feed_reports (company_id, created_at, id) WHERE status = 'open';

ALTER TABLE nexora.company_feed_items ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.company_feed_reactions ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.company_feed_reports ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON TABLE nexora.company_feed_items, nexora.company_feed_reactions, nexora.company_feed_reports
    FROM PUBLIC, app_runtime;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON TABLE nexora.company_feed_items, nexora.company_feed_reactions, nexora.company_feed_reports FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON TABLE nexora.company_feed_items, nexora.company_feed_reactions, nexora.company_feed_reports FROM authenticated;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_platform') THEN
        REVOKE ALL ON TABLE nexora.company_feed_items, nexora.company_feed_reactions, nexora.company_feed_reports FROM app_platform;
    END IF;
END;
$$;

GRANT SELECT, INSERT ON TABLE nexora.company_feed_items TO app_runtime;
GRANT SELECT, INSERT, DELETE ON TABLE nexora.company_feed_reactions TO app_runtime;
GRANT SELECT, INSERT ON TABLE nexora.company_feed_reports TO app_runtime;

CREATE POLICY company_feed_items_select ON nexora.company_feed_items FOR SELECT TO app_runtime
    USING (nexora.is_active_company_member(company_id));
CREATE POLICY company_feed_items_insert ON nexora.company_feed_items FOR INSERT TO app_runtime
    WITH CHECK (author_id = nexora.current_user_id() AND nexora.is_active_company_member(company_id));
CREATE POLICY company_feed_reactions_select ON nexora.company_feed_reactions FOR SELECT TO app_runtime
    USING (nexora.is_active_company_member(company_id));
CREATE POLICY company_feed_reactions_insert ON nexora.company_feed_reactions FOR INSERT TO app_runtime
    WITH CHECK (user_id = nexora.current_user_id() AND nexora.is_active_company_member(company_id));
CREATE POLICY company_feed_reactions_delete ON nexora.company_feed_reactions FOR DELETE TO app_runtime
    USING (user_id = nexora.current_user_id() AND nexora.is_active_company_member(company_id));
CREATE POLICY company_feed_reports_select ON nexora.company_feed_reports FOR SELECT TO app_runtime
    USING (nexora.is_active_company_member(company_id)
           AND (reporter_id = nexora.current_user_id() OR nexora.is_active_company_admin(company_id)));
CREATE POLICY company_feed_reports_insert ON nexora.company_feed_reports FOR INSERT TO app_runtime
    WITH CHECK (reporter_id = nexora.current_user_id() AND status = 'open'
                AND nexora.is_active_company_member(company_id));

-- Comentarios sobre publicaciones visibles de la misma empresa, serializados con la moderación del padre.
CREATE FUNCTION nexora.guard_company_feed_item()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF NEW.status <> 'visible' OR NEW.removed_by IS NOT NULL OR NEW.removed_at IS NOT NULL THEN
        RAISE EXCEPTION 'new content must be visible' USING ERRCODE = '23514';
    END IF;
    IF NEW.kind = 'comment' THEN
        PERFORM 1 FROM nexora.company_feed_items p
        WHERE p.id = NEW.parent_id AND p.company_id = NEW.company_id AND p.kind = 'post' AND p.status = 'visible'
        FOR SHARE;
        IF NOT FOUND THEN
            RAISE EXCEPTION 'comments attach to visible posts of the same company' USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER company_feed_items_guard
    BEFORE INSERT ON nexora.company_feed_items
    FOR EACH ROW EXECUTE FUNCTION nexora.guard_company_feed_item();

CREATE FUNCTION nexora.guard_company_feed_reaction()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    PERFORM 1 FROM nexora.company_feed_items i
    WHERE i.id = NEW.item_id AND i.company_id = NEW.company_id AND i.status = 'visible'
    FOR SHARE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'removed content accepts no reactions' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER company_feed_reactions_guard
    BEFORE INSERT ON nexora.company_feed_reactions
    FOR EACH ROW EXECUTE FUNCTION nexora.guard_company_feed_reaction();

CREATE FUNCTION nexora.guard_company_feed_report()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    PERFORM 1 FROM nexora.company_feed_items i
    WHERE i.id = NEW.item_id AND i.company_id = NEW.company_id
      AND i.status = 'visible' AND i.author_id <> NEW.reporter_id
    FOR SHARE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'only visible content of other people can be reported' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER company_feed_reports_guard
    BEFORE INSERT ON nexora.company_feed_reports
    FOR EACH ROW EXECUTE FUNCTION nexora.guard_company_feed_report();

-- Rol del llamante en el muro. Con p_lock bloquea en modo compartido la empresa y su propia membresía para
-- serializar la escritura con una suspensión; las lecturas pasan p_lock = false (solo lectura).
CREATE FUNCTION nexora.lock_company_feed_access(p_company uuid, p_lock boolean)
RETURNS TABLE (is_member boolean, is_admin boolean)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF nexora.current_user_id() IS NULL THEN RETURN; END IF;
    IF p_lock THEN
        PERFORM 1 FROM nexora.companies c WHERE c.id = p_company FOR SHARE;
        PERFORM 1 FROM nexora.company_memberships m
        WHERE m.company_id = p_company AND m.user_id = nexora.current_user_id() FOR SHARE;
    END IF;
    RETURN QUERY SELECT nexora.is_active_company_member(p_company), nexora.is_active_company_admin(p_company);
END;
$$;

-- Retira contenido: su autor o un company_admin activo. La retirada por moderación se audita.
CREATE FUNCTION nexora.remove_company_feed_item(p_item uuid, p_at timestamptz)
RETURNS boolean LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    item_row nexora.company_feed_items%ROWTYPE;
    v_actor uuid := nexora.current_user_id();
BEGIN
    SELECT i.* INTO item_row FROM nexora.company_feed_items i WHERE i.id = p_item FOR UPDATE;
    IF NOT FOUND OR v_actor IS NULL OR NOT nexora.is_active_company_member(item_row.company_id)
       OR NOT (item_row.author_id = v_actor OR nexora.is_active_company_admin(item_row.company_id)) THEN
        RETURN false;
    END IF;
    IF item_row.status = 'visible' THEN
        UPDATE nexora.company_feed_items
           SET status = 'removed', removed_by = v_actor, removed_at = p_at
         WHERE id = p_item;
        IF item_row.author_id <> v_actor THEN
            INSERT INTO nexora.audit_events (actor_user_id, company_id, action, target_type, target_id, outcome, correlation_id, metadata)
            VALUES (v_actor, item_row.company_id, 'company_feed.item_removed', 'company_feed_item', p_item::text, 'succeeded',
                    NULLIF(btrim(left(btrim(coalesce(current_setting('app.correlation_id', true), '')), 64)), ''),
                    jsonb_build_object('kind', item_row.kind));
        END IF;
    END IF;
    RETURN true;
END;
$$;

-- Cierra una denuncia abierta: solo un company_admin activo de la empresa. Se audita.
CREATE FUNCTION nexora.resolve_company_feed_report(p_report uuid, p_status text, p_at timestamptz)
RETURNS boolean LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    report_row nexora.company_feed_reports%ROWTYPE;
BEGIN
    IF p_status NOT IN ('dismissed', 'actioned') THEN RETURN false; END IF;
    SELECT r.* INTO report_row FROM nexora.company_feed_reports r WHERE r.id = p_report FOR UPDATE;
    IF NOT FOUND OR report_row.status <> 'open' OR NOT nexora.is_active_company_admin(report_row.company_id) THEN
        RETURN false;
    END IF;
    UPDATE nexora.company_feed_reports
       SET status = p_status, resolved_by = nexora.current_user_id(), resolved_at = p_at
     WHERE id = p_report;
    INSERT INTO nexora.audit_events (actor_user_id, company_id, action, target_type, target_id, outcome, correlation_id, metadata)
    VALUES (nexora.current_user_id(), report_row.company_id, 'company_feed.report_resolved', 'company_feed_report',
            p_report::text, 'succeeded',
            NULLIF(btrim(left(btrim(coalesce(current_setting('app.correlation_id', true), '')), 64)), ''),
            jsonb_build_object('resolution', p_status, 'reason', report_row.reason));
    RETURN true;
END;
$$;

-- Notificación al autor de la publicación cuando otra persona comenta.
ALTER TABLE nexora.notifications DROP CONSTRAINT notifications_kind_check;
ALTER TABLE nexora.notifications ADD CONSTRAINT notifications_kind_check
    CHECK (kind IN ('company_invitation', 'certificate_issued', 'community_comment', 'company_feed_comment'));
ALTER TABLE nexora.notifications DROP CONSTRAINT notifications_target_type_check;
ALTER TABLE nexora.notifications ADD CONSTRAINT notifications_target_type_check
    CHECK (target_type IN ('company_invitation', 'course_certificate', 'community_comment', 'company_feed_comment'));

CREATE FUNCTION nexora.notify_on_company_feed_comment()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    v_parent_author_id uuid;
    v_company_name text;
    v_in_app boolean := true;
    v_enabled boolean := true;
BEGIN
    IF NEW.kind <> 'comment' OR NEW.parent_id IS NULL OR NEW.status <> 'visible' THEN
        RETURN NULL;
    END IF;

    SELECT p.author_id, co.name INTO v_parent_author_id, v_company_name
    FROM nexora.company_feed_items p
    JOIN nexora.companies co ON co.id = p.company_id
    WHERE p.id = NEW.parent_id AND p.company_id = NEW.company_id AND p.status = 'visible';

    IF NOT FOUND OR v_parent_author_id IS NULL OR v_parent_author_id = NEW.author_id THEN
        RETURN NULL;
    END IF;

    SELECT COALESCE(np.in_app_enabled, true), COALESCE(np.community_events_enabled, true)
    INTO v_in_app, v_enabled
    FROM nexora.notification_preferences np
    WHERE np.user_id = v_parent_author_id;

    IF NOT COALESCE(v_in_app, true) OR NOT COALESCE(v_enabled, true) THEN
        RETURN NULL;
    END IF;

    INSERT INTO nexora.notifications (recipient_user_id, company_id, course_id, kind, title, body, target_type, target_id)
    VALUES (
        v_parent_author_id,
        NEW.company_id,
        NULL,
        'company_feed_comment',
        'Nuevo comentario en el muro',
        btrim('Han respondido a tu publicación en el muro de ' || btrim(left(btrim(COALESCE(v_company_name, 'tu empresa')), 120)) || '.'),
        'company_feed_comment',
        NEW.id::text
    )
    ON CONFLICT (recipient_user_id, kind, target_id) DO NOTHING;

    RETURN NULL;
END;
$$;

CREATE TRIGGER trg_company_feed_items_notify_comment
    AFTER INSERT ON nexora.company_feed_items
    FOR EACH ROW EXECUTE FUNCTION nexora.notify_on_company_feed_comment();

REVOKE ALL ON FUNCTION nexora.guard_company_feed_item() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.guard_company_feed_reaction() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.guard_company_feed_report() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.notify_on_company_feed_comment() FROM PUBLIC, app_runtime;
REVOKE ALL ON FUNCTION nexora.lock_company_feed_access(uuid, boolean) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.remove_company_feed_item(uuid, timestamptz) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.resolve_company_feed_report(uuid, text, timestamptz) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.lock_company_feed_access(uuid, boolean) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.remove_company_feed_item(uuid, timestamptz) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.resolve_company_feed_report(uuid, text, timestamptz) TO app_runtime;
