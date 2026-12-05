-- Fase 8 · Incremento 8A: branding estructurado de empresa, RLS, auditoría infalsificable
-- y proyección pública segura en catálogo (sin HTML/CSS/JS arbitrario ni exposición de empresas suspendidas).
-- Aditiva sobre V1–V17.

CREATE TABLE nexora.company_branding (
    company_id uuid PRIMARY KEY REFERENCES nexora.companies(id) ON DELETE RESTRICT,
    display_name text NULL,
    tagline text NULL,
    primary_color text NULL,
    secondary_color text NULL,
    accent_color text NULL,
    logo_path text NULL,
    banner_path text NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT company_branding_display_name_valid CHECK (
        display_name IS NULL OR (
            display_name = btrim(display_name)
            AND char_length(display_name) BETWEEN 1 AND 120
            AND display_name !~ '[<>[:cntrl:]]'
        )
    ),
    CONSTRAINT company_branding_tagline_valid CHECK (
        tagline IS NULL OR (
            tagline = btrim(tagline)
            AND char_length(tagline) BETWEEN 1 AND 160
            AND tagline !~ '[<>[:cntrl:]]'
        )
    ),
    CONSTRAINT company_branding_primary_color_valid CHECK (
        primary_color IS NULL OR primary_color ~ '^#[0-9A-F]{6}$'
    ),
    CONSTRAINT company_branding_secondary_color_valid CHECK (
        secondary_color IS NULL OR secondary_color ~ '^#[0-9A-F]{6}$'
    ),
    CONSTRAINT company_branding_accent_color_valid CHECK (
        accent_color IS NULL OR accent_color ~ '^#[0-9A-F]{6}$'
    ),
    CONSTRAINT company_branding_logo_path_valid CHECK (
        logo_path IS NULL OR (
            char_length(logo_path) BETWEEN 1 AND 512
            AND logo_path ~ '^[A-Za-z0-9][A-Za-z0-9._/-]*$'
            AND position('..' in logo_path) = 0
        )
    ),
    CONSTRAINT company_branding_banner_path_valid CHECK (
        banner_path IS NULL OR (
            char_length(banner_path) BETWEEN 1 AND 512
            AND banner_path ~ '^[A-Za-z0-9][A-Za-z0-9._/-]*$'
            AND position('..' in banner_path) = 0
        )
    ),
    CONSTRAINT company_branding_updated_after_created CHECK (updated_at >= created_at)
);

ALTER TABLE nexora.company_branding ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON TABLE nexora.company_branding FROM PUBLIC, app_runtime;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON TABLE nexora.company_branding FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON TABLE nexora.company_branding FROM authenticated;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_platform') THEN
        REVOKE ALL ON TABLE nexora.company_branding FROM app_platform;
    END IF;
END;
$$;

GRANT SELECT ON TABLE nexora.company_branding TO app_runtime;
GRANT INSERT (
    company_id, display_name, tagline, primary_color, secondary_color, accent_color, logo_path, banner_path
) ON TABLE nexora.company_branding TO app_runtime;
GRANT UPDATE (
    display_name, tagline, primary_color, secondary_color, accent_color, logo_path, banner_path, updated_at
) ON TABLE nexora.company_branding TO app_runtime;

-- Lectura interna solo para miembros activos de una empresa activa; edición solo para company_admin activo.
CREATE POLICY company_branding_select_member
    ON nexora.company_branding
    FOR SELECT
    TO app_runtime
    USING (nexora.is_active_company_member(company_id));

CREATE POLICY company_branding_insert_admin
    ON nexora.company_branding
    FOR INSERT
    TO app_runtime
    WITH CHECK (nexora.is_active_company_admin(company_id));

CREATE POLICY company_branding_update_admin
    ON nexora.company_branding
    FOR UPDATE
    TO app_runtime
    USING (nexora.is_active_company_admin(company_id))
    WITH CHECK (nexora.is_active_company_admin(company_id));

-- Auditoría infalsificable del cambio de branding (SECURITY DEFINER propiedad de `app_migrator`,
-- `search_path = pg_catalog`, sin SQL dinámico).
CREATE OR REPLACE FUNCTION nexora.audit_company_branding_change()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = pg_catalog
AS $$
DECLARE
    v_actor uuid;
    v_corr text;
BEGIN
    v_actor := nexora.current_user_id();
    IF v_actor IS NULL THEN
        RETURN NULL;
    END IF;

    v_corr := NULLIF(btrim(left(btrim(current_setting('app.correlation_id', true)), 64)), '');

    INSERT INTO nexora.audit_events (
        actor_user_id, company_id, action, target_type, target_id, outcome, correlation_id, metadata
    )
    VALUES (
        v_actor,
        NEW.company_id,
        'company.branding_updated',
        'company_branding',
        NEW.company_id::text,
        'succeeded',
        v_corr,
        jsonb_build_object(
            'operation', TG_OP,
            'hasDisplayName', NEW.display_name IS NOT NULL,
            'hasLogo', NEW.logo_path IS NOT NULL,
            'hasBanner', NEW.banner_path IS NOT NULL,
            'primaryColor', NEW.primary_color
        )
    );

    RETURN NULL;
END;
$$;

REVOKE ALL ON FUNCTION nexora.audit_company_branding_change() FROM PUBLIC, app_runtime;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON FUNCTION nexora.audit_company_branding_change() FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON FUNCTION nexora.audit_company_branding_change() FROM authenticated;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_platform') THEN
        REVOKE ALL ON FUNCTION nexora.audit_company_branding_change() FROM app_platform;
    END IF;
END;
$$;

CREATE TRIGGER trg_company_branding_audit
    AFTER INSERT OR UPDATE ON nexora.company_branding
    FOR EACH ROW
    EXECUTE FUNCTION nexora.audit_company_branding_change();

-- Proyección pública retrocompatible del catálogo: añade los campos estructurados de branding al final.
CREATE OR REPLACE VIEW nexora.public_course_catalog WITH (security_barrier = true) AS
SELECT c.id,
       c.company_id,
       company.name AS company_name,
       c.title,
       c.category_id,
       c.price_minor,
       c.currency,
       ARRAY(SELECT l.topic_id FROM nexora.course_topic_links l WHERE l.course_id = c.id ORDER BY l.topic_id) AS topic_ids,
       b.display_name AS branding_display_name,
       b.tagline AS branding_tagline,
       b.primary_color AS branding_primary_color,
       b.secondary_color AS branding_secondary_color,
       b.accent_color AS branding_accent_color,
       b.logo_path AS branding_logo_path,
       b.banner_path AS branding_banner_path
FROM nexora.courses c
JOIN nexora.companies company ON company.id = c.company_id
LEFT JOIN nexora.company_branding b ON b.company_id = company.id
WHERE c.status = 'published'
  AND c.visibility = 'public'
  AND company.status = 'active';

-- Proyección pública directa por empresa: solo visible si la empresa está activa y tiene cursos públicos publicados.
CREATE VIEW nexora.public_company_branding WITH (security_barrier = true) AS
SELECT company.id AS company_id,
       company.name AS company_name,
       b.display_name,
       b.tagline,
       b.primary_color,
       b.secondary_color,
       b.accent_color,
       b.logo_path,
       b.banner_path
FROM nexora.companies company
LEFT JOIN nexora.company_branding b ON b.company_id = company.id
WHERE company.status = 'active'
  AND EXISTS (
      SELECT 1
      FROM nexora.courses c
      WHERE c.company_id = company.id
        AND c.status = 'published'
        AND c.visibility = 'public'
  );

REVOKE ALL ON TABLE nexora.public_course_catalog, nexora.public_company_branding FROM PUBLIC;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON TABLE nexora.public_course_catalog, nexora.public_company_branding FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON TABLE nexora.public_course_catalog, nexora.public_company_branding FROM authenticated;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_platform') THEN
        REVOKE ALL ON TABLE nexora.public_course_catalog, nexora.public_company_branding FROM app_platform;
    END IF;
END;
$$;
GRANT SELECT ON TABLE nexora.public_course_catalog, nexora.public_company_branding TO app_runtime;
