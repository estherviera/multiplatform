package com.example.nexora.ui

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.example.nexora.data.ApiNubeError
import com.example.nexora.data.Conversacion
import com.example.nexora.data.CursoExtrasNube
import com.example.nexora.data.DenunciaComunidad
import com.example.nexora.data.EntradaMuro
import com.example.nexora.data.HiloComunidad
import com.example.nexora.data.MensajeTutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException

internal data class EstadoComunidad(
    val cursoId: String? = null,
    val cursoTitulo: String = "",
    val entradas: List<EntradaMuro> = emptyList(),
    val siguiente: String? = null,
    val hilo: HiloComunidad? = null,
    val moderador: Boolean = false,
    val denuncias: List<DenunciaComunidad> = emptyList(),
    val conversaciones: List<Conversacion> = emptyList(),
    val conversacion: Conversacion? = null,
    val mensajes: List<MensajeTutor> = emptyList(),
    val escribe: Boolean = false,
    val enDirecto: Boolean = false,
)

/** Comunidad de un curso y conversaciones con el tutor (alumno o formador). */
internal class ComunidadNubeViewModel(app: Application) : ViewModelNube(app) {
    private val api = CursoExtrasNube(sesion.cliente)
    private val mutable = MutableStateFlow(EstadoComunidad())
    val estado = mutable.asStateFlow()
    private var escucha: Job? = null

    fun abrirCurso(curso: String, titulo: String) {
        if (mutable.value.cursoId == curso) return
        cerrarConversacion()
        mutable.value = EstadoComunidad(cursoId = curso, cursoTitulo = titulo)
        recargar()
    }

    fun recargar() = enCurso { curso, acceso ->
        val pagina = api.comunidad(curso, null, acceso)
        // Solo los moderadores pueden listar denuncias; para el resto, Ktor responde 404.
        val denuncias = runCatching { api.denuncias(curso, acceso).filter { it.estado == "open" } }.getOrNull()
        mutable.update { it.copy(entradas = pagina.entradas, siguiente = pagina.siguiente, hilo = null,
            denuncias = denuncias.orEmpty(), moderador = denuncias != null) }
    }

    fun mas() = enCurso { curso, acceso ->
        val pagina = api.comunidad(curso, mutable.value.siguiente ?: return@enCurso, acceso)
        mutable.update { it.copy(entradas = (it.entradas + pagina.entradas).distinctBy(EntradaMuro::id), siguiente = pagina.siguiente) }
    }

    fun publicar(titulo: String, texto: String) = enCurso { curso, acceso ->
        check(titulo.isNotBlank() && texto.isNotBlank()) { "Escribe un título y el texto." }
        val nueva = api.publicar(curso, titulo, texto, acceso)
        mutable.update { it.copy(entradas = listOf(nueva) + it.entradas) }
        avisar("Publicado en la comunidad del curso.")
    }

    fun abrirHilo(entrada: EntradaMuro) = ejecutar {
        val hilo = api.hilo(entrada.id, token())
        mutable.update { it.copy(hilo = hilo, moderador = it.moderador || hilo.moderador) }
    }

    fun cerrarHilo() = mutable.update { it.copy(hilo = null) }

    fun comentar(texto: String) = ejecutar {
        val hilo = mutable.value.hilo ?: return@ejecutar
        check(texto.isNotBlank()) { "Escribe el comentario." }
        val acceso = token()
        api.comentar(hilo.entrada.id, texto, acceso)
        recargarHilo(hilo.entrada.id, acceso)
    }

    fun reaccionar(entrada: EntradaMuro, tipo: String) = ejecutar {
        val reacciones = api.reaccionar(entrada.id, tipo, tipo !in entrada.reacciones.mias, token())
        fun cambiar(e: EntradaMuro) = if (e.id == entrada.id) e.copy(reacciones = reacciones) else e
        mutable.update { estado ->
            estado.copy(entradas = estado.entradas.map(::cambiar), hilo = estado.hilo?.let { h ->
                h.copy(entrada = cambiar(h.entrada), comentarios = h.comentarios.map(::cambiar))
            })
        }
    }

    fun borrar(entrada: EntradaMuro) = ejecutar {
        val acceso = token()
        api.borrar(entrada.id, acceso)
        val hilo = mutable.value.hilo
        if (hilo != null && hilo.entrada.id != entrada.id) recargarHilo(hilo.entrada.id, acceso)
        else mutable.update { it.copy(hilo = null, entradas = it.entradas.filter { e -> e.id != entrada.id }) }
        avisar("Contenido borrado.")
    }

    fun denunciar(entrada: EntradaMuro, motivo: String, detalle: String?) = ejecutar {
        api.denunciar(entrada.id, motivo, detalle, token())
        avisar("Denuncia enviada a los formadores del curso.")
    }

    fun resolver(denuncia: DenunciaComunidad, retirar: Boolean) = enCurso { curso, acceso ->
        api.resolver(denuncia.id, retirar, acceso)
        val pagina = api.comunidad(curso, null, acceso)
        val denuncias = api.denuncias(curso, acceso).filter { it.estado == "open" }
        mutable.update { it.copy(entradas = pagina.entradas, siguiente = pagina.siguiente, denuncias = denuncias) }
        avisar(if (retirar) "Contenido retirado." else "Denuncia descartada.")
    }

    private suspend fun recargarHilo(id: String, acceso: String) {
        val hilo = api.hilo(id, acceso)
        mutable.update { estado -> estado.copy(hilo = hilo, entradas = estado.entradas.map { if (it.id == id) hilo.entrada else it }) }
    }

    // ── Tutor ──

    fun cargarConversaciones() = ejecutar {
        val lista = api.conversaciones(token())
        mutable.update { it.copy(conversaciones = lista) }
    }

    /** El alumno abre (o recupera) su conversación con el tutor principal del curso. */
    fun hablarConTutor() = enCurso { curso, acceso ->
        val id = api.abrirConversacion(curso, acceso)
        val lista = api.conversaciones(acceso)
        mutable.update { it.copy(conversaciones = lista) }
        lista.find { it.id == id }?.let { abrirConversacionCon(it, acceso) }
    }

    fun abrirConversacion(conversacion: Conversacion) = ejecutar { abrirConversacionCon(conversacion, token()) }

    private suspend fun abrirConversacionCon(conversacion: Conversacion, acceso: String) {
        val pagina = api.mensajes(conversacion.id, 0, acceso)
        mutable.update { it.copy(conversacion = conversacion, mensajes = pagina.mensajes, escribe = pagina.escribe) }
        marcarLeido(acceso)
        escuchar(conversacion.id)
    }

    fun cerrarConversacion() {
        escucha?.cancel()
        escucha = null
        mutable.update { it.copy(conversacion = null, mensajes = emptyList(), enDirecto = false) }
    }

    fun enviar(texto: String) = ejecutar {
        val conversacion = mutable.value.conversacion ?: return@ejecutar
        check(texto.isNotBlank() && texto.length <= 5000) { "Escribe un mensaje de hasta 5000 caracteres." }
        val enviado = api.enviar(conversacion.id, texto, token())
        agregar(listOf(enviado))
    }

    private fun agregar(nuevos: List<MensajeTutor>) = mutable.update { estado ->
        estado.copy(mensajes = (estado.mensajes + nuevos).distinctBy(MensajeTutor::seq).sortedBy(MensajeTutor::seq))
    }

    private suspend fun marcarLeido(acceso: String) {
        val conversacion = mutable.value.conversacion ?: return
        val ultimo = mutable.value.mensajes.maxOfOrNull { it.seq } ?: return
        runCatching { api.leido(conversacion.id, ultimo, acceso) }
    }

    /**
     * Mensajes en directo por SSE. Ktor cierra cada flujo a los pocos segundos; se reabre desde el
     * último `seq`. Ante un fallo de red se espera y se reintenta; un 401/404 detiene la escucha.
     */
    private fun escuchar(conversacion: String) {
        escucha?.cancel()
        escucha = viewModelScope.launch {
            var espera = 2_000L
            while (isActive && mutable.value.conversacion?.id == conversacion) {
                try {
                    val acceso = sesion.token() ?: break
                    mutable.update { it.copy(enDirecto = true) }
                    val desde = mutable.value.mensajes.maxOfOrNull { it.seq } ?: 0
                    api.escuchar(conversacion, desde, acceso) { mensaje -> agregar(listOf(mensaje)) }
                    marcarLeido(acceso)
                    espera = 2_000L
                } catch (error: CancellationException) {
                    throw error
                } catch (error: ApiNubeError) {
                    if (error.status == 401) sesion.invalidar()
                    break
                } catch (_: IOException) {
                    mutable.update { it.copy(enDirecto = false) }
                    delay(espera)
                    espera = (espera * 2).coerceAtMost(30_000L)
                }
            }
            mutable.update { it.copy(enDirecto = false) }
        }
    }

    private fun enCurso(bloque: suspend (String, String) -> Unit) = ejecutar {
        val curso = mutable.value.cursoId ?: return@ejecutar
        bloque(curso, token())
    }

    override fun onCleared() {
        escucha?.cancel()
        super.onCleared()
    }
}
