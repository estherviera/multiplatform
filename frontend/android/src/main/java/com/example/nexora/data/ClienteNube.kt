package com.example.nexora.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.UUID

/** Error HTTP de Ktor o de Supabase Auth, con el código de error del cuerpo si lo hay. */
internal class ApiNubeError(val status: Int, val codigo: String? = null) : IOException("HTTP $status ${codigo.orEmpty()}") {
    val requiereMfa: Boolean
        get() = status == 403 && codigo in setOf("mfa_required", "mfa_reauthentication_required")
}

internal data class Pagina<T>(val items: List<T>, val offset: Int, val hayMas: Boolean)

/** Cliente HTTP mínimo para Ktor y Supabase Auth. No sigue redirecciones ni registra cuerpos. */
internal class ClienteNube(val config: ConfigNube) {
    private companion object {
        const val JSON = "application/json; charset=utf-8"
    }

    suspend fun ktor(
        path: String, token: String?, metodo: String = "GET", cuerpo: Any? = null,
        cabeceras: Map<String, String> = emptyMap(),
    ): JSONObject {
        val bytes = cuerpo?.toString()?.encodeToByteArray()
        return enviar(
            "${config.api}/api/v1$path", metodo, token, apikey = false, cabeceras = cabeceras,
            tipo = JSON, longitud = bytes?.size?.toLong(), escribir = bytes?.let { datos -> { it.write(datos) } },
        )
    }

    suspend fun auth(path: String, token: String?, metodo: String = "POST", cuerpo: Any? = null): JSONObject {
        val bytes = cuerpo?.toString()?.encodeToByteArray()
        return enviar(
            "${config.auth}$path", metodo, token, apikey = true,
            tipo = JSON, longitud = bytes?.size?.toLong(), escribir = bytes?.let { datos -> { it.write(datos) } },
        )
    }

    /**
     * Sube un archivo en streaming desde [entrada], sin cargarlo en memoria. [tamano] fija la
     * longitud para que Ktor pueda rechazar de entrada lo que supere el límite.
     */
    suspend fun subir(
        path: String, token: String, tipo: String, tamano: Long, entrada: InputStream,
        cabeceras: Map<String, String> = emptyMap(),
    ): JSONObject = enviar("${config.api}/api/v1$path", "POST", token, apikey = false, cabeceras = cabeceras,
        tipo = tipo, longitud = tamano, lectura = 120_000) { salida -> entrada.use { it.copyTo(salida, 64 * 1024) } }

    private suspend fun enviar(
        url: String, metodo: String, token: String?, apikey: Boolean,
        cabeceras: Map<String, String> = emptyMap(), tipo: String? = null, longitud: Long? = null,
        lectura: Int = 20_000, escribir: ((OutputStream) -> Unit)? = null,
    ): JSONObject = withContext(Dispatchers.IO) {
        check(config.completa) { "Configuración de Nexora incompleta" }
        val conexion = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            conexion.instanceFollowRedirects = false
            conexion.connectTimeout = 10_000
            conexion.readTimeout = lectura
            conexion.requestMethod = metodo
            conexion.setRequestProperty("Accept", "application/json")
            if (apikey) conexion.setRequestProperty("apikey", config.clave)
            if (token != null) conexion.setRequestProperty("Authorization", "Bearer $token")
            cabeceras.forEach { (nombre, valor) -> conexion.setRequestProperty(nombre, valor) }
            if (escribir != null) {
                conexion.doOutput = true
                conexion.setRequestProperty("Content-Type", tipo ?: "application/octet-stream")
                if (longitud != null) conexion.setFixedLengthStreamingMode(longitud) else conexion.setChunkedStreamingMode(0)
                conexion.outputStream.use(escribir)
            }
            val status = conexion.responseCode
            val flujo = if (status in 200..299) conexion.inputStream else conexion.errorStream
            val texto = flujo?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) throw ApiNubeError(status, codigoError(texto))
            when {
                texto.isBlank() -> JSONObject()
                texto.trimStart().startsWith("[") -> JSONObject().put("items", JSONArray(texto))
                else -> JSONObject(texto)
            }
        } finally {
            conexion.disconnect()
        }
    }

    /**
     * Lee un flujo SSE de Ktor hasta que el servidor lo cierra y devuelve el último id recibido.
     * Cada evento `message` llega a [alEvento] con su JSON. Se cancela con la corrutina.
     */
    suspend fun eventos(path: String, token: String, despues: Int, alEvento: (JSONObject) -> Unit): Int = withContext(Dispatchers.IO) {
        check(config.completa) { "Configuración de Nexora incompleta" }
        val conexion = URI("${config.api}/api/v1$path").toURL().openConnection() as HttpURLConnection
        var ultimo = despues
        try {
            conexion.instanceFollowRedirects = false
            conexion.connectTimeout = 10_000
            conexion.readTimeout = 30_000
            conexion.setRequestProperty("Accept", "text/event-stream")
            conexion.setRequestProperty("Authorization", "Bearer $token")
            conexion.setRequestProperty("Last-Event-ID", despues.toString())
            val status = conexion.responseCode
            if (status !in 200..299) {
                val texto = conexion.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                throw ApiNubeError(status, codigoError(texto))
            }
            conexion.inputStream.bufferedReader(Charsets.UTF_8).use { lector ->
                var id: Int? = null
                var tipo = "message"
                val datos = StringBuilder()
                while (true) {
                    ensureActive()
                    val linea = lector.readLine() ?: break
                    when {
                        linea.isEmpty() -> {
                            if (datos.isNotEmpty() && tipo == "message") {
                                alEvento(JSONObject(datos.toString()))
                                id?.let { ultimo = it }
                            }
                            id = null; tipo = "message"; datos.clear()
                        }
                        linea.startsWith("id:") -> id = linea.substring(3).trim().toIntOrNull()
                        linea.startsWith("event:") -> tipo = linea.substring(6).trim()
                        linea.startsWith("data:") -> datos.append(linea.substring(5).trimStart())
                    }
                }
            }
            ultimo
        } finally {
            conexion.disconnect()
        }
    }

    /** Ktor: {"error":{"code":...}}. Supabase Auth: {"error_code":...} o {"code":"..."}. */
    private fun codigoError(texto: String): String? = try {
        val json = JSONObject(texto)
        json.optJSONObject("error")?.optString("code")?.takeIf(String::isNotEmpty)
            ?: json.optString("error_code").takeIf(String::isNotEmpty)
            ?: json.opt("code")?.takeIf { it is String } as String?
    } catch (_: JSONException) {
        null
    }

    suspend fun <T> paginas(path: String, token: String?, limite: Int = 50, fila: (JSONObject) -> T): List<T> {
        val resultado = mutableListOf<T>()
        while (true) {
            val pagina = pagina(path, token, resultado.size, limite, fila)
            resultado += pagina.items
            if (!pagina.hayMas) return resultado
            if (pagina.items.isEmpty() || resultado.size > 5_000) throw IOException("Paginación inválida")
        }
    }

    suspend fun <T> pagina(
        path: String, token: String?, offset: Int, limite: Int = 20, fila: (JSONObject) -> T,
    ): Pagina<T> {
        val separador = if ('?' in path) '&' else '?'
        val json = ktor("$path${separador}limit=$limite&offset=$offset", token)
        return Pagina(json.objetos("items").map(fila), offset, json.getBoolean("hasMore"))
    }
}

internal fun codificar(valor: String): String = URLEncoder.encode(valor, "UTF-8").replace("+", "%20")

internal fun JSONObject.uuid(campo: String): String = UUID.fromString(getString(campo)).toString()
internal fun JSONObject.textoOpcional(campo: String): String? = if (isNull(campo)) null else optString(campo).takeIf { has(campo) }
internal fun JSONObject.objetos(campo: String): List<JSONObject> =
    optJSONArray(campo)?.let { array -> List(array.length(), array::getJSONObject) }.orEmpty()
internal fun JSONObject.textos(campo: String): List<String> =
    optJSONArray(campo)?.let { array -> List(array.length(), array::getString) }.orEmpty()
