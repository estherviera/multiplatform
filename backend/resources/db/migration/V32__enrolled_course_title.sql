-- Título de los cursos privados y no listados para quien ya está matriculado.
-- GET /me/enrollments solo obtenía el título del catálogo público, y RLS impide al alumno leer
-- nexora.courses. Esta función devuelve el título únicamente si la identidad actual tiene una
-- matrícula activa en ese curso; para cualquier otra cuenta devuelve NULL. No expone nada más.

CREATE FUNCTION nexora.enrolled_course_title(p_course uuid)
RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT c.title
    FROM nexora.courses c
    WHERE c.id = p_course
      AND nexora.current_user_id() IS NOT NULL
      AND EXISTS (
          SELECT 1 FROM nexora.enrollments e
          WHERE e.course_id = c.id AND e.user_id = nexora.current_user_id() AND e.status = 'active'
      );
$$;

REVOKE ALL ON FUNCTION nexora.enrolled_course_title(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION nexora.enrolled_course_title(uuid) TO app_runtime;
