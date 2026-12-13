-- Descripción opcional del catálogo, compatible con cursos anteriores.
ALTER TABLE nexora.courses
    ADD COLUMN description text NOT NULL DEFAULT ''
    CHECK (char_length(description) <= 4000);

CREATE OR REPLACE VIEW nexora.public_course_catalog WITH (security_barrier = true) AS
SELECT c.id, c.company_id, company.name AS company_name, c.title, c.category_id,
       c.price_minor, c.currency,
       ARRAY(SELECT l.topic_id FROM nexora.course_topic_links l WHERE l.course_id = c.id ORDER BY l.topic_id) AS topic_ids,
       b.display_name AS branding_display_name, b.tagline AS branding_tagline,
       b.primary_color AS branding_primary_color, b.secondary_color AS branding_secondary_color,
       b.accent_color AS branding_accent_color, b.logo_path AS branding_logo_path,
       b.banner_path AS branding_banner_path, c.description
FROM nexora.courses c
JOIN nexora.companies company ON company.id = c.company_id
LEFT JOIN nexora.company_branding b ON b.company_id = company.id
WHERE c.status = 'published' AND c.visibility = 'public' AND company.status = 'active';
