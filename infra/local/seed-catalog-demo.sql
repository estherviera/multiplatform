-- Demo para PostgreSQL local de Nexora, después de las migraciones.
BEGIN;

DO $$
BEGIN
    IF current_user <> 'supabase_admin' OR inet_client_addr() IS NOT NULL THEN
        RAISE EXCEPTION 'Ejecuta esta semilla por socket dentro del contenedor PostgreSQL local';
    END IF;
END $$;

SELECT pg_advisory_xact_lock(hashtext('nexora-local-catalog-demo'));

INSERT INTO auth.users (id) VALUES
    ('f0000000-0000-4000-8000-000000000001'),
    ('f0000000-0000-4000-8000-000000000002')
ON CONFLICT (id) DO NOTHING;

INSERT INTO nexora.profiles (id, display_name) VALUES
    ('f0000000-0000-4000-8000-000000000001', 'Administrador de prueba'),
    ('f0000000-0000-4000-8000-000000000002', 'Formador de prueba')
ON CONFLICT (id) DO NOTHING;

INSERT INTO nexora.companies (id, slug, name)
VALUES ('f0000000-0000-4000-8000-000000000003', 'academia-demo-nexora', 'Academia de prueba')
ON CONFLICT (id) DO NOTHING;

INSERT INTO nexora.company_memberships (company_id, user_id, role, status) VALUES
    ('f0000000-0000-4000-8000-000000000003', 'f0000000-0000-4000-8000-000000000001', 'company_admin', 'active'),
    ('f0000000-0000-4000-8000-000000000003', 'f0000000-0000-4000-8000-000000000002', 'trainer', 'active')
ON CONFLICT (company_id, user_id) DO NOTHING;

INSERT INTO nexora.courses (id, company_id, created_by, title, category_id, price_minor)
VALUES ('f0000000-0000-4000-8000-000000000010', 'f0000000-0000-4000-8000-000000000003',
        'f0000000-0000-4000-8000-000000000002', 'Introducción a Nexora',
        '10000000-0000-4000-8000-000000000001', 1250)
ON CONFLICT (id) DO NOTHING;

INSERT INTO nexora.course_trainers (course_id, company_id, user_id)
VALUES ('f0000000-0000-4000-8000-000000000010', 'f0000000-0000-4000-8000-000000000003',
        'f0000000-0000-4000-8000-000000000002')
ON CONFLICT (course_id, user_id) DO NOTHING;

INSERT INTO nexora.course_topic_links (course_id, topic_id)
VALUES ('f0000000-0000-4000-8000-000000000010', '20000000-0000-4000-8000-000000000001')
ON CONFLICT (course_id, topic_id) DO NOTHING;

UPDATE nexora.courses
SET primary_trainer_id = created_by, status = 'published', visibility = 'public'
WHERE id = 'f0000000-0000-4000-8000-000000000010' AND status = 'draft';

INSERT INTO nexora.courses (id, company_id, created_by, title, category_id, price_minor)
VALUES ('f0000000-0000-4000-8000-000000000030', 'f0000000-0000-4000-8000-000000000003',
        'f0000000-0000-4000-8000-000000000002', 'Java desde cero',
        '10000000-0000-4000-8000-000000000001', 0)
ON CONFLICT (id) DO NOTHING;

INSERT INTO nexora.course_trainers (course_id, company_id, user_id)
VALUES ('f0000000-0000-4000-8000-000000000030', 'f0000000-0000-4000-8000-000000000003',
        'f0000000-0000-4000-8000-000000000002')
ON CONFLICT (course_id, user_id) DO NOTHING;

INSERT INTO nexora.course_topic_links (course_id, topic_id)
VALUES ('f0000000-0000-4000-8000-000000000030', '20000000-0000-4000-8000-000000000001')
ON CONFLICT (course_id, topic_id) DO NOTHING;

UPDATE nexora.courses
SET primary_trainer_id = created_by, status = 'published', visibility = 'public'
WHERE id = 'f0000000-0000-4000-8000-000000000030' AND status = 'draft';

COMMIT;
