-- Corrige la visibilidad de Fundamentos de UX/UI (Pixel Academy) si se publicó como privado o no listado.
-- Ejecutar en el SQL Editor de Supabase. Solo cambia la visibilidad de ese curso, y solo si está publicado.
-- La API no permite cambiar la visibilidad tras publicar; esto es una corrección puntual de la demo.
DO $$
DECLARE
    curso_id constant uuid := '7b920f2c-26bc-3e94-88d2-e8541fff0cda';
    fila record;
BEGIN
    SELECT c.status, c.visibility, c.title, co.name AS empresa INTO fila
    FROM nexora.courses c JOIN nexora.companies co ON co.id = c.company_id
    WHERE c.id = curso_id FOR UPDATE OF c;
    IF NOT FOUND THEN RAISE EXCEPTION 'No existe el curso %.', curso_id; END IF;
    IF fila.empresa <> 'Pixel Academy' OR fila.title NOT ILIKE '%UX/UI%' THEN
        RAISE EXCEPTION 'El curso % es "%" de %, no Fundamentos de UX/UI de Pixel Academy.', curso_id, fila.title, fila.empresa;
    END IF;
    IF fila.status <> 'published' THEN RAISE EXCEPTION 'El curso está en estado %, no publicado.', fila.status; END IF;
    IF fila.visibility = 'public' THEN
        RAISE NOTICE 'El curso ya es público; no se cambia nada.';
        RETURN;
    END IF;
    UPDATE nexora.courses SET visibility = 'public' WHERE id = curso_id;
    RAISE NOTICE 'Visibilidad cambiada de % a public.', fila.visibility;
END $$;

-- Verificación: debe devolver published | public.
SELECT status, visibility, price_minor, currency
FROM nexora.courses WHERE id = '7b920f2c-26bc-3e94-88d2-e8541fff0cda';
