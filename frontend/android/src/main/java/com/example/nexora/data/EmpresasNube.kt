package com.example.nexora.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream

/** Ficha pública de una empresa en el directorio (`GET /catalog/companies`). */
internal data class EmpresaDirectorio(
    val id: String, val nombre: String, val branding: BrandingNube?, val categoria: String?, val icono: String?,
    val miembros: Int, val cursos: Int,
)

/** Membresía de la cuenta con sesión (`GET /me/companies`). */
internal data class MiEmpresa(val id: String, val nombre: String, val rol: String, val activa: Boolean)

internal data class Reacciones(val conteo: Map<String, Int>, val mias: Set<String>)
internal data class EntradaMuro(
    val id: String, val autor: String?, val titulo: String?, val texto: String?, val enlaces: List<String>,
    val reacciones: Reacciones, val comentarios: Int, val retirada: Boolean, val fecha: String,
)
internal data class PaginaMuro(val entradas: List<EntradaMuro>, val moderador: Boolean, val siguiente: String?)
internal data class HiloMuro(val entrada: EntradaMuro, val comentarios: List<EntradaMuro>, val moderador: Boolean)
internal data class DenunciaMuro(val id: String, val entrada: String, val motivo: String, val detalle: String?, val estado: String)

internal data class VideoEmpresa(
    val id: String, val titulo: String, val descripcion: String?, val tamano: Long, val estado: String,
    val claveSubida: String, val autor: String, val fecha: String,
)
internal data class RecursoEmpresa(
    val id: String, val titulo: String, val tipo: String, val url: String?, val tamano: Long?, val autor: String,
)

internal val tiposReaccion = listOf("like" to "Me gusta", "useful" to "Útil", "insightful" to "Interesante")
internal val motivosDenuncia = listOf("spam" to "Spam", "abuse" to "Abuso", "off_topic" to "Fuera de tema", "other" to "Otro")

internal const val TIPO_MP4 = "video/mp4"
internal const val MAX_VIDEO_BYTES = 20L * 1000 * 1000
internal val tiposRecurso = setOf(TIPO_PDF, "image/png", "image/jpeg")

/** Directorio, muro, vídeos y recursos de empresa (V26–V28). Ktor comprueba la membresía en cada llamada. */
internal class EmpresasNube(private val cliente: ClienteNube) {

    suspend fun directorio(offset: Int): Pagina<EmpresaDirectorio> = cliente.pagina("/catalog/companies", null, offset, 20) { fila ->
        val branding = fila.optJSONObject("branding")
        EmpresaDirectorio(
            fila.uuid("companyId"), fila.getString("companyName"), branding?.let(::brandingSeguro),
            branding?.textoOpcional("category")?.trim()?.take(60), branding?.textoOpcional("icon")?.take(16),
            fila.optInt("activeMemberCount"), fila.optInt("publishedCourseCount"),
        )
    }

    suspend fun misEmpresas(token: String): List<MiEmpresa> = cliente.paginas("/me/companies", token, 100) {
        MiEmpresa(it.uuid("id"), it.getString("name"), it.optString("role"),
            it.optString("status") == "active" && it.optString("membershipStatus", "active") == "active")
    }

    // ── Muro ──

    suspend fun muro(empresa: String, cursor: String?, token: String): PaginaMuro {
        val json = cliente.ktor("/companies/${codificar(empresa)}/feed/posts?limit=20" +
            (cursor?.let { "&cursor=${codificar(it)}" }.orEmpty()), token)
        return PaginaMuro(json.objetos("posts").map(::entradaMuro), json.optBoolean("isModerator"), json.textoOpcional("nextCursor"))
    }

    suspend fun publicar(empresa: String, titulo: String?, texto: String, enlaces: List<String>, token: String): EntradaMuro =
        entradaMuro(cliente.ktor("/companies/${codificar(empresa)}/feed/posts", token, "POST", JSONObject()
            .put("title", titulo?.trim()?.ifEmpty { null } ?: JSONObject.NULL).put("body", texto.trim()).put("links", JSONArray(enlaces))))

    suspend fun hilo(entrada: String, token: String): HiloMuro {
        val json = cliente.ktor("/feed/items/${codificar(entrada)}", token)
        return HiloMuro(entradaMuro(json.getJSONObject("post")), json.objetos("comments").map(::entradaMuro), json.optBoolean("isModerator"))
    }

    suspend fun comentar(entrada: String, texto: String, token: String) {
        cliente.ktor("/feed/items/${codificar(entrada)}/comments", token, "POST",
            JSONObject().put("body", texto.trim()).put("links", JSONArray()))
    }

    suspend fun reaccionar(entrada: String, tipo: String, activa: Boolean, token: String): Reacciones {
        require(tipo in tiposReaccion.map { it.first })
        return reacciones(cliente.ktor("/feed/items/${codificar(entrada)}/reactions/$tipo", token, if (activa) "PUT" else "DELETE"))
    }

    suspend fun borrar(entrada: String, token: String) {
        cliente.ktor("/feed/items/${codificar(entrada)}", token, "DELETE")
    }

    suspend fun denunciar(entrada: String, motivo: String, detalle: String?, token: String) {
        require(motivo in motivosDenuncia.map { it.first })
        cliente.ktor("/feed/items/${codificar(entrada)}/reports", token, "POST",
            JSONObject().put("reason", motivo).put("details", detalle?.trim()?.ifEmpty { null } ?: JSONObject.NULL))
    }

    suspend fun denuncias(empresa: String, token: String): List<DenunciaMuro> =
        cliente.ktor("/companies/${codificar(empresa)}/feed/reports", token).objetos("reports").map {
            DenunciaMuro(it.uuid("id"), it.uuid("itemId"), it.getString("reason"), it.textoOpcional("details"), it.getString("status"))
        }

    suspend fun resolver(denuncia: String, retirar: Boolean, token: String) {
        cliente.ktor("/feed/reports/${codificar(denuncia)}/resolve", token, "POST",
            JSONObject().put("resolution", if (retirar) "remove_content" else "dismiss"))
    }

    // ── Vídeos ──

    suspend fun videos(empresa: String, token: String): List<VideoEmpresa> =
        cliente.paginas("/companies/${codificar(empresa)}/videos", token, 50, ::video)

    /**
     * Sube un MP4 en streaming. [clave] identifica la subida: con la misma clave, Ktor devuelve el
     * vídeo ya publicado o reinicia una subida fallida sin crear otro registro.
     */
    suspend fun subirVideo(
        empresa: String, clave: String, titulo: String, descripcion: String?, tamano: Long, entrada: InputStream, token: String,
    ): VideoEmpresa {
        validarVideo(tamano)?.let { throw IllegalStateException(it) }
        val consulta = "uploadKey=${codificar(clave)}&title=${codificar(titulo.trim())}" +
            (descripcion?.trim()?.ifEmpty { null }?.let { "&description=${codificar(it)}" }.orEmpty())
        return video(cliente.subir("/companies/${codificar(empresa)}/videos?$consulta", token, TIPO_MP4, tamano, entrada))
    }

    /** URL firmada de corta duración, solo para miembros activos. */
    suspend fun reproduccion(empresa: String, video: String, token: String): String {
        val url = cliente.ktor("/companies/${codificar(empresa)}/videos/${codificar(video)}/playback", token).getString("url")
        check(urlDescarga(url, cliente.config.depuracion)) { "El enlace temporal recibido no es válido." }
        return url
    }

    suspend fun borrarVideo(empresa: String, video: String, token: String) {
        cliente.ktor("/companies/${codificar(empresa)}/videos/${codificar(video)}", token, "DELETE")
    }

    // ── Recursos ──

    suspend fun recursos(empresa: String, token: String): List<RecursoEmpresa> =
        cliente.paginas("/companies/${codificar(empresa)}/resources", token, 50) {
            RecursoEmpresa(it.uuid("id"), it.getString("title"), it.getString("kind"), it.textoOpcional("url"),
                if (it.isNull("sizeBytes") || !it.has("sizeBytes")) null else it.getLong("sizeBytes"), it.uuid("authorId"))
        }

    suspend fun crearEnlace(empresa: String, titulo: String, url: String, token: String) {
        check(enlaceHttps(url.trim())) { "El enlace debe usar HTTPS." }
        cliente.ktor("/companies/${codificar(empresa)}/resources", token, "POST",
            JSONObject().put("title", titulo.trim()).put("url", url.trim()))
    }

    suspend fun subirRecurso(empresa: String, titulo: String, tipo: String, tamano: Long, entrada: InputStream, token: String) {
        check(tipo in tiposRecurso) { "Solo se admiten PDF, PNG o JPEG." }
        validarPdf(tamano)?.let { throw IllegalStateException("Selecciona un archivo de hasta 5 MiB que contenga datos.") }
        cliente.subir("/companies/${codificar(empresa)}/resources/files?title=${codificar(titulo.trim())}", token, tipo, tamano, entrada)
    }

    suspend fun abrirRecurso(empresa: String, recurso: String, token: String): String {
        val url = cliente.ktor("/companies/${codificar(empresa)}/resources/${codificar(recurso)}/open", token, "POST").getString("url")
        check(urlDescarga(url, cliente.config.depuracion)) { "El enlace recibido no es válido." }
        return url
    }

    suspend fun borrarRecurso(empresa: String, recurso: String, token: String) {
        cliente.ktor("/companies/${codificar(empresa)}/resources/${codificar(recurso)}", token, "DELETE")
    }
}

/** Enlace externo seguro de mostrar: HTTPS, con anfitrión y sin credenciales. */
internal fun enlaceHttps(url: String): Boolean = runCatching {
    val uri = java.net.URI(url)
    uri.scheme == "https" && !uri.host.isNullOrEmpty() && uri.userInfo == null
}.getOrDefault(false)

internal fun validarVideo(tamano: Long): String? =
    if (tamano <= 0 || tamano > MAX_VIDEO_BYTES) "Selecciona un vídeo MP4 de hasta 20 MB que contenga datos." else null

internal fun reacciones(json: JSONObject?): Reacciones {
    val conteo = json?.optJSONObject("counts")
    return Reacciones(tiposReaccion.associate { (tipo, _) -> tipo to (conteo?.optInt(tipo) ?: 0) },
        json?.textos("mine").orEmpty().toSet())
}

internal fun entradaMuro(json: JSONObject): EntradaMuro {
    val retirada = json.optString("status") == "removed"
    return EntradaMuro(
        json.uuid("id"), json.textoOpcional("authorId"), json.textoOpcional("title"), json.textoOpcional("body"),
        json.textos("links").filter(::enlaceHttps), reacciones(json.optJSONObject("reactions")),
        json.optInt("commentCount"), retirada, json.optString("createdAt"),
    )
}

private fun video(json: JSONObject) = VideoEmpresa(
    json.uuid("id"), json.getString("title"), json.textoOpcional("description"), json.optLong("sizeBytes"),
    json.getString("status"), json.uuid("uploadKey"), json.uuid("authorId"), json.optString("createdAt"),
)
