package com.example.nexora.data

import org.json.JSONArray
import org.json.JSONObject

internal enum class AmbitoNube { Empresa, Plataforma }

internal data class AccionesCurso(
    val editarTitulo: Boolean, val clasificar: Boolean, val asignarFormadores: Boolean,
    val quitarFormadores: Boolean, val publicar: Boolean, val archivar: Boolean, val publicarRevision: Boolean,
)

internal data class CursoAdmin(
    val id: String, val empresaId: String, val empresa: String, val empresaActiva: Boolean,
    val titulo: String, val estado: String, val visibilidad: String, val formadores: List<String>,
    val formadorPrincipal: String?, val principalActivo: Boolean, val precio: Long, val moneda: String,
    val acciones: AccionesCurso, val categoria: String? = null, val temas: List<String> = emptyList(),
)

internal data class InventarioCursos(val pagina: Pagina<CursoAdmin>, val plataforma: Boolean, val accesoEquipo: Boolean)
internal data class EmpresaPropia(val id: String, val nombre: String, val rol: String, val activa: Boolean)
internal data class Formador(val id: String, val nombre: String)

/**
 * Temario editable tal como lo devuelve Ktor. Cada lección conserva su JSON original para no
 * perder ejercicios ni respuestas correctas al publicar una revisión nueva.
 */
internal data class RevisionEditable(val numero: Int?, val modulos: List<ModuloEditable>)
internal data class ModuloEditable(val titulo: String, val lecciones: List<LeccionEditable>)
internal data class LeccionEditable(
    val clave: String, val titulo: String, val cuerpo: String, val recurso: String?,
    val requiere: String?, val original: JSONObject?,
    /** Ejercicio evaluable; por defecto, el que traía la lección del servidor. */
    val ejercicio: EjercicioEditable? = original?.takeIf { it.optString("kind") == "exercise" }
        ?.optJSONObject("exercise")?.let(::ejercicioDesde),
) {
    val esEjercicio: Boolean get() = ejercicio != null
}

internal data class PreguntaEditable(val enunciado: String, val opciones: List<String>, val correcta: Int)
internal data class EjercicioEditable(val intentos: Int, val aprobado: Int, val preguntas: List<PreguntaEditable>) {
    companion object {
        val nuevo = EjercicioEditable(3, 70, listOf(PreguntaEditable("", listOf("", ""), 0)))
    }
}

internal fun ejercicioDesde(json: JSONObject) = EjercicioEditable(
    json.getInt("maxAttempts"), json.getInt("passingScorePercent"),
    json.objetos("questions").map { pregunta ->
        val opciones = pregunta.getJSONArray("options")
        PreguntaEditable(pregunta.getString("prompt"), List(opciones.length(), opciones::getString), pregunta.getInt("correctOption"))
    },
)

/** Mismos límites que ExerciseRequest y QuestionRequest del contrato. */
internal fun validarEjercicio(ejercicio: EjercicioEditable): String? = when {
    ejercicio.intentos !in 1..20 -> "Los intentos deben estar entre 1 y 20."
    ejercicio.aprobado !in 0..100 -> "La nota mínima debe estar entre 0 y 100 %."
    ejercicio.preguntas.size !in 1..50 -> "Cada ejercicio necesita entre 1 y 50 preguntas."
    ejercicio.preguntas.any { it.enunciado.isBlank() || it.enunciado.length > 1000 } -> "Cada pregunta necesita un enunciado de hasta 1000 caracteres."
    ejercicio.preguntas.any { p -> p.opciones.size !in 2..8 || p.opciones.any { it.isBlank() || it.length > 300 } } ->
        "Cada pregunta necesita entre 2 y 8 opciones con texto."
    ejercicio.preguntas.any { it.correcta !in it.opciones.indices } -> "Marca la respuesta correcta de cada pregunta."
    else -> null
}

/** Cliente de los endpoints de administración de cursos de Ktor (empresa y plataforma). */
internal class CursosAdminNube(private val cliente: ClienteNube) {

    suspend fun inventario(ambito: AmbitoNube, token: String, offset: Int, busqueda: String): InventarioCursos {
        val base = if (ambito == AmbitoNube.Plataforma) "/platform/courses" else "/me/course-administration"
        val filtro = busqueda.trim().takeIf(String::isNotEmpty)?.let { "&q=${codificar(it)}" }.orEmpty()
        val json = cliente.ktor("$base?limit=20&offset=$offset$filtro", token)
        return InventarioCursos(
            Pagina(json.objetos("items").map(::curso), offset, json.getBoolean("hasMore")),
            json.optBoolean("platformAvailable"), json.optBoolean("staffAccess"),
        )
    }

    suspend fun empresas(token: String): List<EmpresaPropia> = cliente.paginas("/me/companies", token, 100) {
        EmpresaPropia(it.uuid("id"), it.getString("name"), it.getString("role"),
            it.optString("status") == "active" && it.optString("membershipStatus", "active") == "active")
    }

    suspend fun formadores(empresa: String, token: String): List<Formador> =
        cliente.paginas("/companies/${codificar(empresa)}/course-trainers", token) {
            Formador(it.uuid("id"), it.optString("displayName"))
        }

    suspend fun crear(empresa: String, titulo: String, token: String): String =
        cliente.ktor("/companies/${codificar(empresa)}/courses", token, "POST", JSONObject().put("title", titulo)).uuid("id")

    /** Revisión vigente o la indicada. Null si el curso aún no tiene temario. */
    suspend fun revision(ambito: AmbitoNube, curso: CursoAdmin, token: String, numero: Int? = null): RevisionEditable? {
        val ruta = rutaCurso(ambito, curso) + "/revisions/editor" + (numero?.let { "?number=$it" }.orEmpty())
        val json = try {
            cliente.ktor(ruta, token)
        } catch (error: ApiNubeError) {
            if (numero == null && error.codigo == "syllabus_not_found") return null
            throw error
        }
        return RevisionEditable(json.getInt("number"), json.objetos("modules").map { modulo ->
            ModuloEditable(modulo.getString("title"), modulo.objetos("lessons").map { leccion ->
                LeccionEditable(
                    leccion.getString("activityKey"), leccion.getString("title"), leccion.optString("body"),
                    leccion.textoOpcional("resourceUrl"), leccion.textoOpcional("prerequisiteKey"), leccion,
                )
            })
        })
    }

    suspend fun publicarRevision(ambito: AmbitoNube, curso: CursoAdmin, temario: RevisionEditable, token: String) {
        cliente.ktor(rutaCurso(ambito, curso) + "/revisions", token, "POST", temarioJson(temario))
    }

    suspend fun publicarRevision(empresa: String, curso: String, temario: RevisionEditable, token: String) {
        cliente.ktor("/companies/${codificar(empresa)}/courses/${codificar(curso)}/revisions", token, "POST", temarioJson(temario))
    }

    suspend fun renombrar(ambito: AmbitoNube, curso: CursoAdmin, titulo: String, token: String) {
        cliente.ktor(rutaCurso(ambito, curso), token, "PATCH", JSONObject().put("title", titulo))
    }

    suspend fun publicar(ambito: AmbitoNube, curso: CursoAdmin, visibilidad: String, precio: Long, moneda: String, token: String) {
        cliente.ktor(rutaCurso(ambito, curso) + "/publish", token, "POST",
            JSONObject().put("visibility", visibilidad).put("priceMinor", precio).put("currency", moneda))
    }

    suspend fun clasificar(ambito: AmbitoNube, curso: CursoAdmin, categoria: String?, temas: List<String>, token: String) {
        cliente.ktor(rutaCurso(ambito, curso) + "/classification", token, "PUT",
            JSONObject().put("categoryId", categoria ?: JSONObject.NULL).put("topicIds", JSONArray(temas)))
    }

    suspend fun archivar(ambito: AmbitoNube, curso: CursoAdmin, token: String) {
        cliente.ktor(rutaCurso(ambito, curso) + "/archive", token, "POST")
    }

    suspend fun asignar(curso: CursoAdmin, formador: String, token: String) {
        cliente.ktor(rutaCurso(AmbitoNube.Empresa, curso) + "/trainers/${codificar(formador)}", token, "PUT")
    }

    suspend fun quitar(curso: CursoAdmin, formador: String, token: String) {
        cliente.ktor(rutaCurso(AmbitoNube.Empresa, curso) + "/trainers/${codificar(formador)}", token, "DELETE")
    }

    suspend fun principal(curso: CursoAdmin, formador: String, token: String) {
        cliente.ktor(rutaCurso(AmbitoNube.Empresa, curso) + "/primary-trainer/${codificar(formador)}", token, "PUT")
    }

    private fun rutaCurso(ambito: AmbitoNube, curso: CursoAdmin) =
        (if (ambito == AmbitoNube.Plataforma) "/platform" else "") +
            "/companies/${codificar(curso.empresaId)}/courses/${codificar(curso.id)}"

    private fun curso(json: JSONObject): CursoAdmin {
        val acciones = json.getJSONObject("actions")
        return CursoAdmin(
            json.uuid("id"), json.uuid("companyId"), json.getString("companyName"),
            json.optString("companyStatus") == "active", json.getString("title"), json.getString("status"),
            json.getString("visibility"), json.textos("trainerIds"), json.textoOpcional("primaryTrainerId"),
            json.optBoolean("primaryTrainerActive"), json.optLong("priceMinor"), json.optString("currency", "EUR"),
            AccionesCurso(
                acciones.optBoolean("editTitle"), acciones.optBoolean("classify"), acciones.optBoolean("assignTrainers"),
                acciones.optBoolean("removeTrainers"), acciones.optBoolean("publish"), acciones.optBoolean("archive"),
                acciones.optBoolean("publishRevision"),
            ),
            json.textoOpcional("categoryId"), json.textos("topicIds"),
        )
    }
}

private val claveActividad = Regex("[a-z0-9][a-z0-9-]{0,63}")

/** Valida el temario con las reglas del contrato antes de enviarlo. Devuelve el error o null. */
internal fun validarTemario(temario: RevisionEditable): String? {
    if (temario.modulos.isEmpty()) return "El temario necesita al menos un módulo."
    val anteriores = mutableSetOf<String>()
    temario.modulos.forEach { modulo ->
        if (modulo.titulo.isBlank() || modulo.lecciones.isEmpty()) return "Cada módulo necesita un título y al menos una lección."
        modulo.lecciones.forEach { leccion ->
            if (leccion.titulo.isBlank() || !claveActividad.matches(leccion.clave) || leccion.clave in anteriores) {
                return "Cada lección necesita un título y una clave única en minúsculas, con números o guiones."
            }
            if (leccion.requiere != null && leccion.requiere !in anteriores) return "El prerrequisito debe aparecer antes en el temario."
            if (leccion.recurso != null && !leccion.recurso.startsWith("https://")) return "Los enlaces de las lecciones requieren HTTPS."
            if (!leccion.esEjercicio && leccion.cuerpo.isBlank() && leccion.recurso == null) {
                return "Cada lección de texto necesita contenido o un enlace."
            }
            leccion.ejercicio?.let(::validarEjercicio)?.let { return "${leccion.titulo.trim()}: $it" }
            anteriores += leccion.clave
        }
    }
    return null
}

/** Clave de actividad estable derivada de un título, única dentro del temario. */
internal fun claveDesdeTitulo(titulo: String, usadas: Set<String>): String {
    val base = java.text.Normalizer.normalize(titulo.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9]+"), "-").trim('-').take(56).ifEmpty { "leccion" }
    var clave = base
    var n = 2
    while (clave in usadas) clave = "$base-${n++}"
    return clave
}

internal fun temarioJson(temario: RevisionEditable): JSONObject = JSONObject().put("modules", JSONArray().apply {
    temario.modulos.forEach { modulo ->
        put(JSONObject().put("title", modulo.titulo.trim()).put("lessons", JSONArray().apply {
            modulo.lecciones.forEach { leccion ->
                val json = JSONObject()
                    .put("activityKey", leccion.clave)
                    .put("title", leccion.titulo.trim())
                    .put("kind", if (leccion.esEjercicio) "exercise" else "text")
                    .put("body", leccion.cuerpo)
                leccion.recurso?.let { json.put("resourceUrl", it) }
                leccion.requiere?.let { json.put("prerequisiteKey", it) }
                leccion.ejercicio?.let { ejercicio ->
                    json.put("exercise", JSONObject()
                        .put("maxAttempts", ejercicio.intentos)
                        .put("passingScorePercent", ejercicio.aprobado)
                        .put("questions", JSONArray().apply {
                            ejercicio.preguntas.forEach { pregunta ->
                                put(JSONObject().put("prompt", pregunta.enunciado.trim())
                                    .put("options", JSONArray(pregunta.opciones.map(String::trim)))
                                    .put("correctOption", pregunta.correcta))
                            }
                        }))
                }
                put(json)
            }
        }))
    }
})
