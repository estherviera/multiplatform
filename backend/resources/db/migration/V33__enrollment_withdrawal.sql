-- Baja voluntaria de una matrícula y nueva matrícula posterior.
-- * Una matrícula pasa de 'active' a 'withdrawn' (con withdrawn_at) y no se borra: el progreso,
--   los intentos y los certificados ya emitidos siguen ligados a ella como historial.
-- * Todas las comprobaciones de acceso existentes exigen status = 'active', así que la baja retira
--   el acceso al temario, la comunidad y el tutor. El índice único solo cubre matrículas activas,
--   por lo que la cuenta puede volver a matricularse y empieza con progreso nuevo.
-- * Las matrículas pagadas (source = 'purchase') no admiten baja: el pedido completado es único por
--   curso y volver a comprar no está definido.
-- * Volver a canjear el mismo código tras una baja consume otro uso del código.

ALTER TABLE nexora.enrollments DROP CONSTRAINT enrollments_status_valid;
ALTER TABLE nexora.enrollments ADD COLUMN withdrawn_at timestamptz NULL;
ALTER TABLE nexora.enrollments ADD CONSTRAINT enrollments_status_valid CHECK (
    (status = 'active' AND withdrawn_at IS NULL) OR (status = 'withdrawn' AND withdrawn_at IS NOT NULL)
);

-- Única vía de baja: la propia cuenta sobre su matrícula activa en el curso.
CREATE FUNCTION nexora.withdraw_enrollment(p_course uuid)
RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
DECLARE
    actor uuid := nexora.current_user_id();
    target nexora.enrollments%ROWTYPE;
BEGIN
    IF actor IS NULL THEN
        RAISE EXCEPTION 'authenticated identity required' USING ERRCODE = '42501';
    END IF;
    SELECT e.* INTO target FROM nexora.enrollments e
    WHERE e.course_id = p_course AND e.user_id = actor AND e.status = 'active'
    FOR UPDATE;
    IF NOT FOUND THEN
        RETURN NULL;
    END IF;
    IF target.source = 'purchase' THEN
        RAISE EXCEPTION 'paid enrollments cannot be withdrawn' USING ERRCODE = '23514';
    END IF;
    UPDATE nexora.enrollments e SET status = 'withdrawn', withdrawn_at = now() WHERE e.id = target.id;
    RETURN target.id;
END;
$$;

-- Igual que V13, salvo que un segundo canje de la misma cuenta (tras una baja) renueva la fecha
-- en lugar de fallar por la clave primaria. Sigue contando un uso y respetando todos los límites.
CREATE OR REPLACE FUNCTION nexora.consume_course_invitation(p_invitation uuid, p_digest text)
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

    INSERT INTO nexora.course_invitation_redemptions AS r (invitation_id, user_id) VALUES (invitation_row.id, actor)
        ON CONFLICT (invitation_id, user_id) DO UPDATE SET redeemed_at = now();
    RETURN QUERY UPDATE nexora.course_invitations i SET uses = i.uses + 1 WHERE i.id = invitation_row.id
        RETURNING i.id, i.course_id, i.company_id, i.mode, i.recipient_user_id, i.max_uses, i.uses,
            i.expires_at, i.revoked_at, i.created_by, i.created_at;
END;
$$;

REVOKE ALL ON FUNCTION nexora.withdraw_enrollment(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.withdraw_enrollment(uuid) TO app_runtime;
