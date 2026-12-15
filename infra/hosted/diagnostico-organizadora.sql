-- Diagnóstico de SOLO LECTURA para el flujo Fundamentos de UX/UI (SQL Editor de Supabase).
-- No modifica datos. Ejecuta cada consulta por separado y revisa el resultado.

-- 1. Migraciones aplicadas: deben aparecer 30 y 31 con success = true.
SELECT version, description, success, installed_on
FROM nexora.flyway_schema_history ORDER BY installed_rank DESC LIMIT 5;

-- 2. Membresías de la organizadora y del cliente en todas las empresas.
SELECT u.email, co.name AS empresa, co.status AS estado_empresa, m.role, m.status
FROM nexora.company_memberships m
JOIN auth.users u ON u.id = m.user_id
JOIN nexora.companies co ON co.id = m.company_id
WHERE lower(u.email) IN ('organizadora@nexora.test', 'cliente@nexora.test')
ORDER BY u.email, co.name;

-- 3. Cursos que la organizadora ve en Gestión de cursos y por qué (misma regla que el servidor).
SELECT co.name AS empresa, c.title, c.status, m.role AS motivo,
       (SELECT max(r.number) FROM nexora.course_revisions r WHERE r.course_id = c.id) AS revision_vigente
FROM nexora.courses c
JOIN nexora.companies co ON co.id = c.company_id AND co.status = 'active'
JOIN nexora.company_memberships m ON m.company_id = c.company_id AND m.status = 'active'
JOIN auth.users u ON u.id = m.user_id AND lower(u.email) = 'organizadora@nexora.test'
WHERE m.role = 'company_admin'
   OR (m.role = 'trainer' AND EXISTS (
        SELECT 1 FROM nexora.course_trainers t WHERE t.course_id = c.id AND t.user_id = m.user_id))
ORDER BY co.name, c.title;

-- 4. Matrículas de ambas cuentas.
SELECT u.email, c.title, e.status, e.created_at
FROM nexora.enrollments e
JOIN auth.users u ON u.id = e.user_id
JOIN nexora.courses c ON c.id = e.course_id
WHERE lower(u.email) IN ('organizadora@nexora.test', 'cliente@nexora.test')
ORDER BY u.email, c.title;
