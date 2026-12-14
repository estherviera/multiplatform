package com.example.nexora.ui

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.example.nexora.data.AmbitoNube
import com.example.nexora.data.Aviso
import com.example.nexora.data.CursosAdminNube
import com.example.nexora.data.EmpresasNube
import com.example.nexora.data.PerfilCuenta
import com.example.nexora.data.PerfilNube
import com.example.nexora.data.PreferenciasAvisos
import com.example.nexora.data.UsuariosAdminNube
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Qué paneles de administración ofrece Ktor a esta cuenta. Ktor vuelve a comprobarlo en cada acción. */
internal data class AccesoAdmin(val cursos: Boolean = false, val usuarios: Boolean = false, val informes: Boolean = false)

internal data class EstadoPerfil(
    val perfil: PerfilCuenta? = null,
    val avisos: List<Aviso> = emptyList(),
    val sinLeer: Int = 0,
    val hayMas: Boolean = false,
    val soloSinLeer: Boolean = false,
    val preferencias: PreferenciasAvisos? = null,
    val admin: AccesoAdmin = AccesoAdmin(),
)

/** Perfil de Nexora, avisos con sus preferencias y acceso a los paneles de administración. */
internal class PerfilNubeViewModel(app: Application) : ViewModelNube(app) {
    private val api = PerfilNube(sesion.cliente)
    private val cursos = CursosAdminNube(sesion.cliente)
    private val usuarios = UsuariosAdminNube(sesion.cliente)
    private val empresas = EmpresasNube(sesion.cliente)
    private val mutable = MutableStateFlow(EstadoPerfil())
    val estado = mutable.asStateFlow()

    init {
        viewModelScope.launch {
            sesion.restaurandoSesion.first { !it }
            sesion.sesion.distinctUntilChangedBy { it?.usuarioId }.collect { actual ->
                mutable.value = EstadoPerfil()
                if (actual != null) cargar()
            }
        }
    }

    /** Prepara el perfil (idempotente) y carga avisos y permisos. Los fallos parciales no bloquean el resto. */
    fun cargar() = ejecutar {
        val acceso = token()
        api.inicializar(acceso)
        val perfil = api.perfil(acceso)
        val bandeja = api.avisos(acceso, 0, mutable.value.soloSinLeer)
        val preferencias = runCatching { api.preferencias(acceso) }.getOrNull()
        val admin = AccesoAdmin(
            cursos = runCatching {
                val inventario = cursos.inventario(AmbitoNube.Empresa, acceso, 0, "")
                inventario.accesoEquipo || inventario.plataforma || inventario.pagina.items.isNotEmpty()
            }.getOrDefault(false),
            usuarios = runCatching { usuarios.acceso(acceso).let { it.empresa || it.plataforma } }.getOrDefault(false),
            informes = runCatching { empresas.misEmpresas(acceso).any { it.activa && it.rol == "company_admin" } }.getOrDefault(false),
        )
        mutable.update {
            it.copy(perfil = perfil, avisos = bandeja.avisos, sinLeer = bandeja.sinLeer, hayMas = bandeja.hayMas,
                preferencias = preferencias, admin = admin)
        }
    }

    fun guardarNombre(nombre: String) = ejecutar {
        check(nombre.isNotBlank() && nombre.trim().length <= 120) { "El nombre debe tener entre 1 y 120 caracteres." }
        val perfil = api.guardarNombre(token(), nombre)
        mutable.update { it.copy(perfil = perfil) }
        avisar("Nombre guardado.")
    }

    fun filtrarSinLeer(solo: Boolean) {
        mutable.update { it.copy(soloSinLeer = solo) }
        recargarAvisos()
    }

    fun recargarAvisos() = ejecutar {
        val bandeja = api.avisos(token(), 0, mutable.value.soloSinLeer)
        mutable.update { it.copy(avisos = bandeja.avisos, sinLeer = bandeja.sinLeer, hayMas = bandeja.hayMas) }
    }

    fun masAvisos() = ejecutar {
        val actual = mutable.value
        val bandeja = api.avisos(token(), actual.avisos.size, actual.soloSinLeer)
        mutable.update {
            it.copy(avisos = (it.avisos + bandeja.avisos).distinctBy(Aviso::id), sinLeer = bandeja.sinLeer, hayMas = bandeja.hayMas)
        }
    }

    fun marcarLeido(aviso: Aviso) = ejecutar {
        val leido = api.marcarLeido(token(), aviso.id)
        mutable.update { estado ->
            estado.copy(avisos = estado.avisos.map { if (it.id == leido.id) leido else it }
                .filter { !estado.soloSinLeer || !it.leido }, sinLeer = (estado.sinLeer - 1).coerceAtLeast(0))
        }
    }

    fun marcarTodos() = ejecutar {
        api.marcarTodos(token())
        val bandeja = api.avisos(token(), 0, mutable.value.soloSinLeer)
        mutable.update { it.copy(avisos = bandeja.avisos, sinLeer = bandeja.sinLeer, hayMas = bandeja.hayMas) }
    }

    fun guardarPreferencias(valor: PreferenciasAvisos) = ejecutar {
        val guardadas = api.guardarPreferencias(token(), valor)
        mutable.update { it.copy(preferencias = guardadas) }
        avisar("Preferencias guardadas.")
    }
}
