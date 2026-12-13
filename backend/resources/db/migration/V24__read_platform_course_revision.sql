CREATE FUNCTION nexora_platform.read_admin_course_revision(p_company uuid, p_course uuid, p_number integer)
RETURNS jsonb
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog
AS $$
    SELECT jsonb_build_object(
        'id', r.id, 'courseId', r.course_id, 'number', r.number,
        'publishedBy', r.published_by, 'publishedAt', r.published_at,
        'modules', (
            SELECT jsonb_agg(jsonb_build_object(
                'id', m.id, 'position', m.position, 'title', m.title,
                'lessons', (
                    SELECT jsonb_agg(jsonb_build_object(
                        'id', l.id, 'activityKey', l.activity_key, 'position', l.position,
                        'title', l.title, 'kind', upper(l.kind), 'body', l.body,
                        'resourceUrl', l.resource_url, 'prerequisiteKey', l.prerequisite_key,
                        'exercise', l.exercise
                    ) ORDER BY l.position)
                    FROM nexora.revision_lessons l
                    WHERE l.revision_id = r.id AND l.module_id = m.id
                )
            ) ORDER BY m.position)
            FROM nexora.revision_modules m
            WHERE m.revision_id = r.id
        )
    )
    FROM nexora.course_revisions r
    JOIN nexora.courses c ON c.id = r.course_id
    WHERE c.company_id = p_company AND c.id = p_course
      AND (p_number IS NULL OR r.number = p_number)
    ORDER BY r.number DESC LIMIT 1;
$$;

REVOKE ALL ON FUNCTION nexora_platform.read_admin_course_revision(uuid, uuid, integer)
    FROM PUBLIC, anon, authenticated, app_runtime;
GRANT EXECUTE ON FUNCTION nexora_platform.read_admin_course_revision(uuid, uuid, integer) TO app_platform;
