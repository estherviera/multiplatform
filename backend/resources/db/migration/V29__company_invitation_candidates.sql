-- Fase 1 (Android sobre Supabase) · candidatos para invitar dentro de la app, por correo exacto.
-- Aditiva sobre V1–V28. Requiere la vista `nexora.auth_account_directory` de
-- `infra/hosted/prepare-account-auth.sql` (si falta, la API responde 503 `account_directory_unavailable`).
--
-- * Solo un `company_admin` activo de una empresa activa puede consultar, y solo por correo exacto
--   (normalizado en minúsculas): no expone un directorio navegable.
-- * Devuelve el UUID de Supabase Auth, el nombre visible y el estado de la persona en la empresa.
-- * Garantiza que exista su perfil (`Usuario de Nexora` si nunca lo inició), porque
--   `POST /companies/{id}/invitations` invita por UUID y exige perfil. Escribir un correo no concede acceso:
--   solo cuenta una invitación aceptada por ese UUID (`accept_company_invitation`, V4).
-- * Cada consulta se audita (`account.candidate_lookup`) sin guardar el correo.

CREATE FUNCTION nexora.company_invitation_candidate(p_company uuid, p_email text)
RETURNS TABLE (
    user_id uuid,
    display_name text,
    confirmed boolean,
    membership_role text,
    membership_status text,
    pending_invitation_id uuid
)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    v_actor uuid := nexora.current_user_id();
    v_account record;
    v_found boolean := false;
BEGIN
    IF v_actor IS NULL OR p_email IS NULL OR NOT nexora.is_active_company_admin(p_company) THEN
        RETURN;
    END IF;

    SELECT a.id, a.confirmed INTO v_account
    FROM nexora.auth_account_directory a
    WHERE a.email = lower(btrim(p_email))
    LIMIT 1;
    v_found := FOUND;

    INSERT INTO nexora.audit_events (actor_user_id, company_id, action, target_type, target_id, outcome, correlation_id, metadata)
    VALUES (v_actor, p_company, 'account.candidate_lookup',
            CASE WHEN v_found THEN 'user' ELSE 'company' END,
            CASE WHEN v_found THEN v_account.id::text ELSE p_company::text END,
            'succeeded',
            NULLIF(btrim(left(btrim(coalesce(current_setting('app.correlation_id', true), '')), 64)), ''),
            jsonb_build_object('found', v_found));

    IF NOT v_found THEN
        RETURN;
    END IF;

    INSERT INTO nexora.profiles (id, display_name) VALUES (v_account.id, 'Usuario de Nexora') ON CONFLICT DO NOTHING;

    RETURN QUERY
    SELECT p.id, p.display_name, v_account.confirmed, m.role, m.status,
           (SELECT i.id FROM nexora.company_invitations i
             WHERE i.company_id = p_company AND i.invitee_user_id = p.id
               AND i.status = 'pending' AND i.expires_at > now()
             LIMIT 1)
    FROM nexora.profiles p
    LEFT JOIN nexora.company_memberships m ON m.company_id = p_company AND m.user_id = p.id
    WHERE p.id = v_account.id;
END;
$$;

REVOKE ALL ON FUNCTION nexora.company_invitation_candidate(uuid, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.company_invitation_candidate(uuid, text) TO app_runtime;
