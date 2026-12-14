package com.example.nexora.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.nexora.data.ApiNubeError
import com.example.nexora.data.SesionNube
import com.example.nexora.data.mensajeNube
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONException
import java.io.IOException

/** Estado común de las operaciones remotas: carga, error, aviso y petición de MFA. */
internal data class Operacion(
    val ocupado: Boolean = false,
    val error: String? = null,
    val aviso: String? = null,
    val pideMfa: Boolean = false,
)

internal class SinSesion : IOException()

/**
 * Base de los ViewModels remotos. Toda la red ocurre fuera del hilo principal (ClienteNube usa
 * Dispatchers.IO). Un 401 de Ktor invalida la sesión: la cuenta pudo suspenderse o cerrar sesión.
 */
internal abstract class ViewModelNube(app: Application) : AndroidViewModel(app) {
    protected val sesion = SesionNube.get(app)
    private val operacionMutable = MutableStateFlow(Operacion())
    val operacion: StateFlow<Operacion> = operacionMutable.asStateFlow()
    private var ultima: (suspend () -> Unit)? = null

    protected suspend fun token(): String = sesion.token() ?: throw SinSesion()

    protected fun avisar(texto: String) = operacionMutable.update { it.copy(aviso = texto) }

    fun limpiarAvisos() = operacionMutable.update { it.copy(error = null, aviso = null) }

    fun cancelarMfa() = operacionMutable.update { it.copy(pideMfa = false) }

    /** Repite la última operación tras un error de red o después de verificar el MFA. */
    fun reintentar() {
        ultima?.let { ejecutar(it) }
    }

    protected fun ejecutar(accion: suspend () -> Unit) {
        if (operacionMutable.value.ocupado) return
        ultima = accion
        operacionMutable.update { it.copy(ocupado = true, error = null, aviso = null) }
        viewModelScope.launch {
            try {
                accion()
                operacionMutable.update { it.copy(pideMfa = false) }
            } catch (error: Exception) {
                informar(error)
            } finally {
                operacionMutable.update { it.copy(ocupado = false) }
            }
        }
    }

    /** Traduce un fallo remoto a un mensaje; vuelve a lanzar lo que no es un error esperado. */
    protected suspend fun informar(error: Throwable) {
        when (error) {
            is SinSesion -> fallo("Inicia sesión para continuar.")
            is ApiNubeError -> {
                if (error.status == 401) sesion.invalidar()
                if (error.requiereMfa) operacionMutable.update { it.copy(pideMfa = true) }
                fallo(mensajeNube(error))
            }
            is IOException -> fallo("No se pudo conectar con Nexora. Comprueba la red y pulsa Reintentar.")
            is JSONException -> fallo("El servidor devolvió datos que la aplicación no reconoce.")
            is IllegalStateException -> fallo(error.message ?: "La operación no se pudo completar.")
            is IllegalArgumentException -> fallo("El servidor devolvió un identificador no válido.")
            else -> throw error
        }
    }

    private fun fallo(texto: String) = operacionMutable.update { it.copy(error = texto) }
}
