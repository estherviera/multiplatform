package com.example.nexora.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nexora.data.ApiNubeError
import com.example.nexora.data.AprendizajeNube
import com.example.nexora.data.CursoNube
import com.example.nexora.data.FormacionNubeApi
import com.example.nexora.data.GestionNube
import com.example.nexora.data.LeccionNube
import com.example.nexora.data.MatriculaNube
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONException
import java.io.IOException

internal enum class SeccionNube(val titulo: String) {
    Inicio("Inicio"), Grupos("Grupos"), MisCursos("Mis cursos"), Gestion("Gestión"),
}

internal data class EstadoFormacionNube(
    val seccion: SeccionNube = SeccionNube.Inicio,
    val cursos: List<CursoNube> = emptyList(),
    val matriculas: List<MatriculaNube> = emptyList(),
    val gestion: GestionNube? = null,
    val seleccionado: CursoNube? = null,
    val aprendizaje: AprendizajeNube? = null,
    val autenticado: Boolean = false,
    val cargando: Boolean = false,
    val error: String? = null,
)

internal class FormacionNubeViewModel : ViewModel() {
    private val api = FormacionNubeApi()
    private var token: String? = null
    private val mutable = MutableStateFlow(EstadoFormacionNube())
    val estado = mutable.asStateFlow()
    val configurada = api.configurada

    init {
        if (configurada) cargar(SeccionNube.Inicio)
    }

    fun cargar(seccion: SeccionNube) = ejecutar {
        mutable.update { it.copy(seccion = seccion, seleccionado = null, aprendizaje = null) }
        val sesion = token
        when (seccion) {
            SeccionNube.Inicio, SeccionNube.Grupos -> {
                val cursos = api.catalogo()
                val matriculas = sesion?.let { api.matriculas(it) }.orEmpty()
                mutable.update { it.copy(cursos = cursos, matriculas = matriculas) }
            }
            SeccionNube.MisCursos -> if (sesion != null) {
                val matriculas = api.matriculas(sesion)
                mutable.update { it.copy(matriculas = matriculas) }
            }
            SeccionNube.Gestion -> if (sesion != null) {
                val gestion = api.gestion(sesion)
                mutable.update { it.copy(gestion = gestion) }
            }
        }
    }

    fun entrar(email: String, password: String) = ejecutar {
        val sesion = api.entrar(email.trim(), password)
        token = sesion
        mutable.update { it.copy(autenticado = true) }
        val matriculas = api.matriculas(sesion)
        mutable.update { it.copy(matriculas = matriculas) }
        if (mutable.value.seccion == SeccionNube.Gestion) {
            val gestion = api.gestion(sesion)
            mutable.update { it.copy(gestion = gestion) }
        }
    }

    fun salir() = ejecutar {
        val sesion = token
        limpiarSesion()
        if (sesion != null) api.salir(sesion)
    }

    fun abrir(curso: CursoNube) = ejecutar {
        mutable.update { it.copy(seleccionado = curso, aprendizaje = null) }
        val sesion = token
        if (sesion != null && mutable.value.matriculas.any { it.cursoId == curso.id }) {
            val aprendizaje = api.aprendizaje(sesion, curso.id)
            mutable.update { it.copy(aprendizaje = aprendizaje) }
        }
    }

    fun volver() {
        if (!mutable.value.cargando) mutable.update { it.copy(seleccionado = null, aprendizaje = null, error = null) }
    }

    fun matricular() = ejecutar {
        val curso = mutable.value.seleccionado ?: return@ejecutar
        val sesion = token ?: return@ejecutar
        api.matricular(sesion, curso.id)
        val matriculas = api.matriculas(sesion)
        mutable.update { it.copy(matriculas = matriculas) }
        val aprendizaje = api.aprendizaje(sesion, curso.id)
        mutable.update { it.copy(aprendizaje = aprendizaje) }
    }

    fun completar(leccion: LeccionNube, respuestas: List<Int>? = null) = ejecutar {
        val curso = mutable.value.seleccionado ?: return@ejecutar
        val sesion = token ?: return@ejecutar
        api.completar(sesion, curso.id, leccion.id, respuestas)
        val aprendizaje = api.aprendizaje(sesion, curso.id)
        mutable.update { it.copy(aprendizaje = aprendizaje) }
    }

    private fun limpiarSesion() {
        token = null
        mutable.update { it.copy(autenticado = false, matriculas = emptyList(), aprendizaje = null, gestion = null) }
    }

    private fun ejecutar(accion: suspend () -> Unit) {
        if (mutable.value.cargando) return
        mutable.update { it.copy(cargando = true, error = null) }
        viewModelScope.launch {
            try {
                accion()
            } catch (error: ApiNubeError) {
                val mensaje = when (error.status) {
                    400 -> "La solicitud no es válida o las credenciales son incorrectas."
                    401 -> if (token != null) {
                        limpiarSesion()
                        "La sesión ha caducado. Vuelve a iniciar sesión."
                    } else "No se pudo iniciar o verificar la sesión."
                    403 -> "Tu cuenta no tiene acceso a esta operación."
                    404 -> "El contenido no está disponible."
                    409 -> "La operación no está disponible en el estado actual del curso."
                    429 -> "Hay demasiadas solicitudes. Inténtalo más tarde."
                    else -> "El servicio de formación no está disponible."
                }
                mutable.update { it.copy(error = mensaje) }
            } catch (_: IOException) {
                mutable.update { it.copy(error = "Error de conexión. Comprueba la red y vuelve a intentarlo.") }
            } catch (_: JSONException) {
                mutable.update { it.copy(error = "El servidor devolvió datos que la aplicación no reconoce.") }
            } catch (_: IllegalArgumentException) {
                mutable.update { it.copy(error = "El servidor devolvió un identificador o una configuración no válida.") }
            } finally {
                mutable.update { it.copy(cargando = false) }
            }
        }
    }
}
