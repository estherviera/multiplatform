package com.example.nexora.data

import org.json.JSONObject

internal data class PerfilCuenta(val id: String, val nombre: String)

internal data class Certificado(
    val id: String, val numero: String, val matriculaId: String, val cursoId: String, val curso: String,
    val empresa: String, val alumno: String, val completadas: Int, val total: Int, val media: Int?, val emitido: String,
)

internal data class Aviso(
    val id: String, val tipo: String, val titulo: String, val texto: String,
    val leido: Boolean, val fecha: String, val cursoId: String?, val empresaId: String?,
)
internal data class BandejaAvisos(val avisos: List<Aviso>, val sinLeer: Int, val hayMas: Boolean)

internal data class PreferenciasAvisos(
    val activos: Boolean, val invitaciones: Boolean, val certificados: Boolean, val comunidad: Boolean,
)

/** Perfil, certificados y avisos de la cuenta con sesión. */
internal class PerfilNube(private val cliente: ClienteNube) {

    /** Crea el perfil de Nexora la primera vez (204). Ktor lo necesita para invitaciones y matrículas. */
    suspend fun inicializar(token: String) {
        cliente.ktor("/me/profile/initialize", token, "POST")
    }

    /** Comprueba el token contra Ktor y devuelve el UUID de Supabase Auth. */
    suspend fun identidad(token: String): String = cliente.ktor("/auth/me", token).uuid("userId")

    suspend fun perfil(token: String) = cliente.ktor("/me/profile", token).let { PerfilCuenta(it.uuid("id"), it.getString("displayName")) }

    suspend fun guardarNombre(token: String, nombre: String) = cliente.ktor(
        "/me/profile", token, "PUT", JSONObject().put("displayName", nombre.trim()),
    ).let { PerfilCuenta(it.uuid("id"), it.getString("displayName")) }

    suspend fun certificados(token: String): List<Certificado> = cliente.paginas("/me/certificates", token, 20, ::certificado)

    suspend fun emitirCertificado(token: String, matricula: String): Certificado =
        certificado(cliente.ktor("/enrollments/${codificar(matricula)}/certificate", token, "POST")).also {
            check(it.matriculaId.equals(matricula, ignoreCase = true)) { "El servidor devolvió un certificado inesperado." }
        }

    suspend fun avisos(token: String, offset: Int, soloSinLeer: Boolean): BandejaAvisos {
        val json = cliente.ktor("/me/notifications?limit=20&offset=$offset&unreadOnly=$soloSinLeer", token)
        return BandejaAvisos(json.objetos("items").map(::aviso), json.getInt("unreadCount"), json.getBoolean("hasMore"))
    }

    suspend fun marcarLeido(token: String, id: String) = aviso(cliente.ktor("/me/notifications/${codificar(id)}/read", token, "POST"))

    suspend fun marcarTodos(token: String): Int = cliente.ktor("/me/notifications/read-all", token, "POST").getInt("markedCount")

    suspend fun preferencias(token: String) = preferencias(cliente.ktor("/me/notification-preferences", token))

    suspend fun guardarPreferencias(token: String, valor: PreferenciasAvisos) = preferencias(cliente.ktor(
        "/me/notification-preferences", token, "PUT",
        JSONObject().put("inAppEnabled", valor.activos).put("invitationEventsEnabled", valor.invitaciones)
            .put("certificateEventsEnabled", valor.certificados).put("communityEventsEnabled", valor.comunidad),
    ))

    private fun preferencias(json: JSONObject) = PreferenciasAvisos(
        json.getBoolean("inAppEnabled"), json.getBoolean("invitationEventsEnabled"),
        json.getBoolean("certificateEventsEnabled"), json.getBoolean("communityEventsEnabled"),
    )
}

internal fun certificado(json: JSONObject) = Certificado(
    json.uuid("id"), json.getString("certificateNumber"), json.uuid("enrollmentId"), json.uuid("courseId"),
    json.getString("courseTitle"), json.getString("companyName"), json.getString("learnerName"),
    json.getInt("completedLessons"), json.getInt("totalLessons"),
    if (json.isNull("averageExerciseScorePercent") || !json.has("averageExerciseScorePercent")) null
    else json.getInt("averageExerciseScorePercent"),
    json.getString("issuedAt"),
)

internal fun aviso(json: JSONObject) = Aviso(
    json.uuid("id"), json.getString("kind"), json.getString("title"), json.getString("body"),
    json.textoOpcional("readAt") != null, json.getString("createdAt"),
    json.textoOpcional("courseId"), json.textoOpcional("companyId"),
)
