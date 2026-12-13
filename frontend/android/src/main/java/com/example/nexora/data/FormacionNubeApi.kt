package com.example.nexora.data

import com.example.nexora.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID

internal data class CursoNube(
    val id: String,
    val titulo: String,
    val empresa: String,
    val descripcion: String,
    val precio: Long,
)

internal data class MatriculaNube(val cursoId: String, val titulo: String)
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
internal data class GestionNube(val titulos: List<String>, val acceso: Boolean)
internal class ApiNubeError(val status: Int) : IOException()

internal class FormacionNubeApi {
    private val api = BuildConfig.NEXORA_APIURL.trimEnd('/')
    private val auth = BuildConfig.NEXORA_AUTHURL.trimEnd('/')
    private val key = BuildConfig.NEXORA_PUBLISHABLEKEY

    val configurada = https(api) && https(auth) && key.isNotBlank()

    suspend fun entrar(email: String, password: String): String =
        request("$auth/token?grant_type=password", "POST", body = JSONObject()
            .put("email", email).put("password", password), authRequest = true).getString("access_token")

    suspend fun salir(token: String) {
        request("$auth/logout", "POST", token, authRequest = true)
    }

    suspend fun catalogo() = paginas("/catalog/courses").map { row ->
        CursoNube(row.id("id"), row.getString("title"), row.getString("companyName"),
            row.optString("description"), row.getLong("priceMinor"))
    }

    suspend fun matriculas(token: String) = paginas("/me/enrollments", token).map { row ->
        MatriculaNube(row.id("courseId"), row.optString("courseTitle", "Curso matriculado"))
    }

    suspend fun gestion(token: String): GestionNube {
        val path = "/me/course-administration"
        val first = ktor("$path?limit=50&offset=0", token)
        val rows = paginas(path, token, first)
        return GestionNube(rows.map { it.getString("title") },
            first.optBoolean("staffAccess") || first.optBoolean("platformAvailable"))
    }

    suspend fun matricular(token: String, id: String) {
        ktor("/courses/$id/enrollments", token, "POST")
    }

    suspend fun aprendizaje(token: String, id: String): AprendizajeNube {
        val row = ktor("/courses/$id/learning", token)
        val progress = row.getJSONObject("progress")
        return AprendizajeNube(
            row.getJSONObject("revision").objects("modules").map { module ->
                ModuloNube(module.getString("title"), module.objects("lessons").map { lesson ->
                    val exercise = lesson.optJSONObject("exercise")
                    LeccionNube(
                        lesson.id("id"), lesson.getString("activityKey"), lesson.getString("title"),
                        lesson.getString("body"), lesson.optionalString("prerequisiteKey"),
                        lesson.optionalString("resourceUrl"),
                        exercise?.objects("questions").orEmpty().map { question ->
                            PreguntaNube(question.getString("prompt"), question.strings("options"))
                        },
                    )
                })
            },
            progress.strings("completedLessonIds").toSet(),
            progress.getInt("percent"),
            row.getBoolean("canProgress"),
            row.objects("attempts").associate { it.id("lessonId") to it.getInt("scorePercent") },
        )
    }

    suspend fun completar(token: String, curso: String, leccion: String, respuestas: List<Int>?) {
        val path = "/courses/$curso/lessons/$leccion"
        if (respuestas == null) ktor("$path/complete", token, "POST")
        else ktor("$path/attempts", token, "POST", JSONObject().put("answers", JSONArray(respuestas)))
    }

    private suspend fun paginas(path: String, token: String? = null, first: JSONObject? = null): List<JSONObject> {
        val result = mutableListOf<JSONObject>()
        var page = first ?: ktor("$path?limit=50&offset=0", token)
        while (true) {
            val rows = page.objects("items")
            result.addAll(rows)
            if (!page.getBoolean("hasMore")) return result
            if (rows.isEmpty()) throw IOException("Paginación inválida")
            page = ktor("$path?limit=50&offset=${result.size}", token)
        }
    }

    private suspend fun ktor(path: String, token: String?, method: String = "GET", body: JSONObject? = null) =
        request("$api/api/v1$path", method, token, body)

    private suspend fun request(
        url: String, method: String, token: String? = null, body: JSONObject? = null, authRequest: Boolean = false,
    ): JSONObject = withContext(Dispatchers.IO) {
        check(configurada)
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.requestMethod = method
            connection.setRequestProperty("Accept", "application/json")
            if (authRequest) connection.setRequestProperty("apikey", key)
            if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toString().encodeToByteArray()) }
            }
            val status = connection.responseCode
            if (status !in 200..299) throw ApiNubeError(status)
            val payload = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (payload.isBlank()) JSONObject() else JSONObject(payload)
        } finally {
            connection.disconnect()
        }
    }

    private fun JSONObject.id(field: String) = UUID.fromString(getString(field)).toString()
    private fun JSONObject.optionalString(field: String) = if (isNull(field)) null else getString(field)
    private fun JSONObject.objects(field: String) = getJSONArray(field).let { array ->
        List(array.length(), array::getJSONObject)
    }
    private fun JSONObject.strings(field: String) = getJSONArray(field).let { array ->
        List(array.length(), array::getString)
    }
}

internal fun https(value: String): Boolean = runCatching {
    val uri = URI(value)
    uri.scheme == "https" && uri.host != null && uri.userInfo == null &&
        uri.rawQuery == null && uri.rawFragment == null
}.getOrDefault(false)
