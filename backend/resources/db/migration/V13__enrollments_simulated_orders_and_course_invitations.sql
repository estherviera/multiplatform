-- Fase 4: inscripciones, compras simuladas e invitaciones a cursos.
--
-- Reglas que la base de datos garantiza aunque falle la aplicación:
-- * Una sola inscripción activa por curso y usuario.
-- * Una inscripción solo nace por una vía con prueba: curso público gratuito, orden completada del
--   propio comprador o canje registrado de una invitación gratuita (función grant_enrollment).
-- * Una orden se crea con el precio y la moneda vigentes del curso, solo pasa de pending a un estado
--   terminal y conserva su precio histórico. Una orden pendiente y una completada como máximo por
--   comprador y curso.
-- * El código de invitación nunca se guarda: solo su digest SHA-256. El cupo se consume con bloqueo
--   y con un canje único por usuario.

CREATE TABLE nexora.course_invitations (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    course_id uuid NOT NULL,
    company_id uuid NOT NULL,
    mode text NOT NULL,
    recipient_user_id uuid NULL REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    code_digest text NOT NULL,
    max_uses integer NOT NULL,
    uses integer NOT NULL DEFAULT 0,
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz NULL,
    created_by uuid NOT NULL DEFAULT nexora.current_user_id(),
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT course_invitations_course_fkey FOREIGN KEY (company_id, course_id)
        REFERENCES nexora.courses(company_id, id) ON DELETE RESTRICT,
    CONSTRAINT course_invitations_creator_fkey FOREIGN KEY (company_id, created_by)
        REFERENCES nexora.company_memberships(company_id, user_id) ON DELETE RESTRICT,
    CONSTRAINT course_invitations_id_course_unique UNIQUE (id, course_id),
    CONSTRAINT course_invitations_digest_unique UNIQUE (code_digest),
    CONSTRAINT course_invitations_mode_valid CHECK (mode IN ('complimentary', 'simulated_purchase')),
    CONSTRAINT course_invitations_digest_valid CHECK (code_digest ~ '^[0-9a-f]{64}$'),
    CONSTRAINT course_invitations_uses_valid CHECK (max_uses BETWEEN 1 AND 10000 AND uses BETWEEN 0 AND max_uses),
    CONSTRAINT course_invitations_recipient_single_use CHECK (recipient_user_id IS NULL OR max_uses = 1),
    CONSTRAINT course_invitations_expiry_valid CHECK (expires_at > created_at)
);

CREATE INDEX idx_course_invitations_course ON nexora.course_invitations (company_id, course_id);

CREATE TABLE nexora.course_invitation_redemptions (
    invitation_id uuid NOT NULL REFERENCES nexora.course_invitations(id) ON DELETE RESTRICT,
    user_id uuid NOT NULL REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    redeemed_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT course_invitation_redemptions_pkey PRIMARY KEY (invitation_id, user_id)
);

CREATE TABLE nexora.simulated_orders (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    buyer_id uuid NOT NULL DEFAULT nexora.current_user_id() REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    course_id uuid NOT NULL REFERENCES nexora.courses(id) ON DELETE RESTRICT,
    invitation_id uuid NULL,
    price_minor bigint NOT NULL,
    currency text NOT NULL,
    status text NOT NULL DEFAULT 'pending',
    failure_reason text NULL,
    idempotency_key text NULL,
    request_hash text NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    resolved_at timestamptz NULL,
    CONSTRAINT simulated_orders_invitation_fkey FOREIGN KEY (invitation_id, course_id)
        REFERENCES nexora.course_invitations(id, course_id) ON DELETE RESTRICT,
    CONSTRAINT simulated_orders_price_valid CHECK (price_minor > 0),
    CONSTRAINT simulated_orders_currency_valid CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT simulated_orders_status_valid CHECK (status IN ('pending', 'completed', 'failed', 'cancelled')),
    CONSTRAINT simulated_orders_resolution_valid CHECK ((status = 'pending') = (resolved_at IS NULL)),
    CONSTRAINT simulated_orders_failure_valid CHECK (
        (failure_reason IS NULL OR (status <> 'completed' AND failure_reason ~ '^[a-z_]{1,64}$'))
    ),
    CONSTRAINT simulated_orders_idempotency_valid CHECK (
        (idempotency_key IS NULL) = (request_hash IS NULL)
        AND (idempotency_key IS NULL OR idempotency_key ~ '^[A-Za-z0-9._:-]{1,128}$')
        AND (request_hash IS NULL OR request_hash ~ '^[0-9a-f]{64}$')
    ),
    CONSTRAINT simulated_orders_buyer_key_unique UNIQUE (buyer_id, idempotency_key)
);

CREATE UNIQUE INDEX simulated_orders_one_pending_per_buyer_course
    ON nexora.simulated_orders (buyer_id, course_id) WHERE status = 'pending';
CREATE UNIQUE INDEX simulated_orders_one_completed_per_buyer_course
    ON nexora.simulated_orders (buyer_id, course_id) WHERE status = 'completed';

CREATE TABLE nexora.enrollments (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    course_id uuid NOT NULL REFERENCES nexora.courses(id) ON DELETE RESTRICT,
    user_id uuid NOT NULL REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    source text NOT NULL,
    order_id uuid NULL REFERENCES nexora.simulated_orders(id) ON DELETE RESTRICT,
    invitation_id uuid NULL REFERENCES nexora.course_invitations(id) ON DELETE RESTRICT,
    status text NOT NULL DEFAULT 'active',
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT enrollments_order_unique UNIQUE (order_id),
    CONSTRAINT enrollments_source_valid CHECK (source IN ('free', 'purchase', 'invitation')),
    -- Solo 'active' por ahora. Bajas y reinscripciones se definirán en una fase posterior.
    CONSTRAINT enrollments_status_valid CHECK (status = 'active'),
    CONSTRAINT enrollments_proof_valid CHECK (
        (source = 'free' AND order_id IS NULL AND invitation_id IS NULL)
        OR (source = 'purchase' AND order_id IS NOT NULL)
        OR (source = 'invitation' AND order_id IS NULL AND invitation_id IS NOT NULL)
    )
);

CREATE UNIQUE INDEX enrollments_one_active_per_course_user
    ON nexora.enrollments (course_id, user_id) WHERE status = 'active';
CREATE INDEX idx_enrollments_user ON nexora.enrollments (user_id, created_at, id);

ALTER TABLE nexora.course_invitations ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.course_invitation_redemptions ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.simulated_orders ENABLE ROW LEVEL SECURITY;
ALTER TABLE nexora.enrollments ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON TABLE nexora.course_invitations, nexora.course_invitation_redemptions,
    nexora.simulated_orders, nexora.enrollments FROM PUBLIC, app_runtime;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON TABLE nexora.course_invitations, nexora.course_invitation_redemptions,
            nexora.simulated_orders, nexora.enrollments FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON TABLE nexora.course_invitations, nexora.course_invitation_redemptions,
            nexora.simulated_orders, nexora.enrollments FROM authenticated;
    END IF;
END;
$$;

-- Inscripciones: cada usuario lee las suyas. Se crean solo con grant_enrollment.
GRANT SELECT ON TABLE nexora.enrollments TO app_runtime;
CREATE POLICY enrollments_select_own ON nexora.enrollments
    FOR SELECT TO app_runtime
    USING (user_id = nexora.current_user_id());

-- Órdenes: el comprador lee, crea y resuelve las suyas. Los triggers validan precio y transiciones.
GRANT SELECT ON TABLE nexora.simulated_orders TO app_runtime;
GRANT INSERT (course_id, invitation_id, price_minor, currency, idempotency_key, request_hash)
    ON TABLE nexora.simulated_orders TO app_runtime;
GRANT UPDATE (status, failure_reason, resolved_at) ON TABLE nexora.simulated_orders TO app_runtime;
CREATE POLICY simulated_orders_select_own ON nexora.simulated_orders
    FOR SELECT TO app_runtime
    USING (buyer_id = nexora.current_user_id());
CREATE POLICY simulated_orders_insert_own ON nexora.simulated_orders
    FOR INSERT TO app_runtime
    WITH CHECK (buyer_id = nexora.current_user_id() AND status = 'pending');
CREATE POLICY simulated_orders_update_own ON nexora.simulated_orders
    FOR UPDATE TO app_runtime
    USING (buyer_id = nexora.current_user_id())
    WITH CHECK (buyer_id = nexora.current_user_id());

-- Invitaciones: la administración activa de la empresa las emite, consulta y revoca. El digest no se
-- puede leer con app_runtime; el canje usa funciones dedicadas.
GRANT SELECT (id, course_id, company_id, mode, recipient_user_id, max_uses, uses, expires_at,
    revoked_at, created_by, created_at) ON TABLE nexora.course_invitations TO app_runtime;
GRANT INSERT (course_id, company_id, mode, recipient_user_id, code_digest, max_uses, expires_at)
    ON TABLE nexora.course_invitations TO app_runtime;
GRANT UPDATE (revoked_at) ON TABLE nexora.course_invitations TO app_runtime;
CREATE POLICY course_invitations_select_admin ON nexora.course_invitations
    FOR SELECT TO app_runtime
    USING (nexora.is_active_company_admin(company_id));
CREATE POLICY course_invitations_insert_admin ON nexora.course_invitations
    FOR INSERT TO app_runtime
    WITH CHECK (created_by = nexora.current_user_id() AND uses = 0 AND revoked_at IS NULL
        AND nexora.is_active_company_admin(company_id));
CREATE POLICY course_invitations_update_admin ON nexora.course_invitations
    FOR UPDATE TO app_runtime
    USING (nexora.is_active_company_admin(company_id))
    WITH CHECK (nexora.is_active_company_admin(company_id));

-- Un curso que admite invitaciones: publicado, de empresa activa. Los de pago exigen precio.
CREATE FUNCTION nexora.guard_course_invitation()
RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NOT EXISTS (
            SELECT 1 FROM nexora.courses c JOIN nexora.companies co ON co.id = c.company_id
            WHERE c.id = NEW.course_id AND c.company_id = NEW.company_id
              AND c.status = 'published' AND co.status = 'active'
              AND (NEW.mode = 'complimentary' OR c.price_minor > 0)
        ) THEN
            RAISE EXCEPTION 'course does not accept this invitation' USING ERRCODE = '23514';
        END IF;
        RETURN NEW;
    END IF;

    IF NEW.id <> OLD.id OR NEW.course_id <> OLD.course_id OR NEW.company_id <> OLD.company_id
        OR NEW.mode <> OLD.mode OR NEW.recipient_user_id IS DISTINCT FROM OLD.recipient_user_id
        OR NEW.code_digest <> OLD.code_digest OR NEW.max_uses <> OLD.max_uses
        OR NEW.expires_at <> OLD.expires_at OR NEW.created_by <> OLD.created_by
        OR NEW.created_at <> OLD.created_at
        OR NEW.uses < OLD.uses
        OR (OLD.revoked_at IS NOT NULL AND NEW.revoked_at IS DISTINCT FROM OLD.revoked_at)
    THEN
        RAISE EXCEPTION 'invalid course invitation change' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER course_invitations_guard
    BEFORE INSERT OR UPDATE ON nexora.course_invitations
    FOR EACH ROW EXECUTE FUNCTION nexora.guard_course_invitation();

-- El precio de una orden es el del curso en el momento de crearla. Después solo cambia el estado,
-- una vez, desde pending.
CREATE FUNCTION nexora.guard_simulated_order()
RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    course_row nexora.courses%ROWTYPE;
    company_status text;
    invitation_row nexora.course_invitations%ROWTYPE;
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.status <> 'pending' OR NEW.resolved_at IS NOT NULL OR NEW.failure_reason IS NOT NULL THEN
            RAISE EXCEPTION 'orders start as pending' USING ERRCODE = '23514';
        END IF;
        SELECT c.* INTO course_row FROM nexora.courses c WHERE c.id = NEW.course_id;
        SELECT co.status INTO company_status FROM nexora.companies co WHERE co.id = course_row.company_id;
        IF NOT FOUND OR course_row.status <> 'published' OR company_status <> 'active'
            OR NEW.price_minor <> course_row.price_minor OR NEW.currency <> course_row.currency
        THEN
            RAISE EXCEPTION 'order does not match the published course offer' USING ERRCODE = '23514';
        END IF;
        IF NEW.invitation_id IS NULL THEN
            IF course_row.visibility <> 'public' THEN
                RAISE EXCEPTION 'non-public courses require an invitation' USING ERRCODE = '23514';
            END IF;
        ELSE
            SELECT i.* INTO invitation_row FROM nexora.course_invitations i WHERE i.id = NEW.invitation_id;
            IF NOT FOUND OR invitation_row.mode <> 'simulated_purchase' OR invitation_row.revoked_at IS NOT NULL
                OR invitation_row.expires_at <= now() OR invitation_row.uses >= invitation_row.max_uses
                OR (invitation_row.recipient_user_id IS NOT NULL AND invitation_row.recipient_user_id <> NEW.buyer_id)
            THEN
                RAISE EXCEPTION 'invitation does not allow this order' USING ERRCODE = '23514';
            END IF;
        END IF;
        RETURN NEW;
    END IF;

    IF OLD.status <> 'pending' OR NEW.status = 'pending'
        OR NEW.id <> OLD.id OR NEW.buyer_id <> OLD.buyer_id OR NEW.course_id <> OLD.course_id
        OR NEW.invitation_id IS DISTINCT FROM OLD.invitation_id OR NEW.price_minor <> OLD.price_minor
        OR NEW.currency <> OLD.currency OR NEW.idempotency_key IS DISTINCT FROM OLD.idempotency_key
        OR NEW.request_hash IS DISTINCT FROM OLD.request_hash OR NEW.created_at <> OLD.created_at
    THEN
        RAISE EXCEPTION 'invalid simulated order transition' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER simulated_orders_guard
    BEFORE INSERT OR UPDATE ON nexora.simulated_orders
    FOR EACH ROW EXECUTE FUNCTION nexora.guard_simulated_order();

-- Oferta de un curso, bloqueada en el mismo orden que lock_course_change (empresa y después curso).
-- Un curso no publicado solo es visible para miembros activos de su empresa.
CREATE FUNCTION nexora.lock_course_offer(p_course uuid)
RETURNS TABLE (
    course_id uuid, company_id uuid, course_status text, course_visibility text,
    price_minor bigint, currency text, company_active boolean
)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    v_company uuid;
BEGIN
    IF nexora.current_user_id() IS NULL THEN RETURN; END IF;
    SELECT c.company_id INTO v_company FROM nexora.courses c WHERE c.id = p_course;
    IF NOT FOUND THEN RETURN; END IF;
    PERFORM 1 FROM nexora.companies co WHERE co.id = v_company FOR SHARE;

    RETURN QUERY
    SELECT c.id, c.company_id, c.status, c.visibility, c.price_minor, c.currency, co.status = 'active'
    FROM nexora.courses c JOIN nexora.companies co ON co.id = c.company_id
    WHERE c.id = p_course
      AND (c.status = 'published' OR nexora.is_active_company_member(c.company_id))
    FOR SHARE OF c;
END;
$$;

-- Búsqueda de una invitación por digest para quien tiene el código.
CREATE FUNCTION nexora.find_course_invitation(p_digest text, p_lock boolean)
RETURNS TABLE (
    id uuid, course_id uuid, company_id uuid, mode text, recipient_user_id uuid, max_uses integer,
    uses integer, expires_at timestamptz, revoked_at timestamptz, created_by uuid, created_at timestamptz
)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    actor uuid := nexora.current_user_id();
BEGIN
    IF actor IS NULL OR p_digest IS NULL OR p_digest !~ '^[0-9a-f]{64}$' THEN RETURN; END IF;
    IF p_lock THEN
        RETURN QUERY SELECT i.id, i.course_id, i.company_id, i.mode, i.recipient_user_id, i.max_uses, i.uses,
            i.expires_at, i.revoked_at, i.created_by, i.created_at
        FROM nexora.course_invitations i
        WHERE i.code_digest = p_digest AND (i.recipient_user_id IS NULL OR i.recipient_user_id = actor)
        FOR UPDATE;
    ELSE
        RETURN QUERY SELECT i.id, i.course_id, i.company_id, i.mode, i.recipient_user_id, i.max_uses, i.uses,
            i.expires_at, i.revoked_at, i.created_by, i.created_at
        FROM nexora.course_invitations i
        WHERE i.code_digest = p_digest AND (i.recipient_user_id IS NULL OR i.recipient_user_id = actor);
    END IF;
END;
$$;

-- Bloqueo por identificador para la administración de la empresa o el comprador de una orden que la usa.
CREATE FUNCTION nexora.lock_course_invitation(p_invitation uuid)
RETURNS TABLE (
    id uuid, course_id uuid, company_id uuid, mode text, recipient_user_id uuid, max_uses integer,
    uses integer, expires_at timestamptz, revoked_at timestamptz, created_by uuid, created_at timestamptz
)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    actor uuid := nexora.current_user_id();
BEGIN
    IF actor IS NULL THEN RETURN; END IF;
    RETURN QUERY SELECT i.id, i.course_id, i.company_id, i.mode, i.recipient_user_id, i.max_uses, i.uses,
        i.expires_at, i.revoked_at, i.created_by, i.created_at
    FROM nexora.course_invitations i
    WHERE i.id = p_invitation
      AND (nexora.is_active_company_admin(i.company_id)
           OR EXISTS (SELECT 1 FROM nexora.simulated_orders o WHERE o.invitation_id = i.id AND o.buyer_id = actor))
    FOR UPDATE OF i;
END;
$$;

-- Consume una plaza para el usuario actual. Prueba de derecho: el digest del código (canje gratuito) o
-- una orden pendiente propia que usa la invitación (confirmación de pago).
CREATE FUNCTION nexora.consume_course_invitation(p_invitation uuid, p_digest text)
RETURNS TABLE (
    id uuid, course_id uuid, company_id uuid, mode text, recipient_user_id uuid, max_uses integer,
    uses integer, expires_at timestamptz, revoked_at timestamptz, created_by uuid, created_at timestamptz
)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    actor uuid := nexora.current_user_id();
    invitation_row nexora.course_invitations%ROWTYPE;
BEGIN
    IF actor IS NULL THEN
        RAISE EXCEPTION 'authenticated identity required' USING ERRCODE = '42501';
    END IF;
    SELECT i.* INTO invitation_row FROM nexora.course_invitations i WHERE i.id = p_invitation FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'invitation not available' USING ERRCODE = '42501';
    END IF;
    IF NOT ((p_digest IS NOT NULL AND invitation_row.code_digest = p_digest AND invitation_row.mode = 'complimentary')
            OR (p_digest IS NULL AND invitation_row.mode = 'simulated_purchase' AND EXISTS (
                SELECT 1 FROM nexora.simulated_orders o
                WHERE o.invitation_id = invitation_row.id AND o.buyer_id = actor AND o.status = 'pending')))
    THEN
        RAISE EXCEPTION 'no right to consume this invitation' USING ERRCODE = '42501';
    END IF;
    IF invitation_row.revoked_at IS NOT NULL OR invitation_row.expires_at <= now()
        OR invitation_row.uses >= invitation_row.max_uses
        OR (invitation_row.recipient_user_id IS NOT NULL AND invitation_row.recipient_user_id <> actor)
    THEN
        RAISE EXCEPTION 'invitation can no longer be used' USING ERRCODE = '23514';
    END IF;

    INSERT INTO nexora.course_invitation_redemptions (invitation_id, user_id) VALUES (invitation_row.id, actor);
    RETURN QUERY UPDATE nexora.course_invitations i SET uses = i.uses + 1 WHERE i.id = invitation_row.id
        RETURNING i.id, i.course_id, i.company_id, i.mode, i.recipient_user_id, i.max_uses, i.uses,
            i.expires_at, i.revoked_at, i.created_by, i.created_at;
END;
$$;

-- Única vía de alta de una inscripción. Cada origen exige su prueba para el usuario actual.
CREATE FUNCTION nexora.grant_enrollment(p_course uuid, p_source text, p_order uuid, p_invitation uuid)
RETURNS TABLE (
    id uuid, course_id uuid, user_id uuid, source text, order_id uuid, invitation_id uuid, created_at timestamptz
)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    actor uuid := nexora.current_user_id();
    allowed boolean := false;
BEGIN
    IF actor IS NULL THEN
        RAISE EXCEPTION 'authenticated identity required' USING ERRCODE = '42501';
    END IF;

    IF p_source = 'free' THEN
        allowed := p_order IS NULL AND p_invitation IS NULL AND EXISTS (
            SELECT 1 FROM nexora.courses c JOIN nexora.companies co ON co.id = c.company_id
            WHERE c.id = p_course AND c.status = 'published' AND c.visibility = 'public'
              AND c.price_minor = 0 AND co.status = 'active');
    ELSIF p_source = 'purchase' THEN
        allowed := EXISTS (
            SELECT 1 FROM nexora.simulated_orders o
            WHERE o.id = p_order AND o.buyer_id = actor AND o.course_id = p_course AND o.status = 'completed'
              AND o.invitation_id IS NOT DISTINCT FROM p_invitation);
    ELSIF p_source = 'invitation' THEN
        allowed := p_order IS NULL AND EXISTS (
            SELECT 1 FROM nexora.course_invitation_redemptions r
            JOIN nexora.course_invitations i ON i.id = r.invitation_id
            WHERE r.invitation_id = p_invitation AND r.user_id = actor
              AND i.course_id = p_course AND i.mode = 'complimentary');
    END IF;

    IF NOT allowed THEN
        RAISE EXCEPTION 'enrollment is not backed by a valid grant' USING ERRCODE = '42501';
    END IF;

    RETURN QUERY INSERT INTO nexora.enrollments AS e (course_id, user_id, source, order_id, invitation_id)
        VALUES (p_course, actor, p_source, p_order, p_invitation)
        RETURNING e.id, e.course_id, e.user_id, e.source, e.order_id, e.invitation_id, e.created_at;
END;
$$;

REVOKE ALL ON FUNCTION nexora.guard_course_invitation() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.guard_simulated_order() FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.lock_course_offer(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.find_course_invitation(text, boolean) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.lock_course_invitation(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.consume_course_invitation(uuid, text) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.grant_enrollment(uuid, text, uuid, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.lock_course_offer(uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.find_course_invitation(text, boolean) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.lock_course_invitation(uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.consume_course_invitation(uuid, text) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.grant_enrollment(uuid, text, uuid, uuid) TO app_runtime;
