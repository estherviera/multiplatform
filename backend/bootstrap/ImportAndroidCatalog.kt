package com.nexora.backend.bootstrap

import com.example.nexora.data.CursoFundamentosUxUi
import com.example.nexora.data.modulosUxUi
import com.example.nexora.data.preguntasUxUi
import com.example.nexora.data.unidadesUxUi
import com.nexora.backend.adapter.persistence.postgres.FlywayConfig
import com.nexora.backend.adapter.persistence.postgres.FlywayMigrator
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import java.nio.file.Path
import java.sql.Connection
import java.util.UUID

private data class Target(val companyId: UUID, val adminId: UUID, val trainerId: UUID)
private data class Mapping(val projectRef: String?, val companies: Map<String, Target>)
private data class SourceCourse(
    val key: String,
    val company: String,
    val title: String,
    val description: String,
    val modules: List<SourceModule>,
)
private data class SourceModule(val title: String, val lessons: List<SourceLesson>)
private data class SourceLesson(
    val key: String,
    val title: String,
    val body: String = "",
    val url: String? = null,
    val previous: String? = null,
    val exercise: String? = null,
)

private val json = jacksonObjectMapper()

fun main(args: Array<String>) {
    require(args.size == 2 && args[0] in setOf("preview", "apply")) {
        "Usage: importAndroidCatalog --args='preview|apply path/to/mapping.json'"
    }
    val apply = args[0] == "apply"
    val config = FlywayConfig.fromEnv()
    val mapping = json.readValue<Mapping>(Path.of(args[1]).toFile())
    require(config.schema == "nexora" && config.username.substringBefore('.') == "app_migrator")
    require(if (config.hosted) {
        mapping.projectRef?.matches(Regex("[a-z0-9]{20}")) == true &&
            config.username == "app_migrator.${mapping.projectRef}"
    } else mapping.projectRef == null) { "Mapping and Flyway must target the same project" }
    val catalog = sourceCatalog()
    require(mapping.companies.keys == catalog.map { it.company }.toSet()) { "Map pixel, code and growth" }
    require(mapping.companies.values.map { it.companyId }.toSet().size == mapping.companies.size) {
        "Each legacy company requires its own target company"
    }
    val migrator = FlywayMigrator(config)
    check(migrator.validate().validationSuccessful) { "Flyway validation failed" }
    migrator.dataSource().connection.use { database ->
        database.isReadOnly = !apply
        database.transactionIsolation = Connection.TRANSACTION_SERIALIZABLE
        database.autoCommit = false
        try {
            val report = loadCatalog(database, catalog, mapping, apply)
            database.commit()
            report.forEach(::println)
        } catch (failure: Exception) {
            database.rollback()
            throw failure
        }
    }
}

private fun loadCatalog(
    db: Connection, catalog: List<SourceCourse>, mapping: Mapping, apply: Boolean,
): List<String> {
    check(FlywayMigrator.hasAuthProfileLink(db)) { "A validated profiles(id) link to auth.users(id) is required" }
    check(db.exists("""
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'nexora' AND table_name = 'courses' AND column_name = 'description'
          AND to_regclass('nexora.enrollments') IS NOT NULL
          AND to_regclass('nexora.course_admin_inventory') IS NOT NULL
    """)) { "Apply the current schema before importing" }
    if (apply) db.exists("SELECT pg_advisory_xact_lock(hashtext('nexora-android-catalog-v1'))")
    mapping.companies.forEach { (key, target) ->
        check(db.exists("""
            SELECT 1 FROM nexora.companies company
            JOIN nexora.company_memberships admin ON admin.company_id = company.id
            JOIN nexora.company_memberships trainer ON trainer.company_id = company.id
            WHERE company.id = ? AND company.status = 'active'
              AND admin.user_id = ? AND admin.role = 'company_admin' AND admin.status = 'active'
              AND trainer.user_id = ? AND trainer.role = 'trainer' AND trainer.status = 'active'
        """, target.companyId, target.adminId, target.trainerId)) { "Invalid active company or memberships for $key" }
    }
    val plans = catalog.map { course ->
        val target = mapping.companies.getValue(course.company)
        val id = stableId(course.key)
        val assigned = db.exists("SELECT 1 FROM nexora.courses WHERE id = ?", id)
        check(!assigned || db.exists("SELECT 1 FROM nexora.courses WHERE id = ? AND company_id = ?", id, target.companyId)) {
            "Stable ID is assigned to another company for ${course.key}"
        }
        check(assigned || !db.exists("""
            SELECT 1 FROM nexora.courses WHERE company_id = ? AND lower(title) = lower(?)
        """, target.companyId, course.title)) { "A course with the same title already exists for ${course.key}" }
        course to assigned
    }
    return plans.map { (course, assigned) ->
        if (apply && !assigned) db.insertDraft(course, mapping.companies.getValue(course.company))
        val action = when {
            assigned -> "exists"
            apply -> "created"
            else -> "would create"
        }
        "$action: ${course.key} (${course.modules.size} modules, ${course.modules.sumOf { it.lessons.size }} activities in source)"
    }
}

private fun Connection.insertDraft(course: SourceCourse, target: Target) {
    val id = stableId(course.key)
    execute(
        "INSERT INTO nexora.courses (id, company_id, created_by, title, description) VALUES (?, ?, ?, ?, ?)",
        id, target.companyId, target.trainerId, course.title, course.description,
    )
    execute(
        "INSERT INTO nexora.course_trainers (course_id, company_id, user_id) VALUES (?, ?, ?)",
        id, target.companyId, target.trainerId,
    )
    val revision = stableId("${course.key}/revision/1")
    execute(
        "INSERT INTO nexora.course_revisions (id, course_id, number, published_by) VALUES (?, ?, 1, ?)",
        revision, id, target.trainerId,
    )
    var position = 0
    course.modules.forEachIndexed { index, module ->
        val moduleId = stableId("${course.key}/module/${index + 1}")
        execute(
            "INSERT INTO nexora.revision_modules (id, revision_id, position, title) VALUES (?, ?, ?, ?)",
            moduleId, revision, index, module.title,
        )
        module.lessons.forEach { lesson ->
            execute("""
                INSERT INTO nexora.revision_lessons
                    (id, revision_id, module_id, activity_key, position, title, kind, body, resource_url, prerequisite_key, exercise)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
            """, stableId("${course.key}/activity/${lesson.key}"), revision, moduleId, lesson.key,
                position++, lesson.title, if (lesson.exercise == null) "text" else "exercise",
                lesson.body, lesson.url, lesson.previous, lesson.exercise)
        }
    }
}

private fun stableId(key: String) = UUID.nameUUIDFromBytes("nexora/android-catalog/v1/$key".toByteArray(Charsets.UTF_8))

private fun Connection.exists(sql: String, vararg args: Any?): Boolean =
    prepareStatement(sql).use { statement ->
        args.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
        statement.executeQuery().use { it.next() }
    }

private fun Connection.execute(sql: String, vararg args: Any?) {
    prepareStatement(sql).use { statement ->
        args.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
        check(statement.executeUpdate() == 1)
    }
}

private fun sourceCatalog() = listOf(
    uxCourse(),
    outline("diseno-visual", "pixel", "Diseño visual para marcas", "Colores, tipografía y lenguaje visual.",
        "Principios visuales", "Paletas y tipografía", "Aplicaciones de marca"),
    outline("desarrollo-web", "code", "Desarrollo web desde cero", "HTML, CSS y JavaScript con proyectos reales.",
        "HTML básico", "CSS moderno", "JavaScript práctico", "Proyecto final"),
    outline("introduccion-ia", "code", "Introducción a la IA", "Conceptos, herramientas y casos de uso.",
        "Qué es la inteligencia artificial", "Modelos de lenguaje", "Aplicaciones prácticas"),
    outline("marketing-digital", "growth", "Marketing digital estratégico", "Campañas, audiencias y análisis de resultados.",
        "Estrategia digital", "Redes sociales", "Métricas y campañas"),
    outline("emprender", "growth", "Emprender paso a paso", "De la idea al primer cliente.",
        "Validar una idea", "Modelo de negocio", "Lanzamiento"),
)

private fun outline(key: String, company: String, title: String, description: String, vararg lessons: String) =
    SourceCourse(key, company, title, description, listOf(SourceModule("Contenido del curso",
        lessons.mapIndexed { index, lesson -> SourceLesson("leccion-${index + 1}", lesson) })))

private fun uxCourse(): SourceCourse {
    val activities = unidadesUxUi.mapIndexed { index, unit ->
        val original = unit.leccionPrevia?.let { CursoFundamentosUxUi.lecciones[it - 1] }
        val sections = buildList {
            addAll(listOf("Objetivo\n${unit.objetivo}", "Explicación\n${unit.explicacion}",
                "Ejemplo\n${unit.ejemplo}", "Actividad\n${unit.actividad}", "Resultado esperado\n${unit.resultado}"))
            original?.recursos.orEmpty().forEach { use ->
                add("${use.material.titulo}\n${use.indicacion}\n${use.material.contenido}")
            }
            unit.materiales.forEach { material ->
                add(listOfNotNull(material.titulo, material.url, material.texto).joinToString("\n"))
            }
        }
        SourceLesson("unidad-${index + 1}", unit.titulo, sections.joinToString("\n\n"),
            url = unit.materiales.firstNotNullOfOrNull { it.url },
            previous = if (index == 0) null else "unidad-$index")
    }
    val exam = SourceLesson("examen-final", "Examen final", "Responde las 12 preguntas. Necesitas 10 aciertos.",
        previous = activities.last().key,
        exercise = json.writeValueAsString(mapOf(
            "maxAttempts" to 20,
            "passingScorePercent" to 83,
            "questions" to preguntasUxUi.map {
                mapOf("prompt" to it.enunciado, "options" to it.opciones, "correctOption" to it.correcta)
            },
        )))
    val modules = modulosUxUi.zip(activities.chunked(3)).mapIndexed { index, (title, lessons) ->
        SourceModule(title, if (index == modulosUxUi.lastIndex) lessons + exam else lessons)
    }
    return SourceCourse("fundamentos-ux-ui", "pixel", CursoFundamentosUxUi.titulo,
        "Curso práctico en español. Investiga, diseña y prueba el recorrido para descubrir y unirse a una comunidad. Incluye proyecto y examen final.",
        modules)
}
