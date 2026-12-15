package com.example.nexora.data

import java.io.InputStream
import kotlinx.coroutines.CancellationException
import java.net.URI

internal data class Adjunto(val id: String, val tipo: String, val tamano: Long)
internal data class LeccionAutor(val id: String, val titulo: String)
internal data class ModuloAutor(val titulo: String, val lecciones: List<LeccionAutor>)
internal data class RevisionAutor(val numero: Int, val modulos: List<ModuloAutor>)

internal const val TIPO_PDF = "application/pdf"
internal const val MAX_PDF_BYTES = 5L * 1024 * 1024

/** PDF de lección: almacenamiento privado en Supabase Storage, siempre a través de Ktor. */
internal class MediosNube(private val cliente: ClienteNube) {

    /** Última revisión con los UUID de las lecciones, para adjuntar archivos. */
    suspend fun revisionAutor(empresa: String, curso: String, token: String): RevisionAutor {
        val json = cliente.ktor("/companies/${codificar(empresa)}/courses/${codificar(curso)}/revisions/latest", token)
        return RevisionAutor(json.getInt("number"), json.objetos("modules").map { modulo ->
            ModuloAutor(modulo.getString("title"), modulo.objetos("lessons").map { LeccionAutor(it.uuid("id"), it.getString("title")) })
        })
    }

    suspend fun pdfs(leccion: String, token: String): List<Adjunto> =
        cliente.ktor("/media/lesson/${codificar(leccion)}", token).objetos("items")
            .map { Adjunto(it.uuid("id"), it.getString("contentType"), it.getLong("size")) }
            .filter { it.tipo == TIPO_PDF }

    // Los PDF son opcionales. Si el almacenamiento no está configurado (503), no se consulta lección a lección.
    suspend fun pdfsDeLecciones(lecciones: List<String>, token: String): Map<String, List<Adjunto>> {
        val resultado = LinkedHashMap<String, List<Adjunto>>()
        for (leccion in lecciones) {
            resultado[leccion] = try {
                pdfs(leccion, token)
            } catch (error: CancellationException) {
                throw error
            } catch (error: ApiNubeError) {
                if (error.status == 503) return emptyMap()
                emptyList()
            } catch (error: Exception) {
                emptyList()
            }
        }
        return resultado
    }

    suspend fun subirPdf(leccion: String, tamano: Long, entrada: InputStream, token: String): Adjunto {
        validarPdf(tamano)?.let { throw IllegalStateException(it) }
        val json = cliente.subir("/media/lesson/${codificar(leccion)}", token, TIPO_PDF, tamano, entrada)
        return Adjunto(json.uuid("id"), json.getString("contentType"), json.getLong("size"))
    }

    /** URL temporal firmada. Solo se acepta HTTPS, o HTTP hacia el anfitrión en depuración. */
    suspend fun enlace(media: String, token: String): String {
        val url = cliente.ktor("/media/${codificar(media)}/download", token, "POST").getString("url")
        check(urlDescarga(url, cliente.config.depuracion)) { "El enlace temporal recibido no es válido." }
        return url
    }
}

internal fun validarPdf(tamano: Long): String? =
    if (tamano <= 0 || tamano > MAX_PDF_BYTES) "Selecciona un PDF de hasta 5 MiB que contenga datos." else null

internal fun urlDescarga(url: String, depuracion: Boolean): Boolean = runCatching {
    val uri = URI(url)
    val host = uri.host?.lowercase() ?: return false
    uri.userInfo == null && (uri.scheme == "https" ||
        (depuracion && uri.scheme == "http" && host in setOf("localhost", "127.0.0.1", "10.0.2.2")))
}.getOrDefault(false)
