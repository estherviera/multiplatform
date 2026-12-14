CREATE TABLE nexora.disabled_accounts (
    user_id uuid PRIMARY KEY,
    disabled_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE nexora.disabled_accounts ENABLE ROW LEVEL SECURITY;

CREATE FUNCTION nexora.account_access_allowed(p_user uuid, p_session uuid)
RETURNS boolean LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE allowed boolean;
BEGIN
    IF p_user IS NULL OR EXISTS (SELECT 1 FROM nexora.disabled_accounts WHERE user_id = p_user) THEN
        RETURN false;
    END IF;
    IF to_regclass('nexora.auth_account_sessions') IS NOT NULL THEN
        EXECUTE 'SELECT EXISTS (SELECT 1 FROM nexora.auth_account_sessions
            WHERE id = $1 AND user_id = $2 AND (not_after IS NULL OR not_after > now()))'
            INTO allowed USING p_session, p_user;
        RETURN allowed;
    END IF;
    RETURN true;
END $$;

CREATE FUNCTION nexora.protect_disabled_company_admin()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF NEW.role = 'company_admin' AND NEW.status = 'active' THEN
        PERFORM pg_advisory_xact_lock(hashtextextended('nexora.account:' || NEW.user_id::text, 0));
        IF EXISTS (SELECT 1 FROM nexora.disabled_accounts WHERE user_id = NEW.user_id) THEN
            RAISE EXCEPTION USING ERRCODE = '23514', MESSAGE = 'Globally disabled account cannot administer a company';
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER trg_disabled_company_admin BEFORE INSERT OR UPDATE OF role, status ON nexora.company_memberships
FOR EACH ROW EXECUTE FUNCTION nexora.protect_disabled_company_admin();

CREATE FUNCTION nexora_platform.set_account_disabled(p_actor uuid, p_target uuid, p_disabled boolean, p_request text)
RETURNS text LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE result text := 'ok';
BEGIN
    PERFORM pg_advisory_xact_lock(hashtextextended('nexora.account:' || p_target::text, 0));
    IF p_actor = p_target THEN
        result := 'self_suspension_forbidden';
    ELSIF NOT EXISTS (SELECT 1 FROM nexora.auth_account_directory WHERE id = p_target) THEN
        result := 'user_not_found';
    ELSIF p_disabled AND EXISTS (SELECT 1 FROM nexora.company_memberships
            WHERE user_id = p_target AND role = 'company_admin' AND status = 'active') THEN
        result := 'transfer_company_admin_first';
    ELSIF p_disabled THEN
        INSERT INTO nexora.disabled_accounts(user_id) VALUES (p_target) ON CONFLICT DO NOTHING;
    ELSE
        DELETE FROM nexora.disabled_accounts WHERE user_id = p_target;
    END IF;
    INSERT INTO nexora.audit_events(actor_user_id, action, target_type, target_id, outcome, correlation_id)
    VALUES (p_actor, CASE WHEN p_disabled THEN 'account.suspended' ELSE 'account.reactivated' END,
        'user', p_target::text, CASE WHEN result = 'ok' THEN 'succeeded' ELSE 'denied' END,
        NULLIF(btrim(left(p_request, 64)), ''));
    RETURN result;
END $$;

CREATE FUNCTION nexora_platform.account_rows(
    p_target uuid, p_search text, p_company uuid, p_role text, p_status text, p_limit integer, p_offset integer
)
RETURNS TABLE (id uuid, email text, display_name text, status text, memberships jsonb)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    RETURN QUERY
    SELECT a.id, a.email, p.display_name,
        CASE WHEN d.user_id IS NOT NULL THEN 'disabled' WHEN a.confirmed THEN 'active' ELSE 'unconfirmed' END,
        COALESCE((SELECT jsonb_agg(jsonb_build_object('companyId', m.company_id, 'companyName', c.name,
            'role', m.role, 'status', m.status) ORDER BY c.name, m.company_id)
            FROM nexora.company_memberships m JOIN nexora.companies c ON c.id = m.company_id WHERE m.user_id = a.id), '[]'::jsonb)
    FROM nexora.auth_account_directory a
    LEFT JOIN nexora.profiles p ON p.id = a.id
    LEFT JOIN nexora.disabled_accounts d ON d.user_id = a.id
    WHERE (p_target IS NULL OR p_target = a.id)
        AND (p_search IS NULL OR strpos(lower(a.email), lower(p_search)) > 0
            OR strpos(lower(p.display_name), lower(p_search)) > 0)
        AND (p_status IS NULL OR p_status = CASE WHEN d.user_id IS NOT NULL THEN 'disabled'
            WHEN a.confirmed THEN 'active' ELSE 'unconfirmed' END)
        AND ((p_company IS NULL AND p_role IS NULL) OR EXISTS (SELECT 1 FROM nexora.company_memberships m
            WHERE m.user_id = a.id AND (p_company IS NULL OR p_company = m.company_id)
            AND (p_role IS NULL OR p_role = m.role)))
    ORDER BY a.email, a.id LIMIT least(greatest(p_limit, 1), 101) OFFSET greatest(p_offset, 0);
END $$;

CREATE FUNCTION nexora_platform.account_companies(p_limit integer, p_offset integer)
RETURNS TABLE (id uuid, name text) LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT id, name FROM nexora.companies WHERE status = 'active' ORDER BY name, id
    LIMIT least(greatest(p_limit, 1), 101) OFFSET greatest(p_offset, 0)
$$;

CREATE FUNCTION nexora.user_admin_scope(p_actor uuid, p_company uuid, p_global boolean)
RETURNS boolean LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT p_actor IS NOT NULL AND EXISTS (SELECT 1 FROM nexora.companies c
    WHERE c.id = p_company AND c.status = 'active' AND (p_global OR EXISTS (
        SELECT 1 FROM nexora.company_memberships m WHERE m.company_id = c.id AND m.user_id = p_actor
        AND m.role = 'company_admin' AND m.status = 'active')))
$$;

CREATE FUNCTION nexora.lookup_invitee(p_actor uuid, p_company uuid, p_email text, p_global boolean)
RETURNS TABLE (id uuid, confirmed boolean) LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF NOT nexora.user_admin_scope(p_actor, p_company, p_global) THEN RETURN; END IF;
    RETURN QUERY SELECT a.id, a.confirmed FROM nexora.auth_account_directory a WHERE a.email = p_email LIMIT 1;
END $$;

CREATE FUNCTION nexora.company_invitee(p_company uuid, p_email text)
RETURNS TABLE (id uuid, confirmed boolean) LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT * FROM nexora.lookup_invitee(nexora.current_user_id(), p_company, p_email, false)
$$;
CREATE FUNCTION nexora.can_administer_users()
RETURNS boolean LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT EXISTS (SELECT 1 FROM nexora.company_memberships m JOIN nexora.companies c ON c.id = m.company_id
        WHERE m.user_id = nexora.current_user_id() AND m.role = 'company_admin' AND m.status = 'active' AND c.status = 'active')
$$;
CREATE FUNCTION nexora.my_invitation_company_name(p_invitation uuid)
RETURNS text LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT c.name FROM nexora.company_invitations i JOIN nexora.companies c ON c.id = i.company_id
    WHERE i.id = p_invitation AND i.invitee_user_id = nexora.current_user_id()
$$;
CREATE FUNCTION nexora_platform.company_invitee(p_actor uuid, p_company uuid, p_email text)
RETURNS TABLE (id uuid, confirmed boolean) LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT * FROM nexora.lookup_invitee(p_actor, p_company, p_email, true)
$$;
CREATE FUNCTION nexora_platform.account_company_available(p_actor uuid, p_company uuid)
RETURNS boolean LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT nexora.user_admin_scope(p_actor, p_company, true)
$$;

CREATE FUNCTION nexora.manage_email_invitation(
    p_actor uuid, p_company uuid, p_target uuid, p_role text, p_invitation uuid, p_action text, p_request text, p_global boolean
)
RETURNS TABLE (id uuid, invitee_id uuid, email text, role text, status text, expires_at timestamptz, confirmed boolean, notify boolean)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE inv nexora.company_invitations%ROWTYPE;
DECLARE recipient record;
DECLARE should_notify boolean := false;
BEGIN
    PERFORM 1 FROM nexora.companies WHERE companies.id = p_company FOR UPDATE;
    IF NOT nexora.user_admin_scope(p_actor, p_company, p_global) THEN RETURN; END IF;
    PERFORM set_config('app.user_id', p_actor::text, true);
    PERFORM set_config('app.correlation_id', COALESCE(p_request, ''), true);

    IF p_action = 'create' THEN
        SELECT a.* INTO recipient FROM nexora.auth_account_directory a WHERE a.id = p_target;
        IF NOT FOUND OR NOT EXISTS (SELECT 1 FROM nexora.profiles p WHERE p.id = p_actor) THEN RETURN; END IF;
        INSERT INTO nexora.profiles(id, display_name) VALUES (p_target, 'Usuario de Nexora') ON CONFLICT DO NOTHING;
        IF EXISTS (SELECT 1 FROM nexora.company_memberships m WHERE m.company_id = p_company
            AND m.user_id = p_target AND m.status <> 'invited') THEN
            RETURN QUERY SELECT NULL::uuid, p_target, recipient.email, p_role, 'membership_already_exists', NULL::timestamptz, recipient.confirmed, false;
            RETURN;
        END IF;
        SELECT i.* INTO inv FROM nexora.company_invitations i WHERE i.company_id = p_company
            AND i.invitee_user_id = p_target AND i.status = 'pending' FOR UPDATE;
        IF FOUND AND inv.expires_at <= now() THEN
            UPDATE nexora.company_invitations i SET status = 'revoked', responded_at = now(), updated_at = now() WHERE i.id = inv.id;
            inv.id := NULL;
        END IF;
        IF inv.id IS NULL THEN
            INSERT INTO nexora.company_invitations(company_id, invitee_user_id, invited_by_user_id, role, expires_at)
            VALUES (p_company, p_target, p_actor, p_role, now() + interval '7 days') RETURNING * INTO inv;
            should_notify := true;
        ELSIF inv.role <> p_role THEN
            RETURN QUERY SELECT NULL::uuid, p_target, recipient.email, p_role, 'invitation_conflict', NULL::timestamptz, recipient.confirmed, false;
            RETURN;
        END IF;
    ELSE
        SELECT i.* INTO inv FROM nexora.company_invitations i WHERE i.company_id = p_company AND i.id = p_invitation FOR UPDATE;
        IF NOT FOUND THEN RETURN; END IF;
        SELECT a.* INTO recipient FROM nexora.auth_account_directory a WHERE a.id = inv.invitee_user_id;
        IF NOT FOUND THEN RETURN; END IF;
        IF p_action = 'revoke' AND inv.status = 'pending' THEN
            UPDATE nexora.company_invitations i SET status = 'revoked', responded_at = now(), updated_at = now()
            WHERE i.id = inv.id RETURNING * INTO inv;
        ELSIF p_action = 'resend' AND inv.status = 'pending' THEN
            should_notify := inv.expires_at > now();
        END IF;
    END IF;
    RETURN QUERY SELECT inv.id, inv.invitee_user_id, recipient.email, inv.role,
        CASE WHEN inv.status = 'pending' AND inv.expires_at <= now() THEN 'expired' ELSE inv.status END,
        inv.expires_at, recipient.confirmed, should_notify;
END $$;

CREATE FUNCTION nexora.company_manage_email_invitation(uuid, uuid, text, uuid, text, text)
RETURNS TABLE (id uuid, invitee_id uuid, email text, role text, status text, expires_at timestamptz, confirmed boolean, notify boolean)
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT * FROM nexora.manage_email_invitation(nexora.current_user_id(), $1, $2, $3, $4, $5, $6, false)
$$;
CREATE FUNCTION nexora_platform.company_manage_email_invitation(uuid, uuid, uuid, text, uuid, text, text)
RETURNS TABLE (id uuid, invitee_id uuid, email text, role text, status text, expires_at timestamptz, confirmed boolean, notify boolean)
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT * FROM nexora.manage_email_invitation($1, $2, $3, $4, $5, $6, $7, true)
$$;

CREATE FUNCTION nexora.list_user_admin_company(p_actor uuid, p_company uuid, p_invitations boolean, p_limit integer, p_offset integer, p_global boolean)
RETURNS TABLE (id uuid, user_id uuid, email text, display_name text, role text, status text, disabled boolean)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF NOT nexora.user_admin_scope(p_actor, p_company, p_global) THEN RETURN; END IF;
    IF p_invitations THEN
        RETURN QUERY SELECT i.id, i.invitee_user_id, a.email, p.display_name, i.role,
            CASE WHEN i.status = 'pending' AND i.expires_at <= now() THEN 'expired' ELSE i.status END, d.user_id IS NOT NULL
        FROM nexora.company_invitations i JOIN nexora.profiles p ON p.id = i.invitee_user_id
        LEFT JOIN nexora.auth_account_directory a ON a.id = p.id LEFT JOIN nexora.disabled_accounts d ON d.user_id = p.id
        WHERE i.company_id = p_company ORDER BY i.created_at DESC, i.id LIMIT least(greatest(p_limit, 1), 101) OFFSET greatest(p_offset, 0);
    ELSE
        RETURN QUERY SELECT m.user_id, m.user_id, a.email, p.display_name, m.role, m.status, d.user_id IS NOT NULL
        FROM nexora.company_memberships m JOIN nexora.profiles p ON p.id = m.user_id
        LEFT JOIN nexora.auth_account_directory a ON a.id = p.id LEFT JOIN nexora.disabled_accounts d ON d.user_id = p.id
        WHERE m.company_id = p_company ORDER BY p.display_name, m.user_id LIMIT least(greatest(p_limit, 1), 101) OFFSET greatest(p_offset, 0);
    END IF;
END $$;
CREATE FUNCTION nexora.company_user_admin_rows(uuid, boolean, integer, integer)
RETURNS TABLE (id uuid, user_id uuid, email text, display_name text, role text, status text, disabled boolean)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT * FROM nexora.list_user_admin_company(nexora.current_user_id(), $1, $2, $3, $4, false)
$$;
CREATE FUNCTION nexora_platform.company_user_admin_rows(uuid, uuid, boolean, integer, integer)
RETURNS TABLE (id uuid, user_id uuid, email text, display_name text, role text, status text, disabled boolean)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT * FROM nexora.list_user_admin_company($1, $2, $3, $4, $5, true)
$$;

CREATE FUNCTION nexora.account_mail_audit(p_actor uuid, p_company uuid, p_target uuid, p_action text, p_ok boolean, p_global boolean)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    IF p_target IS NULL OR p_actor IS NULL OR p_action NOT IN ('account.invitation_email', 'account.recovery_email') OR
        (p_company IS NULL AND NOT p_global) OR
        (p_company IS NOT NULL AND NOT nexora.user_admin_scope(p_actor, p_company, p_global)) THEN RETURN; END IF;
    INSERT INTO nexora.audit_events(actor_user_id, company_id, action, target_type, target_id, outcome)
    VALUES (p_actor, p_company, p_action, 'user', p_target::text, CASE WHEN p_ok THEN 'succeeded' ELSE 'failed' END);
END $$;
CREATE FUNCTION nexora.company_account_mail_audit(uuid, uuid, text, boolean)
RETURNS void LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT nexora.account_mail_audit(nexora.current_user_id(), $1, $2, $3, $4, false)
$$;
CREATE FUNCTION nexora_platform.account_mail_audit(uuid, uuid, uuid, text, boolean)
RETURNS void LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog AS $$
    SELECT nexora.account_mail_audit($1, $2, $3, $4, $5, true)
$$;

REVOKE ALL ON ALL FUNCTIONS IN SCHEMA nexora_platform FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.account_access_allowed(uuid, uuid),
    nexora.protect_disabled_company_admin(), nexora.user_admin_scope(uuid, uuid, boolean),
    nexora.lookup_invitee(uuid, uuid, text, boolean), nexora.company_invitee(uuid, text), nexora.can_administer_users(),
    nexora.my_invitation_company_name(uuid),
    nexora.manage_email_invitation(uuid, uuid, uuid, text, uuid, text, text, boolean),
    nexora.company_manage_email_invitation(uuid, uuid, text, uuid, text, text),
    nexora.list_user_admin_company(uuid, uuid, boolean, integer, integer, boolean),
    nexora.company_user_admin_rows(uuid, boolean, integer, integer),
    nexora.account_mail_audit(uuid, uuid, uuid, text, boolean, boolean),
    nexora.company_account_mail_audit(uuid, uuid, text, boolean) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.account_access_allowed(uuid, uuid), nexora.company_invitee(uuid, text), nexora.can_administer_users(),
    nexora.my_invitation_company_name(uuid),
    nexora.company_manage_email_invitation(uuid, uuid, text, uuid, text, text), nexora.company_user_admin_rows(uuid, boolean, integer, integer),
    nexora.company_account_mail_audit(uuid, uuid, text, boolean) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora_platform.set_account_disabled(uuid, uuid, boolean, text),
    nexora_platform.account_rows(uuid, text, uuid, text, text, integer, integer), nexora_platform.account_companies(integer, integer),
    nexora_platform.company_invitee(uuid, uuid, text), nexora_platform.account_company_available(uuid, uuid),
    nexora_platform.company_manage_email_invitation(uuid, uuid, uuid, text, uuid, text, text),
    nexora_platform.company_user_admin_rows(uuid, uuid, boolean, integer, integer),
    nexora_platform.account_mail_audit(uuid, uuid, uuid, text, boolean) TO app_platform;
