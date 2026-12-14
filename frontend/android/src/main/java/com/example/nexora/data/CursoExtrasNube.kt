package com.example.nexora.data

import org.json.JSONArray
import org.json.JSONObject

// ── Comunidad del curso ──
internal data class PaginaComunidad(val entradas: List<EntradaMuro>, val siguiente: String?)
internal data class HiloComunidad(val entrada: EntradaMuro, val comentarios: List<EntradaMuro>, val escribe: Boolean, val moderador: Boolean)
internal data class DenunciaComunidad(val id: String, val entrada: String, val motivo: String, val detalle: String?, val estado: String)

// ── Tutor ──
internal data class Conversacion(
    val id: String, val cursoId: String, val alumno: String, val tutor: String,
    val soyAlumno: Boolean, val ultimo: Int, val sinLeer: Int, val ultimaFecha: String?,
)
internal data class MensajeTutor(val seq: Int, val autor: String, val texto: String, val fecha: String)
internal data class MensajesTutor(val conversacion: Conversacion, val escribe: Boolean, val mensajes: List<MensajeTutor>)

// ── Compras e invitaciones a cursos ──
internal data class Pedido(val id: String, val cursoId: String, val precio: Long, val moneda: String, val estado: String, val fallo: String?)
internal data class ConfirmacionPedido(val pedido: Pedido, val matriculado: Boolean)
internal sealed interface Canje {
    data object Matriculado : Canje
    data class PagoPendiente(val pedido: Pedido) : Canje
}
internal data class InvitacionCurso(
    val id: String, val modo: String, val usos: Int, val maxUsos: Int, val caduca: String, val revocada: Boolean, val codigo: String?,
)
internal val modosInvitacion = listOf("complimentary" to "Gratis", "simulated_purchase" to "Con compra simulada")

// ── Informes ──
internal data class ResumenCurso(
    val id: String, val titulo: String, val estado: String, val matriculas: Long, val completadas: Long, val progreso: Int, val nota: Int?,
)
internal data class ResumenEmpresa(
    val cursos: Int, val borradores: Int, val publicados: Int, val archivados: Int,
    val matriculas: Long, val activos: Long, val completadas: Long, val progreso: Int, val porCurso: List<ResumenCurso>,
)
internal data class ProgresoAlumno(
    val nombre: String, val origen: String, val completadas: Int, val total: Int, val progreso: Int,
    val intentos: Int, val aprobados: Int, val mejorNota: Int?,
)
internal data class EventoAuditoria(val id: String, val fecha: String, val accion: String, val objetivo: String, val resultado: String, val actor: String?)

/** Comunidad, tutor, compras simuladas, invitaciones a cursos e informes de Ktor. */
internal class CursoExtrasNube(private val cliente: ClienteNube) {

    suspend fun comunidad(curso: String, cursor: String?, token: String): PaginaComunidad {
        val json = cliente.ktor("/courses/${codificar(curso)}/community/posts?limit=20" +
            (cursor?.let { "&cursor=${codificar(it)}" }.orEmpty()), token)
        return PaginaComunidad(json.objetos("posts").map(::entradaMuro), json.textoOpcional("nextCursor"))
    }

    suspend fun publicar(curso: String, titulo: String, texto: String, token: String): EntradaMuro =
        entradaMuro(cliente.ktor("/courses/${codificar(curso)}/community/posts", token, "POST",
            JSONObject().put("title", titulo.trim()).put("body", texto.trim()).put("links", JSONArray())))

    suspend fun hilo(entrada: String, token: String): HiloComunidad {
        val json = cliente.ktor("/community/posts/${codificar(entrada)}", token)
        return HiloComunidad(entradaMuro(json.getJSONObject("post")), json.objetos("comments").map(::entradaMuro),
            json.optBoolean("canWrite"), json.optBoolean("isModerator"))
    }

    suspend fun comentar(entrada: String, texto: String, token: String) {
        cliente.ktor("/community/posts/${codificar(entrada)}/comments", token, "POST",
            JSONObject().put("body", texto.trim()).put("links", JSONArray()))
    }

    suspend fun reaccionar(entrada: String, tipo: String, activa: Boolean, token: String): Reacciones {
        require(tipo in tiposReaccion.map { it.first })
        return reacciones(cliente.ktor("/community/items/${codificar(entrada)}/reactions/$tipo", token, if (activa) "PUT" else "DELETE"))
    }

    suspend fun borrar(entrada: String, token: String) {
        cliente.ktor("/community/items/${codificar(entrada)}", token, "DELETE")
    }

    suspend fun denunciar(entrada: String, motivo: String, detalle: String?, token: String) {
        require(motivo in motivosDenuncia.map { it.first })
        cliente.ktor("/community/items/${codificar(entrada)}/reports", token, "POST",
            JSONObject().put("reason", motivo).put("details", detalle?.trim()?.ifEmpty { null } ?: JSONObject.NULL))
    }

    suspend fun denuncias(curso: String, token: String): List<DenunciaComunidad> =
        cliente.ktor("/courses/${codificar(curso)}/community/reports", token).let { json ->
            (json.optJSONArray("reports")?.let { json.objetos("reports") } ?: json.objetos("items")).map {
                DenunciaComunidad(it.uuid("id"), it.uuid("itemId"), it.getString("reason"), it.textoOpcional("details"), it.getString("status"))
            }
        }

    suspend fun resolver(denuncia: String, retirar: Boolean, token: String) {
        cliente.ktor("/community/reports/${codificar(denuncia)}/resolve", token, "POST",
            JSONObject().put("resolution", if (retirar) "remove_content" else "dismiss"))
    }

    // ── Tutor ──

    suspend fun abrirConversacion(curso: String, token: String): String =
        cliente.ktor("/courses/${codificar(curso)}/tutor-conversations", token, "POST", JSONObject()).uuid("id")

    suspend fun conversaciones(token: String): List<Conversacion> =
        cliente.ktor("/me/tutor-conversations", token).objetos("conversations").map(::conversacion)

    suspend fun mensajes(conversacion: String, despues: Int, token: String): MensajesTutor {
        val json = cliente.ktor("/tutor-conversations/${codificar(conversacion)}/messages?after=$despues&limit=50", token)
        return MensajesTutor(conversacion(json.getJSONObject("conversation")), json.optBoolean("canWrite"),
            json.objetos("messages").map(::mensaje))
    }

    suspend fun enviar(conversacion: String, texto: String, token: String): MensajeTutor =
        mensaje(cliente.ktor("/tutor-conversations/${codificar(conversacion)}/messages", token, "POST", JSONObject().put("body", texto.trim())))

    suspend fun leido(conversacion: String, hasta: Int, token: String) {
        cliente.ktor("/tutor-conversations/${codificar(conversacion)}/read", token, "POST", JSONObject().put("upTo", hasta))
    }

    /** Escucha mensajes nuevos por SSE; devuelve el último `seq` recibido cuando Ktor cierra el flujo. */
    suspend fun escuchar(conversacion: String, despues: Int, token: String, alMensaje: (MensajeTutor) -> Unit): Int =
        cliente.eventos("/tutor-conversations/${codificar(conversacion)}/events?after=$despues", token, despues) { alMensaje(mensaje(it)) }

    // ── Compras simuladas ──

    /** Abre un pedido. La clave hace idempotente el reintento: no se crean dos pedidos. */
    suspend fun comprar(curso: String, clave: String, token: String): Pedido =
        pedido(cliente.ktor("/courses/${codificar(curso)}/orders", token, "POST", null, mapOf("Idempotency-Key" to clave)))

    suspend fun confirmar(pedido: String, token: String): ConfirmacionPedido {
        val json = cliente.ktor("/orders/${codificar(pedido)}/confirm", token, "POST")
        return ConfirmacionPedido(pedido(json.getJSONObject("order")), json.optJSONObject("enrollment") != null)
    }

    suspend fun cancelar(pedido: String, token: String): Pedido = pedido(cliente.ktor("/orders/${codificar(pedido)}/cancel", token, "POST"))

    // ── Invitaciones a cursos ──

    /** El código viaja en el cuerpo, nunca en la URL. */
    suspend fun canjear(codigo: String, token: String): Canje {
        val json = cliente.ktor("/course-invitations/redeem", token, "POST", JSONObject().put("code", codigo.trim()))
        return if (json.optString("result") == "payment_required") Canje.PagoPendiente(pedido(json.getJSONObject("order")))
        else Canje.Matriculado
    }

    suspend fun invitarACurso(curso: String, modo: String, usos: Int, horas: Int, token: String): InvitacionCurso {
        require(modo in modosInvitacion.map { it.first })
        return invitacion(cliente.ktor("/courses/${codificar(curso)}/invitations", token, "POST",
            JSONObject().put("mode", modo).put("maxUses", usos).put("validForHours", horas)))
    }

    suspend fun revocar(invitacion: String, token: String): InvitacionCurso =
        invitacion(cliente.ktor("/course-invitations/${codificar(invitacion)}/revoke", token, "POST"))

    // ── Informes ──

    suspend fun resumen(empresa: String, token: String): ResumenEmpresa {
        val j = cliente.ktor("/companies/${codificar(empresa)}/reports/overview", token)
        return ResumenEmpresa(
            j.getInt("totalCourses"), j.getInt("draftCourses"), j.getInt("publishedCourses"), j.getInt("archivedCourses"),
            j.getLong("totalEnrollments"), j.getLong("activeLearners"), j.getLong("completedEnrollments"), j.getInt("averageProgressPercent"),
            j.objetos("courses").map {
                ResumenCurso(it.uuid("courseId"), it.getString("title"), it.getString("status"), it.getLong("enrollmentCount"),
                    it.getLong("completedCount"), it.getInt("averageProgressPercent"), entero(it, "averageExerciseScorePercent"))
            },
        )
    }

    suspend fun progreso(empresa: String, curso: String, token: String, offset: Int): Pagina<ProgresoAlumno> =
        cliente.pagina("/companies/${codificar(empresa)}/courses/${codificar(curso)}/reports/progress", token, offset, 50) {
            ProgresoAlumno(it.getString("displayName"), it.getString("enrollmentSource"), it.getInt("completedLessons"),
                it.getInt("totalLessons"), it.getInt("progressPercent"), it.getInt("exerciseAttemptsCount"),
                it.getInt("passedExercisesCount"), entero(it, "bestAverageScorePercent"))
        }

    suspend fun auditoria(empresa: String, token: String, offset: Int): Pagina<EventoAuditoria> =
        cliente.pagina("/companies/${codificar(empresa)}/audit-events", token, offset, 50) {
            EventoAuditoria(it.uuid("id"), it.getString("occurredAt"), it.getString("action"),
                "${it.getString("targetType")} ${it.getString("targetId").take(8)}", it.getString("outcome"), it.textoOpcional("actorUserId"))
        }
}

private fun entero(json: JSONObject, campo: String): Int? = if (!json.has(campo) || json.isNull(campo)) null else json.getInt(campo)

internal fun conversacion(json: JSONObject) = Conversacion(
    json.uuid("id"), json.uuid("courseId"), json.uuid("studentId"), json.uuid("tutorId"),
    json.optString("role", "student") == "student", json.optInt("lastSeq"), json.optInt("unread"), json.textoOpcional("lastMessageAt"),
)

internal fun mensaje(json: JSONObject) = MensajeTutor(json.getInt("seq"), json.uuid("senderId"), json.getString("body"), json.optString("createdAt"))

internal fun pedido(json: JSONObject) = Pedido(
    json.uuid("id"), json.uuid("courseId"), json.getLong("priceMinor"), json.getString("currency"),
    json.getString("status"), json.textoOpcional("failureReason"),
)

private fun invitacion(json: JSONObject) = InvitacionCurso(
    json.uuid("id"), json.getString("mode"), json.optInt("uses"), json.optInt("maxUses"), json.optString("expiresAt"),
    json.textoOpcional("revokedAt") != null, json.textoOpcional("code"),
)
