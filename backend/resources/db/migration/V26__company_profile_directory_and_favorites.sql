-- Fase 1 (Android sobre Supabase) · ficha de empresa, directorio público y favoritos de curso.
-- Aditiva sobre V1–V25. Requiere que V25 y `infra/hosted/prepare-account-auth.sql` estén aplicados.
--
-- * `company_branding` gana `category` (texto plano) e `icon` (emoji corto, sin letras ni marcado).
--   La API valida además que el icono sea un emoji; la base de datos impone una cota defensiva.
-- * `public_company_directory`: empresas activas con al menos un curso público publicado (misma regla de
--   visibilidad que `public_company_branding`), con número de miembros activos y de cursos publicados.
-- * `course_favorites`: favoritos por usuario. Solo se marca un curso publicado de una empresa activa que sea
--   público o en el que la persona tenga una inscripción activa.

ALTER TABLE nexora.company_branding
    ADD COLUMN category text NULL,
    ADD COLUMN icon text NULL,
    ADD CONSTRAINT company_branding_category_valid CHECK (
        category IS NULL OR (
            category = btrim(category)
            AND char_length(category) BETWEEN 1 AND 60
            AND category !~ '[<>[:cntrl:]]'
        )
    ),
    ADD CONSTRAINT company_branding_icon_valid CHECK (
        icon IS NULL OR (
            char_length(icon) BETWEEN 1 AND 16
            AND icon !~ '[[:space:][:cntrl:]<>A-Za-z]'
        )
    );

GRANT INSERT (category, icon) ON TABLE nexora.company_branding TO app_runtime;
GRANT UPDATE (category, icon) ON TABLE nexora.company_branding TO app_runtime;

-- Proyecciones públicas retrocompatibles: las columnas nuevas van al final.
CREATE OR REPLACE VIEW nexora.public_course_catalog WITH (security_barrier = true) AS
SELECT c.id, c.company_id, company.name AS company_name, c.title, c.category_id,
       c.price_minor, c.currency,
       ARRAY(SELECT l.topic_id FROM nexora.course_topic_links l WHERE l.course_id = c.id ORDER BY l.topic_id) AS topic_ids,
       b.display_name AS branding_display_name, b.tagline AS branding_tagline,
       b.primary_color AS branding_primary_color, b.secondary_color AS branding_secondary_color,
       b.accent_color AS branding_accent_color, b.logo_path AS branding_logo_path,
       b.banner_path AS branding_banner_path, c.description,
       b.category AS branding_category, b.icon AS branding_icon
FROM nexora.courses c
JOIN nexora.companies company ON company.id = c.company_id
LEFT JOIN nexora.company_branding b ON b.company_id = company.id
WHERE c.status = 'published' AND c.visibility = 'public' AND company.status = 'active';

CREATE OR REPLACE VIEW nexora.public_company_branding WITH (security_barrier = true) AS
SELECT company.id AS company_id,
       company.name AS company_name,
       b.display_name,
       b.tagline,
       b.primary_color,
       b.secondary_color,
       b.accent_color,
       b.logo_path,
       b.banner_path,
       b.category,
       b.icon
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

CREATE VIEW nexora.public_company_directory WITH (security_barrier = true) AS
SELECT pb.company_id,
       pb.company_name,
       pb.display_name,
       pb.tagline,
       pb.primary_color,
       pb.secondary_color,
       pb.accent_color,
       pb.logo_path,
       pb.banner_path,
       pb.category,
       pb.icon,
       (SELECT count(*) FROM nexora.company_memberships m
         WHERE m.company_id = pb.company_id AND m.status = 'active')::integer AS active_member_count,
       (SELECT count(*) FROM nexora.courses c
         WHERE c.company_id = pb.company_id AND c.status = 'published' AND c.visibility = 'public')::integer
           AS published_course_count
FROM nexora.public_company_branding pb;

REVOKE ALL ON TABLE nexora.public_company_directory FROM PUBLIC;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON TABLE nexora.public_company_directory FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON TABLE nexora.public_company_directory FROM authenticated;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_platform') THEN
        REVOKE ALL ON TABLE nexora.public_company_directory FROM app_platform;
    END IF;
END;
$$;
GRANT SELECT ON TABLE nexora.public_company_directory TO app_runtime;

-- Favoritos de curso por persona.
CREATE TABLE nexora.course_favorites (
    user_id uuid NOT NULL DEFAULT nexora.current_user_id() REFERENCES nexora.profiles(id) ON DELETE RESTRICT,
    course_id uuid NOT NULL REFERENCES nexora.courses(id) ON DELETE RESTRICT,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT course_favorites_pkey PRIMARY KEY (user_id, course_id)
);

CREATE INDEX idx_course_favorites_user_created ON nexora.course_favorites (user_id, created_at DESC, course_id);

ALTER TABLE nexora.course_favorites ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE nexora.course_favorites FROM PUBLIC, app_runtime;
DO $$
BEGIN
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'anon') THEN
        REVOKE ALL ON TABLE nexora.course_favorites FROM anon;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'authenticated') THEN
        REVOKE ALL ON TABLE nexora.course_favorites FROM authenticated;
    END IF;
    IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'app_platform') THEN
        REVOKE ALL ON TABLE nexora.course_favorites FROM app_platform;
    END IF;
END;
$$;

-- Curso que la persona actual puede marcar: publicado, empresa activa y público o con inscripción activa propia.
CREATE FUNCTION nexora.can_favorite_course(p_course uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT nexora.current_user_id() IS NOT NULL AND EXISTS (
        SELECT 1
        FROM nexora.courses c
        JOIN nexora.companies co ON co.id = c.company_id AND co.status = 'active'
        WHERE c.id = p_course
          AND c.status = 'published'
          AND (c.visibility = 'public' OR EXISTS (
              SELECT 1 FROM nexora.enrollments e
              WHERE e.course_id = c.id AND e.user_id = nexora.current_user_id() AND e.status = 'active'
          ))
    );
$$;

-- Favoritos propios con los datos mínimos del curso. `available` indica si aún podría marcarse.
CREATE FUNCTION nexora.my_course_favorites(p_limit integer, p_offset integer)
RETURNS TABLE (course_id uuid, created_at timestamptz, company_id uuid, company_name text, title text, available boolean)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT f.course_id, f.created_at, c.company_id, co.name, c.title, nexora.can_favorite_course(f.course_id)
    FROM nexora.course_favorites f
    JOIN nexora.courses c ON c.id = f.course_id
    JOIN nexora.companies co ON co.id = c.company_id
    WHERE f.user_id = nexora.current_user_id()
    ORDER BY f.created_at DESC, f.course_id
    LIMIT least(greatest(p_limit, 1), 101) OFFSET greatest(p_offset, 0);
$$;

GRANT SELECT, DELETE ON TABLE nexora.course_favorites TO app_runtime;
GRANT INSERT (course_id) ON TABLE nexora.course_favorites TO app_runtime;

CREATE POLICY course_favorites_select_own ON nexora.course_favorites FOR SELECT TO app_runtime
    USING (user_id = nexora.current_user_id());
CREATE POLICY course_favorites_insert_own ON nexora.course_favorites FOR INSERT TO app_runtime
    WITH CHECK (user_id = nexora.current_user_id() AND nexora.can_favorite_course(course_id));
CREATE POLICY course_favorites_delete_own ON nexora.course_favorites FOR DELETE TO app_runtime
    USING (user_id = nexora.current_user_id());

REVOKE ALL ON FUNCTION nexora.can_favorite_course(uuid) FROM PUBLIC;
REVOKE ALL ON FUNCTION nexora.my_course_favorites(integer, integer) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.can_favorite_course(uuid) TO app_runtime;
GRANT EXECUTE ON FUNCTION nexora.my_course_favorites(integer, integer) TO app_runtime;
