-- Prepara el flujo de prueba de «Fundamentos de UX/UI» en Pixel Academy con las cuentas existentes.
-- Ejecútalo en Supabase → SQL Editor como administrador del proyecto (rol postgres).
--
-- Qué hace (solo lo imprescindible, en una transacción):
--   * Comprueba el curso por su ID exacto, que es de Pixel Academy, que no está archivado y que su
--     revisión vigente tiene lecciones.
--   * Comprueba las dos cuentas y sus perfiles de Nexora.
--   * Si falta, crea la membresía activa de la organizadora (company_admin) y del cliente (member).
-- Qué NO hace: no crea ni modifica revisiones, no publica el curso, no matricula, no toca contraseñas.
-- Aborta sin cambiar nada si encuentra una membresía suspendida, invitada o con otro rol, o si el
-- cliente ya está matriculado (en ese caso usa otra cuenta de cliente de prueba para repetir el flujo).
--
-- Paso 1 (solo lectura): obtén el ID exacto del curso y comprueba que es el que esperas.
--   SELECT c.id, c.title, c.status, co.name AS empresa, co.slug,
--          (SELECT max(r.number) FROM nexora.course_revisions r WHERE r.course_id = c.id) AS revision_vigente
--   FROM nexora.courses c JOIN nexora.companies co ON co.id = c.company_id
--   WHERE co.name = 'Pixel Academy' AND c.title ILIKE '%UX/UI%';
--
-- Paso 2: pega el ID en curso_id, revisa los correos y ejecuta todo el bloque.

DO $$
DECLARE
    curso_id      constant uuid := '00000000-0000-0000-0000-000000000000';  -- ← ID exacto del paso 1
    empresa_nombre constant text := 'Pixel Academy';
    correo_organizadora constant text := 'organizadora@nexora.test';
    correo_cliente      constant text := 'cliente@nexora.test';

    curso       nexora.courses%ROWTYPE;
    empresa     nexora.companies%ROWTYPE;
    organizadora uuid;
    cliente      uuid;
    actual      record;
BEGIN
    IF curso_id = '00000000-0000-0000-0000-000000000000' THEN
        RAISE EXCEPTION 'Rellena curso_id con el ID exacto del curso (paso 1).';
    END IF;

    -- Curso y empresa, bloqueados en el mismo orden que Ktor (empresa → curso).
    SELECT co.* INTO empresa FROM nexora.companies co
    JOIN nexora.courses c ON c.company_id = co.id WHERE c.id = curso_id FOR UPDATE OF co;
    IF NOT FOUND THEN RAISE EXCEPTION 'No existe ningún curso con ID %.', curso_id; END IF;
    SELECT * INTO curso FROM nexora.courses WHERE id = curso_id FOR UPDATE;
    IF empresa.name <> empresa_nombre THEN
        RAISE EXCEPTION 'El curso % pertenece a «%», no a «%».', curso_id, empresa.name, empresa_nombre;
    END IF;
    IF empresa.status <> 'active' THEN
        RAISE EXCEPTION 'La empresa «%» está %, debe estar activa.', empresa.name, empresa.status;
    END IF;
    IF curso.status = 'archived' THEN
        RAISE EXCEPTION 'El curso «%» está archivado.', curso.title;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM nexora.course_revisions r WHERE r.course_id = curso_id) THEN
        RAISE EXCEPTION 'El curso «%» no tiene ninguna revisión del temario.', curso.title;
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM nexora.revision_lessons l
        WHERE l.revision_id = (SELECT r.id FROM nexora.course_revisions r WHERE r.course_id = curso_id ORDER BY r.number DESC LIMIT 1)
    ) THEN
        RAISE EXCEPTION 'La revisión vigente de «%» no tiene lecciones: no se podría publicar ni matricular.', curso.title;
    END IF;

    -- Cuentas y perfiles.
    SELECT u.id INTO organizadora FROM auth.users u WHERE lower(u.email) = lower(correo_organizadora);
    IF organizadora IS NULL THEN RAISE EXCEPTION 'No existe la cuenta %.', correo_organizadora; END IF;
    SELECT u.id INTO cliente FROM auth.users u WHERE lower(u.email) = lower(correo_cliente);
    IF cliente IS NULL THEN RAISE EXCEPTION 'No existe la cuenta %.', correo_cliente; END IF;
    IF NOT EXISTS (SELECT 1 FROM nexora.profiles WHERE id = organizadora) THEN
        RAISE EXCEPTION 'La cuenta % no tiene perfil de Nexora: inicia sesión una vez en la app.', correo_organizadora;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM nexora.profiles WHERE id = cliente) THEN
        RAISE EXCEPTION 'La cuenta % no tiene perfil de Nexora: inicia sesión una vez en la app.', correo_cliente;
    END IF;

    -- El cliente no debe estar matriculado: el flujo prueba la matrícula desde la app.
    IF EXISTS (SELECT 1 FROM nexora.enrollments e WHERE e.course_id = curso_id AND e.user_id = cliente) THEN
        RAISE EXCEPTION '% ya está matriculado en «%». Usa otra cuenta de cliente de prueba para repetir el flujo.',
            correo_cliente, curso.title;
    END IF;

    -- Membresía de la organizadora: activa como company_admin, o se crea.
    SELECT m.role, m.status INTO actual FROM nexora.company_memberships m
    WHERE m.company_id = empresa.id AND m.user_id = organizadora FOR UPDATE;
    IF FOUND AND (actual.role <> 'company_admin' OR actual.status <> 'active') THEN
        RAISE EXCEPTION '% ya tiene en «%» el rol % con estado %. Revísalo en la app antes de continuar.',
            correo_organizadora, empresa.name, actual.role, actual.status;
    ELSIF NOT FOUND THEN
        INSERT INTO nexora.company_memberships (company_id, user_id, role, status)
        VALUES (empresa.id, organizadora, 'company_admin', 'active');
        RAISE NOTICE 'Creada la membresía de % como organizadora.', correo_organizadora;
    END IF;

    -- Membresía del cliente: activa como member, o se crea.
    SELECT m.role, m.status INTO actual FROM nexora.company_memberships m
    WHERE m.company_id = empresa.id AND m.user_id = cliente FOR UPDATE;
    IF FOUND AND (actual.role <> 'member' OR actual.status <> 'active') THEN
        RAISE EXCEPTION '% ya tiene en «%» el rol % con estado %. Revísalo en la app antes de continuar.',
            correo_cliente, empresa.name, actual.role, actual.status;
    ELSIF NOT FOUND THEN
        INSERT INTO nexora.company_memberships (company_id, user_id, role, status)
        VALUES (empresa.id, cliente, 'member', 'active');
        RAISE NOTICE 'Creada la membresía de % como cliente.', correo_cliente;
    END IF;
END;
$$;

-- Verificación (solo lectura). Sustituye el ID por el mismo del bloque anterior.
-- SELECT c.title, c.status, c.visibility, c.price_minor,
--        (SELECT max(r.number) FROM nexora.course_revisions r WHERE r.course_id = c.id) AS revision_vigente,
--        (SELECT string_agg(u.email || ' → ' || m.role || '/' || m.status, ', ')
--           FROM nexora.company_memberships m JOIN auth.users u ON u.id = m.user_id
--          WHERE m.company_id = c.company_id
--            AND lower(u.email) IN ('organizadora@nexora.test', 'cliente@nexora.test')) AS membresias
-- FROM nexora.courses c WHERE c.id = '00000000-0000-0000-0000-000000000000';
