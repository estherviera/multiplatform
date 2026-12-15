package com.example.nexora.data

import org.json.JSONObject

internal val rolesEmpresa = listOf("member", "trainer", "company_admin")
internal val etiquetaRol = mapOf("member" to "Cliente", "trainer" to "Formador", "company_admin" to "Organizador")

internal data class AccesoUsuarios(val empresa: Boolean, val plataforma: Boolean)
internal data class EmpresaSimple(val id: String, val nombre: String)
internal data class MembresiaCuenta(val empresaId: String, val empresa: String, val rol: String, val estado: String)
internal data class Cuenta(
    val id: String, val email: String, val nombre: String?, val estado: String, val membresias: List<MembresiaCuenta>,
)
/** Fila de miembros o de invitaciones de una empresa. En invitaciones, [id] es el de la invitación. */
internal data class PersonaEmpresa(
    val id: String, val usuarioId: String, val email: String?, val nombre: String?,
    val rol: String, val estado: String, val desactivada: Boolean,
)
/** Cuenta existente que el organizador puede invitar (coincidencia exacta de correo). */
internal data class Candidato(val id: String, val email: String, val nombre: String?, val miembro: Boolean)
internal data class EmpresaCreada(val id: String, val nombre: String, val repetida: Boolean)

internal data class InvitacionPropia(val id: String, val empresa: String, val rol: String, val estado: String)

/** Cliente de los endpoints de cuentas y membresías de Ktor (V25). */
internal class UsuariosAdminNube(private val cliente: ClienteNube) {

    suspend fun acceso(token: String): AccesoUsuarios {
        val json = cliente.ktor("/me/user-administration", token)
        return AccesoUsuarios(json.optBoolean("companyAvailable"), json.optBoolean("platformAvailable"))
    }

    suspend fun empresasGestionables(token: String): List<EmpresaSimple> = cliente.paginas("/me/companies", token, 100) { it }
        .filter { it.optString("role") == "company_admin" && it.optString("status") == "active" &&
            it.optString("membershipStatus", "active") == "active" }
        .map { EmpresaSimple(it.uuid("id"), it.getString("name")) }

    suspend fun empresasPlataforma(token: String, offset: Int) =
        cliente.pagina("/platform/users/companies", token, offset) { EmpresaSimple(it.uuid("id"), it.getString("name")) }

    suspend fun personas(empresa: String, global: Boolean, invitaciones: Boolean, token: String, offset: Int) =
        cliente.pagina(coleccion(empresa, global) + if (invitaciones) "/invitations" else "/members", token, offset) {
            PersonaEmpresa(
                it.uuid("id"), it.optString("userId"), it.textoOpcional("email"), it.textoOpcional("displayName"),
                it.getString("role"), it.getString("status"), it.optBoolean("disabled"),
            )
        }

    /** Busca una cuenta existente por correo exacto. Null si no hay ninguna con ese correo. */
    suspend fun candidato(empresa: String, email: String, token: String): Candidato? {
        val json = cliente.ktor(
            "/companies/${codificar(empresa)}/user-administration/candidates?email=${codificar(email.trim().lowercase())}", token,
        )
        val fila = json.objetos("items").firstOrNull() ?: return null
        return Candidato(fila.uuid("id"), fila.optString("email", email.trim()), fila.textoOpcional("displayName"),
            fila.optBoolean("member"))
    }

    /**
     * Invitación dentro de la app, vinculada al UUID de Supabase Auth del destinatario: solo esa
     * cuenta puede aceptarla. Repetirla devuelve la misma invitación pendiente (200), sin duplicarla.
     */
    suspend fun invitarCuenta(empresa: String, usuario: String, rol: String, token: String): String {
        require(rol in rolesEmpresa)
        return cliente.ktor("/companies/${codificar(empresa)}/invitations", token, "POST",
            JSONObject().put("inviteeUserId", usuario).put("role", rol)).uuid("id")
    }

    /** Alta de empresa (administración global, aal2). La clave hace idempotente el reintento. */
    suspend fun crearEmpresa(slug: String, nombre: String, admin: String, clave: String, token: String): EmpresaCreada {
        val json = cliente.ktor("/platform/companies", token, "POST",
            JSONObject().put("slug", slug).put("name", nombre.trim()).put("initialAdminUserId", admin),
            mapOf("Idempotency-Key" to clave))
        val empresa = json.getJSONObject("company")
        return EmpresaCreada(empresa.uuid("id"), empresa.getString("name"), json.optBoolean("idempotencyReplayed"))
    }

    suspend fun revocar(empresa: String, global: Boolean, id: String, token: String) {
        cliente.ktor(coleccion(empresa, global) + "/invitations/${codificar(id)}/revoke", token, "POST")
    }

    suspend fun membresia(empresa: String, usuario: String, accion: String, rol: String?, token: String) {
        require(accion in setOf("role", "suspend", "reactivate"))
        val ruta = "/companies/${codificar(empresa)}/memberships/${codificar(usuario)}/$accion"
        cliente.ktor(ruta, token, if (accion == "role") "PATCH" else "POST", rol?.let { JSONObject().put("role", it) })
    }

    suspend fun cuentas(busqueda: String, token: String, offset: Int) =
        cliente.pagina("/platform/users" + busqueda.trim().takeIf(String::isNotEmpty)?.let { "?q=${codificar(it)}" }.orEmpty(),
            token, offset, fila = ::filaCuenta)

    suspend fun cuenta(id: String, token: String) = filaCuenta(cliente.ktor("/platform/users/${codificar(id)}", token))

    suspend fun accionCuenta(id: String, accion: String, token: String) {
        require(accion in setOf("suspend", "reactivate"))
        cliente.ktor("/platform/users/${codificar(id)}/$accion", token, "POST")
    }

    suspend fun invitacionesPropias(token: String) = cliente.paginas("/me/invitations", token) {
        InvitacionPropia(it.uuid("id"), it.optString("companyName", "Empresa"), it.getString("role"), it.getString("status"))
    }

    suspend fun responder(id: String, aceptar: Boolean, token: String) {
        cliente.ktor("/me/invitations/${codificar(id)}/${if (aceptar) "accept" else "decline"}", token, "POST")
    }

    private fun coleccion(empresa: String, global: Boolean) =
        (if (global) "/platform" else "") + "/companies/${codificar(empresa)}/user-administration"


    private fun filaCuenta(json: JSONObject) = Cuenta(
        json.uuid("id"), json.getString("email"), json.textoOpcional("displayName"), json.getString("status"),
        json.objetos("memberships").map {
            MembresiaCuenta(it.uuid("companyId"), it.getString("companyName"), it.getString("role"), it.getString("status"))
        },
    )
}

private val mensajesUsuarios = mapOf(
    "company_not_found" to "Esta empresa no está disponible para tu cuenta.",
    "last_company_admin" to "La empresa debe conservar un administrador activo.",
    "last_active_admin" to "La empresa debe conservar un administrador activo.",
    "last_active_admin_required" to "La empresa debe conservar un administrador activo.",
    "membership_already_exists" to "La persona ya tiene una membresía en esta empresa.",
    "invitation_conflict" to "Ya hay una invitación pendiente con otro rol.",
    "invitation_not_pending" to "La invitación ya no está pendiente. Puedes iniciar una nueva si caducó.",
    "transfer_company_admin_first" to "Transfiere primero las funciones de administración de esta persona en sus empresas.",
    "self_suspension_forbidden" to "La cuenta de administración global no se puede suspender a sí misma.",
    "account_unavailable" to "La cuenta debe estar activa y tener el correo confirmado.",
    "account_email_unavailable" to "El servicio de correo no pudo completar el envío. Puedes reintentarlo.",
    "account_directory_unavailable" to "El directorio de cuentas no está disponible.",
    "course_not_found" to "El curso ya no está disponible para esta cuenta.",
    "course_not_draft" to "Esta acción requiere que el curso esté en borrador.",
    "course_not_published" to "Solo se pueden archivar cursos publicados.",
    "active_primary_trainer_required" to "El curso requiere un formador principal activo.",
    "course_archived" to "Los cursos archivados conservan su último temario.",
    "platform_profile_required" to "Crea primero un perfil de Nexora para publicar el temario.",
    "syllabus_not_found" to "El curso todavía no tiene temario.",
    "course_revision_required" to "Guarda el temario con al menos una lección antes de publicar el curso.",
    "tutor_not_available" to "Este curso no tiene tutor disponible.",
    "persistence_unavailable" to "El servidor no pudo consultar la base de datos. Inténtalo de nuevo.",
    "auth_verifier_unavailable" to "No se pudo verificar tu sesión. Inténtalo de nuevo.",
    "invalid_credentials" to "El correo o la contraseña no son correctos.",
    "email_not_confirmed" to "Confirma primero tu correo con el enlace que te enviamos.",
    "user_already_exists" to "Ya existe una cuenta con ese correo.",
    "weak_password" to "La contraseña no cumple la política del proyecto.",
    "same_password" to "La nueva contraseña debe ser distinta de la actual.",
    "reauthentication_needed" to "Vuelve a iniciar sesión antes de cambiar la contraseña.",
    "over_email_send_rate_limit" to "Se han enviado demasiados correos. Espera antes de reintentarlo.",
    "mfa_verification_failed" to "El código no es válido. Usa uno nuevo del autenticador.",
    "invitation_exists" to "Ya hay una invitación pendiente para esa cuenta.",
    "membership_exists" to "Esa cuenta ya es miembro de la empresa.",
    "invitee_not_found" to "No existe ninguna cuenta con ese correo.",
    "company_slug_conflict" to "Ya existe una empresa con ese identificador.",
    "idempotency_conflict" to "Ese alta ya se envió con otros datos. Vuelve a abrir el formulario.",
    "media_not_found" to "El archivo no está disponible para esta cuenta o ya no existe.",
    "media_target_not_found" to "No puedes adjuntar archivos a esta lección con tu cuenta.",
    "media_quota_exceeded" to "Se alcanzó el límite de archivos de la lección o de almacenamiento del curso.",
    "media_storage_unavailable" to "El almacenamiento o el análisis del archivo no están disponibles. Actualiza la lista antes de volver a subirlo.",
    "media_target_changed" to "La lección cambió durante la subida. Actualiza la revisión.",
    "media_busy" to "Hay varias subidas en curso. Inténtalo más tarde.",
    "enrollment_not_found" to "No se encontró la matrícula.",
    "paid_enrollment" to "Las matrículas de cursos de pago no se pueden dar de baja.",
    "course_not_completed" to "Completa el 100 % del curso antes de emitir tu certificado.",
    "profile_required" to "Crea tu perfil antes de continuar.",
    "already_enrolled" to "Ya estás matriculado en este curso.",
    "already_reported" to "Ya denunciaste este contenido.",
    "cannot_report_own_item" to "No puedes denunciar tu propio contenido.",
    "chat_read_only" to "Este curso ya no admite conversaciones nuevas.",
    "community_not_found" to "La comunidad de este curso solo está disponible para alumnos y formadores.",
    "community_read_only" to "La comunidad de este curso es de solo lectura.",
    "conversation_not_found" to "La conversación ya no está disponible.",
    "course_is_free" to "Este curso es gratuito: matricúlate directamente.",
    "course_not_published" to "El curso no está publicado.",
    "course_unavailable" to "El curso no está disponible.",
    "invitation_not_found" to "El código no es válido, caducó o ya se usó.",
    "item_not_found" to "El contenido ya no existe.",
    "item_removed" to "El contenido fue retirado.",
    "order_not_found" to "El pedido no existe o no es tuyo.",
    "payment_required" to "Este curso requiere una compra.",
    "post_not_found" to "La publicación ya no existe.",
    "report_already_resolved" to "La denuncia ya estaba resuelta.",
    "report_not_found" to "La denuncia ya no existe.",
    "tutor_not_available" to "Este curso no tiene un tutor disponible.",
)

/** Mensaje en español para un error de Ktor o de Supabase Auth. */
internal fun mensajeNube(error: ApiNubeError): String = error.codigo?.let(mensajesUsuarios::get) ?: when (error.status) {
    400, 422 -> "Revisa los datos del formulario."
    401 -> "La sesión ha caducado. Vuelve a iniciar sesión."
    403 -> if (error.requiereMfa) "Confirma tu identidad con el código del autenticador." else "Tu cuenta no tiene permiso para esta acción."
    404 -> "El contenido no está disponible."
    409 -> "La operación no es compatible con el estado actual. Actualiza e inténtalo de nuevo."
    429 -> "Hay demasiadas solicitudes. Inténtalo más tarde."
    else -> "El servicio de Nexora no está disponible. Inténtalo de nuevo."
}
