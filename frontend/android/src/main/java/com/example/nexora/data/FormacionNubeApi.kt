package com.example.nexora.data

import org.json.JSONArray
import org.json.JSONObject

internal data class CursoNube(
    val id: String,
    val titulo: String,
    val empresa: String,
    val descripcion: String,
    val precio: Long,
    val empresaId: String = "",
    val moneda: String = "EUR",
    val categoria: String? = null,
    val temas: List<String> = emptyList(),
    val branding: BrandingNube? = null,
)

/** [origen]: free, purchase o invitation. Las matrículas pagadas no admiten baja. */
internal data class MatriculaNube(val id: String, val cursoId: String, val titulo: String, val origen: String = "")
internal data class PreguntaNube(val titulo: String, val opciones: List<String>)
internal data class LeccionNube(
    val id: String,
    val clave: String,
    val titulo: String,
    val contenido: String,
    val requiere: String?,
    val recurso: String?,
    val preguntas: List<PreguntaNube>,
)
internal data class ModuloNube(val titulo: String, val lecciones: List<LeccionNube>)
internal data class AprendizajeNube(
    val modulos: List<ModuloNube>,
    val completadas: Set<String>,
    val porcentaje: Int,
    val editable: Boolean,
    val ultimoResultado: Map<String, Int>,
)

/** Catálogo público, matrículas y progreso del alumno a través de Ktor. */
internal class FormacionNubeApi(private val cliente: ClienteNube) {

    suspend fun matriculas(token: String) = cliente.paginas("/me/enrollments", token, 20) { row ->
        MatriculaNube(row.uuid("id"), row.uuid("courseId"), row.optString("courseTitle", "Curso matriculado"), row.optString("source"))
    }

    /** Baja voluntaria: el progreso queda como historial y la cuenta puede volver a matricularse. */
    suspend fun desmatricular(token: String, id: String) {
        cliente.ktor("/courses/${codificar(id)}/enrollments", token, "DELETE")
    }

    suspend fun matricular(token: String, id: String) {
        cliente.ktor("/courses/${codificar(id)}/enrollments", token, "POST")
    }

    suspend fun aprendizaje(token: String, id: String): AprendizajeNube {
        val row = cliente.ktor("/courses/${codificar(id)}/learning", token)
        val progress = row.getJSONObject("progress")
        return AprendizajeNube(
            row.getJSONObject("revision").objetos("modules").map { module ->
                ModuloNube(module.getString("title"), module.objetos("lessons").map { lesson ->
                    val exercise = lesson.optJSONObject("exercise")
                    LeccionNube(
                        lesson.uuid("id"), lesson.getString("activityKey"), lesson.getString("title"),
                        lesson.optString("body"), lesson.textoOpcional("prerequisiteKey"),
                        lesson.textoOpcional("resourceUrl"),
                        exercise?.objetos("questions").orEmpty().map { question ->
                            PreguntaNube(question.getString("prompt"), question.textos("options"))
                        },
                    )
                })
            },
            progress.textos("completedLessonIds").toSet(),
            progress.getInt("percent"),
            row.getBoolean("canProgress"),
            row.objetos("attempts").associate { it.uuid("lessonId") to it.getInt("scorePercent") },
        )
    }

    suspend fun completar(token: String, curso: String, leccion: String, respuestas: List<Int>?) {
        val path = "/courses/${codificar(curso)}/lessons/${codificar(leccion)}"
        if (respuestas == null) cliente.ktor("$path/complete", token, "POST")
        else cliente.ktor("$path/attempts", token, "POST", JSONObject().put("answers", JSONArray(respuestas)))
    }
}
