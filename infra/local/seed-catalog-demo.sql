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

-- Publica el temario de Java en una sola operación si el curso aún no tiene revisiones.
WITH revision AS (
    INSERT INTO nexora.course_revisions (id, course_id, number, published_by)
    SELECT 'f0000000-0000-4000-8000-000000000031', course.id, 1, course.created_by
    FROM nexora.courses AS course
    WHERE course.id = 'f0000000-0000-4000-8000-000000000030' AND course.status = 'published'
      AND NOT EXISTS (SELECT 1 FROM nexora.course_revisions WHERE course_id = course.id)
    ON CONFLICT (course_id, number) DO NOTHING
    RETURNING id
), module AS (
    INSERT INTO nexora.revision_modules (id, revision_id, position, title)
    SELECT 'f0000000-0000-4000-8000-000000000032', id, 0, 'Primeros pasos con Java'
    FROM revision
    RETURNING id, revision_id
)
INSERT INTO nexora.revision_lessons
    (id, revision_id, module_id, activity_key, position, title, kind, body, prerequisite_key)
SELECT lesson.id::uuid, module.revision_id, module.id, lesson.activity_key, lesson.position,
       lesson.title, 'text', lesson.body, lesson.prerequisite_key
FROM module
CROSS JOIN (VALUES
    ('f0000000-0000-4000-8000-000000000033', 'hola-mundo', 0, 'Hola, mundo',
     'Crea la clase Main con un método main. Dentro, usa System.out.println("Hola, mundo"); para escribir el saludo en la consola.',
     NULL),
    ('f0000000-0000-4000-8000-000000000034', 'variables', 1, 'Variables en Java',
     'Declara una variable con String nombre = "Nexora"; y usa System.out.println(nombre); para mostrar su valor.',
     'hola-mundo')
) AS lesson(id, activity_key, position, title, body, prerequisite_key);

COMMIT;
