package com.example.nexora.ui

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.example.nexora.data.InvitacionPropia
import com.example.nexora.data.Registro
import com.example.nexora.data.UsuariosAdminNube
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Cuenta de Supabase Auth: acceso, registro, contraseña, MFA e invitaciones dentro de la app. */
internal class CuentaNubeViewModel(app: Application) : ViewModelNube(app) {
    val config = sesion.config
    val usuario = sesion.sesion
    val restaurando = sesion.restaurandoSesion
    private val usuarios = UsuariosAdminNube(sesion.cliente)
    private val invitacionesMutable = MutableStateFlow<List<InvitacionPropia>>(emptyList())
    val invitaciones = invitacionesMutable.asStateFlow()

    init {
        viewModelScope.launch { sesion.restaurar() }
    }

    fun entrar(email: String, password: String) = ejecutar {
        sesion.iniciar(sesion.auth.entrar(email.trim(), password))
    }

    fun registrar(email: String, password: String) = ejecutar {
        when (val registro = sesion.auth.registrar(email.trim(), password)) {
            is Registro.Activa -> sesion.iniciar(registro.sesion)
            // Nexora no usa correos de confirmación: el proyecto Supabase debe tener «Confirm email» desactivado.
            Registro.PendienteConfirmacion -> throw IllegalStateException(
                "La cuenta quedó pendiente de confirmar por correo y Nexora no usa esos correos. " +
                    "Pide a la administración del proyecto Supabase que desactive «Confirm email» y confirme tu cuenta.")
        }
    }

    /** Cambia la contraseña y cierra todas las sesiones, también esta. */
    fun cambiarPassword(nueva: String) = ejecutar {
        val acceso = token()
        sesion.auth.cambiarPassword(acceso, nueva)
        sesion.cerrar(global = true)
        avisar("Contraseña guardada. Se cerraron tus sesiones: vuelve a iniciar sesión.")
    }

    /** Eleva la sesión a aal2 con el TOTP y después repite la operación que lo pidió. */
    fun verificarMfa(codigo: String, despues: () -> Unit = {}) = ejecutar {
        val acceso = token()
        val factor = sesion.auth.factorTotp(acceso)
            ?: throw IllegalStateException("La cuenta no tiene un autenticador TOTP verificado.")
        sesion.iniciar(sesion.auth.verificarTotp(acceso, factor, codigo.trim()))
        avisar("Identidad verificada.")
        despues()
    }

    fun salir() = ejecutar {
        sesion.cerrar()
        invitacionesMutable.value = emptyList()
    }

    fun cargarInvitaciones() = ejecutar {
        invitacionesMutable.value = usuarios.invitacionesPropias(token()).filter { it.estado == "pending" }
    }

    fun responder(invitacion: InvitacionPropia, aceptar: Boolean, despues: () -> Unit = {}) = ejecutar {
        val acceso = token()
        usuarios.responder(invitacion.id, aceptar, acceso)
        invitacionesMutable.value = usuarios.invitacionesPropias(acceso).filter { it.estado == "pending" }
        avisar(if (aceptar) "Invitación aceptada: ya tienes acceso a ${invitacion.empresa}." else "Invitación rechazada.")
        despues()
    }
}
