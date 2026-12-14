package com.example.nexora.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.viewModelScope
import com.example.nexora.data.DenunciaMuro
import com.example.nexora.data.EmpresaDirectorio
import com.example.nexora.data.EmpresasNube
import com.example.nexora.data.EntradaMuro
import com.example.nexora.data.HiloMuro
import com.example.nexora.data.MiEmpresa
import com.example.nexora.data.RecursoEmpresa
import com.example.nexora.data.TIPO_MP4
import com.example.nexora.data.VideoEmpresa
import com.example.nexora.data.tiposRecurso
import com.example.nexora.data.validarVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

internal enum class SeccionEmpresa(val titulo: String) { Muro("Muro"), Videos("Vídeos"), Recursos("Recursos"), Cursos("Cursos") }

/** Subida de vídeo pendiente: se reintenta con la misma clave para no duplicar el registro. */
internal data class SubidaPendiente(val clave: String, val uri: Uri, val titulo: String, val descripcion: String?)

internal data class EstadoEmpresas(
    val directorio: List<EmpresaDirectorio> = emptyList(),
    val hayMas: Boolean = false,
    val cargado: Boolean = false,
    val mias: List<MiEmpresa> = emptyList(),
    val seleccionada: EmpresaDirectorio? = null,
    val seccion: SeccionEmpresa = SeccionEmpresa.Muro,
    val muro: List<EntradaMuro> = emptyList(),
    val siguiente: String? = null,
    val moderador: Boolean = false,
    val hilo: HiloMuro? = null,
    val denuncias: List<DenunciaMuro> = emptyList(),
    val videos: List<VideoEmpresa> = emptyList(),
    val recursos: List<RecursoEmpresa> = emptyList(),
    val reproduciendo: Pair<VideoEmpresa, String>? = null,
    val subida: SubidaPendiente? = null,
) {
    val membresia: MiEmpresa? get() = seleccionada?.let { e -> mias.find { it.id == e.id && it.activa } }
    /** Organizadores y formadores publican vídeos y recursos; Ktor lo vuelve a comprobar. */
    val gestiona: Boolean get() = membresia?.rol in setOf("company_admin", "trainer")
}

/** Directorio de empresas y, para sus miembros, muro, vídeos y recursos guardados en Supabase. */
internal class EmpresasNubeViewModel(app: Application) : ViewModelNube(app) {
    private val api = EmpresasNube(sesion.cliente)
    private val mutable = MutableStateFlow(EstadoEmpresas())
    val estado = mutable.asStateFlow()

    init {
        viewModelScope.launch {
            sesion.restaurandoSesion.first { !it }
            sesion.sesion.distinctUntilChangedBy { it?.usuarioId }.collect {
                mutable.update { estado -> EstadoEmpresas(directorio = estado.directorio, hayMas = estado.hayMas) }
                if (sesion.config.completa) cargar()
            }
        }
    }

    fun cargar() = ejecutar {
        val pagina = api.directorio(0)
        val mias = sesion.token()?.let { api.misEmpresas(it) }.orEmpty()
        mutable.update { it.copy(directorio = pagina.items, hayMas = pagina.hayMas, mias = mias, cargado = true) }
    }

    fun mas() = ejecutar {
        val pagina = api.directorio(mutable.value.directorio.size)
        mutable.update { it.copy(directorio = (it.directorio + pagina.items).distinctBy(EmpresaDirectorio::id), hayMas = pagina.hayMas) }
    }

    fun abrir(empresa: EmpresaDirectorio) {
        mutable.update { it.copy(seleccionada = empresa, seccion = SeccionEmpresa.Muro, muro = emptyList(), hilo = null,
            videos = emptyList(), recursos = emptyList(), denuncias = emptyList(), siguiente = null, reproduciendo = null) }
        if (mutable.value.membresia != null) seccion(SeccionEmpresa.Muro) else mutable.update { it.copy(seccion = SeccionEmpresa.Cursos) }
    }

    fun volver() {
        if (operacion.value.ocupado) return
        mutable.update {
            when {
                it.reproduciendo != null -> it.copy(reproduciendo = null)
                it.hilo != null -> it.copy(hilo = null)
                else -> it.copy(seleccionada = null)
            }
        }
        limpiarAvisos()
    }

    fun seccion(seccion: SeccionEmpresa) {
        mutable.update { it.copy(seccion = seccion, hilo = null) }
        val empresa = mutable.value.seleccionada ?: return
        if (mutable.value.membresia == null || seccion == SeccionEmpresa.Cursos) return
        ejecutar {
            val acceso = token()
            when (seccion) {
                SeccionEmpresa.Muro -> {
                    val pagina = api.muro(empresa.id, null, acceso)
                    val denuncias = if (pagina.moderador) api.denuncias(empresa.id, acceso).filter { it.estado == "open" } else emptyList()
                    mutable.update { it.copy(muro = pagina.entradas, siguiente = pagina.siguiente, moderador = pagina.moderador, denuncias = denuncias) }
                }
                SeccionEmpresa.Videos -> {
                    val videos = api.videos(empresa.id, acceso)
                    mutable.update { it.copy(videos = videos) }
                }
                SeccionEmpresa.Recursos -> {
                    val recursos = api.recursos(empresa.id, acceso)
                    mutable.update { it.copy(recursos = recursos) }
                }
                SeccionEmpresa.Cursos -> Unit
            }
        }
    }

    // ── Muro ──

    fun masMuro() = enEmpresa { empresa, acceso ->
        val pagina = api.muro(empresa.id, mutable.value.siguiente ?: return@enEmpresa, acceso)
        mutable.update { it.copy(muro = (it.muro + pagina.entradas).distinctBy(EntradaMuro::id), siguiente = pagina.siguiente) }
    }

    fun publicar(titulo: String, texto: String, enlace: String) = enEmpresa { empresa, acceso ->
        check(texto.isNotBlank()) { "Escribe el texto de la publicación." }
        val enlaces = enlace.trim().takeIf(String::isNotEmpty)?.let {
            check(com.example.nexora.data.enlaceHttps(it)) { "El enlace debe usar HTTPS." }
            listOf(it)
        }.orEmpty()
        val nueva = api.publicar(empresa.id, titulo, texto, enlaces, acceso)
        mutable.update { it.copy(muro = listOf(nueva) + it.muro) }
        avisar("Publicado en el muro.")
    }

    fun abrirHilo(entrada: EntradaMuro) = ejecutar {
        val hilo = api.hilo(entrada.id, token())
        mutable.update { it.copy(hilo = hilo) }
    }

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
            estado.copy(muro = estado.muro.map(::cambiar), hilo = estado.hilo?.let { h ->
                h.copy(entrada = cambiar(h.entrada), comentarios = h.comentarios.map(::cambiar))
            })
        }
    }

    fun borrar(entrada: EntradaMuro) = ejecutar {
        val acceso = token()
        api.borrar(entrada.id, acceso)
        val hilo = mutable.value.hilo
        if (hilo != null && hilo.entrada.id != entrada.id) recargarHilo(hilo.entrada.id, acceso)
        else mutable.update { it.copy(hilo = null, muro = it.muro.filter { e -> e.id != entrada.id }) }
        avisar("Contenido borrado.")
    }

    fun denunciar(entrada: EntradaMuro, motivo: String, detalle: String?) = ejecutar {
        api.denunciar(entrada.id, motivo, detalle, token())
        avisar("Denuncia enviada a los organizadores.")
    }

    fun resolver(denuncia: DenunciaMuro, retirar: Boolean) = enEmpresa { empresa, acceso ->
        api.resolver(denuncia.id, retirar, acceso)
        val pagina = api.muro(empresa.id, null, acceso)
        val denuncias = api.denuncias(empresa.id, acceso).filter { it.estado == "open" }
        mutable.update { it.copy(muro = pagina.entradas, siguiente = pagina.siguiente, denuncias = denuncias) }
        avisar(if (retirar) "Contenido retirado." else "Denuncia descartada.")
    }

    private suspend fun recargarHilo(id: String, acceso: String) {
        val hilo = api.hilo(id, acceso)
        mutable.update { estado ->
            estado.copy(hilo = hilo, muro = estado.muro.map { if (it.id == id) hilo.entrada else it })
        }
    }

    // ── Vídeos ──

    /** Prepara una subida nueva con una clave nueva. */
    fun subirVideo(uri: Uri, titulo: String, descripcion: String) {
        val subida = SubidaPendiente(UUID.randomUUID().toString(), uri, titulo.trim(), descripcion.trim().ifEmpty { null })
        mutable.update { it.copy(subida = subida) }
        reintentarSubida()
    }

    /** Repite la subida pendiente con la misma clave: Ktor no duplica el vídeo. */
    fun reintentarSubida() = enEmpresa { empresa, acceso ->
        val subida = mutable.value.subida ?: return@enEmpresa
        check(subida.titulo.isNotEmpty() && subida.titulo.length <= 200) { "El título debe tener entre 1 y 200 caracteres." }
        val (tipo, tamano) = archivo(subida.uri)
        check(tipo == TIPO_MP4) { "Selecciona un vídeo MP4." }
        validarVideo(tamano)?.let { throw IllegalStateException(it) }
        val resolver = getApplication<Application>().contentResolver
        try {
            withContext(Dispatchers.IO) {
                resolver.openInputStream(subida.uri)?.use { entrada ->
                    api.subirVideo(empresa.id, subida.clave, subida.titulo, subida.descripcion, tamano, entrada, acceso)
                }
            } ?: throw IllegalStateException("No se pudo abrir el vídeo.")
        } catch (error: IOException) {
            throw IllegalStateException("Se interrumpió la subida. Pulsa «Reintentar subida»: se usará la misma clave y no se duplicará.", error)
        }
        val videos = api.videos(empresa.id, acceso)
        mutable.update { it.copy(videos = videos, subida = null) }
        avisar("Vídeo publicado.")
    }

    fun descartarSubida() = mutable.update { it.copy(subida = null) }

    fun reproducir(video: VideoEmpresa) = enEmpresa { empresa, acceso ->
        val url = api.reproduccion(empresa.id, video.id, acceso)
        mutable.update { it.copy(reproduciendo = video to url) }
    }

    fun borrarVideo(video: VideoEmpresa) = enEmpresa { empresa, acceso ->
        api.borrarVideo(empresa.id, video.id, acceso)
        mutable.update { it.copy(videos = it.videos.filter { v -> v.id != video.id }, reproduciendo = null) }
        avisar("Vídeo borrado.")
    }

    // ── Recursos ──

    fun crearEnlace(titulo: String, url: String) = enEmpresa { empresa, acceso ->
        check(titulo.isNotBlank()) { "Escribe un título." }
        api.crearEnlace(empresa.id, titulo, url, acceso)
        val recursos = api.recursos(empresa.id, acceso)
        mutable.update { it.copy(recursos = recursos) }
        avisar("Enlace añadido.")
    }

    fun subirRecurso(titulo: String, uri: Uri) = enEmpresa { empresa, acceso ->
        check(titulo.isNotBlank()) { "Escribe un título." }
        val (tipo, tamano) = archivo(uri)
        check(tipo in tiposRecurso) { "Solo se admiten PDF, PNG o JPEG." }
        val resolver = getApplication<Application>().contentResolver
        try {
            withContext(Dispatchers.IO) {
                resolver.openInputStream(uri)?.use { api.subirRecurso(empresa.id, titulo, tipo!!, tamano, it, acceso) }
            } ?: throw IllegalStateException("No se pudo abrir el archivo.")
        } catch (error: IOException) {
            throw IllegalStateException("Se interrumpió la subida. Actualiza la lista antes de repetirla.", error)
        }
        val recursos = api.recursos(empresa.id, acceso)
        mutable.update { it.copy(recursos = recursos) }
        avisar("Recurso añadido.")
    }

    suspend fun abrirRecurso(recurso: RecursoEmpresa): String? {
        val empresa = mutable.value.seleccionada ?: return null
        return runCatching { api.abrirRecurso(empresa.id, recurso.id, token()) }.onFailure { informar(it) }.getOrNull()
    }

    fun borrarRecurso(recurso: RecursoEmpresa) = enEmpresa { empresa, acceso ->
        api.borrarRecurso(empresa.id, recurso.id, acceso)
        mutable.update { it.copy(recursos = it.recursos.filter { r -> r.id != recurso.id }) }
        avisar("Recurso borrado.")
    }

    private suspend fun archivo(uri: Uri): Pair<String?, Long> = withContext(Dispatchers.IO) {
        val resolver = getApplication<Application>().contentResolver
        val tamano = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        } ?: throw IllegalStateException("No se pudo leer el tamaño del archivo.")
        resolver.getType(uri) to tamano
    }

    private fun enEmpresa(bloque: suspend (EmpresaDirectorio, String) -> Unit) = ejecutar {
        val empresa = mutable.value.seleccionada ?: return@ejecutar
        bloque(empresa, token())
    }
}
