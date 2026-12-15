package com.example.nexora.ui

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.example.nexora.data.Adjunto
import com.example.nexora.data.AprendizajeNube
import com.example.nexora.data.CatalogoNube
import com.example.nexora.data.Certificado
import com.example.nexora.data.Canje
import com.example.nexora.data.CursoExtrasNube
import com.example.nexora.data.CursoNube
import com.example.nexora.data.Pedido
import com.example.nexora.data.FiltroCatalogo
import com.example.nexora.data.FormacionNubeApi
import com.example.nexora.data.LeccionNube
import com.example.nexora.data.MatriculaNube
import com.example.nexora.data.MediosNube
import com.example.nexora.data.PerfilNube
import com.example.nexora.data.TaxonomiaNube
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class EstadoFormacionNube(
    val cursos: List<CursoNube> = emptyList(),
    val matriculas: List<MatriculaNube> = emptyList(),
    val cargado: Boolean = false,
    val seleccionado: CursoNube? = null,
    val aprendizaje: AprendizajeNube? = null,
    val taxonomia: TaxonomiaNube = TaxonomiaNube(emptyList(), emptyList()),
    val filtro: FiltroCatalogo = FiltroCatalogo(),
    val busqueda: String = "",
    val hayMas: Boolean = false,
    val certificados: List<Certificado> = emptyList(),
    /** PDF de cada lección del curso abierto, por UUID de lección. */
    val pdfs: Map<String, List<Adjunto>> = emptyMap(),
    /** Pedido simulado abierto, pendiente de confirmar o cancelar. */
    val pedido: Pedido? = null,
) {
    /** La búsqueda filtra en el dispositivo lo ya cargado; categoría y tema filtran en Ktor. */
    val visibles: List<CursoNube>
        get() = busqueda.trim().lowercase().let { texto ->
            if (texto.isEmpty()) cursos
            else cursos.filter { texto in it.titulo.lowercase() || texto in it.empresa.lowercase() || texto in it.descripcion.lowercase() }
        }

    fun certificado(curso: String) = matriculas.find { it.cursoId == curso }?.let { m -> certificados.find { it.matriculaId == m.id } }
}

/** Catálogo, matrículas y progreso, siempre desde Supabase a través de Ktor. */
internal class FormacionNubeViewModel(app: Application) : ViewModelNube(app) {
    private val api = FormacionNubeApi(sesion.cliente)
    private val catalogo = CatalogoNube(sesion.cliente)
    private val perfil = PerfilNube(sesion.cliente)
    private val medios = MediosNube(sesion.cliente)
    private val extras = CursoExtrasNube(sesion.cliente)
    /** Clave de la compra en curso: un reintento devuelve el mismo pedido. */
    private var claveCompra: Pair<String, String>? = null
    private val mutable = MutableStateFlow(EstadoFormacionNube())
    val estado = mutable.asStateFlow()

    init {
        // Recarga matrículas al iniciar o cerrar sesión, también tras restaurarla al abrir la app.
        viewModelScope.launch {
            // Espera a restaurar la sesión guardada: así la primera carga ya incluye las matrículas.
            sesion.restaurandoSesion.first { !it }
            sesion.sesion.distinctUntilChangedBy { it?.usuarioId }.collect {
                mutable.update { estado -> estado.copy(matriculas = emptyList(), certificados = emptyList(), aprendizaje = null, pdfs = emptyMap()) }
                if (sesion.config.completa) cargar()
            }
        }
    }

    fun cargar() = ejecutar {
        val taxonomia = runCatching { catalogo.taxonomia() }.getOrDefault(mutable.value.taxonomia)
        val pagina = catalogo.pagina(mutable.value.filtro, 0)
        val acceso = sesion.token()
        val matriculas = acceso?.let { api.matriculas(it) }.orEmpty()
        val certificados = acceso?.let { perfil.certificados(it) }.orEmpty()
        mutable.update {
            it.copy(cursos = pagina.items, hayMas = pagina.hayMas, taxonomia = taxonomia,
                matriculas = matriculas, certificados = certificados, cargado = true)
        }
    }

    fun cargarMas() = ejecutar {
        val actual = mutable.value
        if (!actual.hayMas) return@ejecutar
        val pagina = catalogo.pagina(actual.filtro, actual.cursos.size)
        mutable.update { it.copy(cursos = (it.cursos + pagina.items).distinctBy(CursoNube::id), hayMas = pagina.hayMas) }
    }

    fun filtrar(filtro: FiltroCatalogo) {
        if (filtro == mutable.value.filtro) return
        mutable.update { it.copy(filtro = filtro) }
        ejecutar {
            val pagina = catalogo.pagina(filtro, 0)
            mutable.update { it.copy(cursos = pagina.items, hayMas = pagina.hayMas) }
        }
    }

    fun buscar(texto: String) = mutable.update { it.copy(busqueda = texto.take(80)) }

    fun emitirCertificado() = ejecutar {
        val curso = mutable.value.seleccionado ?: return@ejecutar
        val matricula = mutable.value.matriculas.find { it.cursoId == curso.id } ?: return@ejecutar
        val certificado = perfil.emitirCertificado(token(), matricula.id)
        mutable.update { it.copy(certificados = (listOf(certificado) + it.certificados).distinctBy(Certificado::id)) }
        avisar("Certificado ${certificado.numero} emitido.")
    }

    /** Abre un pedido simulado (sin pasarela de pago real) para un curso de pago. */
    fun comprar() = ejecutar {
        val curso = mutable.value.seleccionado ?: return@ejecutar
        val clave = claveCompra?.takeIf { it.first == curso.id }?.second
            ?: java.util.UUID.randomUUID().toString().also { claveCompra = curso.id to it }
        val pedido = extras.comprar(curso.id, clave, token())
        mutable.update { it.copy(pedido = pedido) }
    }

    fun confirmarPedido() = ejecutar {
        val pedido = mutable.value.pedido ?: return@ejecutar
        val acceso = token()
        val resultado = extras.confirmar(pedido.id, acceso)
        claveCompra = null
        mutable.update { it.copy(pedido = null) }
        if (!resultado.matriculado) {
            throw IllegalStateException("El pago simulado no se completó" + (resultado.pedido.fallo?.let { ": $it" } ?: "."))
        }
        refrescarMatricula(pedido.cursoId, acceso)
        avisar("Compra simulada confirmada: ya estás matriculado.")
    }

    fun cancelarPedido() = ejecutar {
        val pedido = mutable.value.pedido ?: return@ejecutar
        extras.cancelar(pedido.id, token())
        claveCompra = null
        mutable.update { it.copy(pedido = null) }
        avisar("Pedido cancelado.")
    }

    /** Canjea un código de invitación a un curso: matricula o abre un pedido simulado. */
    fun canjear(codigo: String) = ejecutar {
        check(codigo.isNotBlank() && codigo.length <= 200) { "Escribe el código de invitación." }
        val acceso = token()
        when (val canje = extras.canjear(codigo, acceso)) {
            Canje.Matriculado -> {
                val matriculas = api.matriculas(acceso)
                mutable.update { it.copy(matriculas = matriculas) }
                avisar("Código canjeado: ya estás matriculado.")
            }
            is Canje.PagoPendiente -> {
                mutable.update { it.copy(pedido = canje.pedido) }
                avisar("El código abre una compra simulada. Confírmala para matricularte.")
            }
        }
    }

    private suspend fun refrescarMatricula(curso: String, acceso: String) {
        val matriculas = api.matriculas(acceso)
        val actual = mutable.value.seleccionado
        val aprendizaje = if (actual?.id == curso) api.aprendizaje(acceso, curso) else null
        mutable.update { it.copy(matriculas = matriculas, aprendizaje = aprendizaje ?: it.aprendizaje) }
    }

    /** Pide a Ktor un enlace temporal al PDF; la UI lo abre con el visor del sistema. */
    suspend fun enlacePdf(media: String): String? = runCatching { medios.enlace(media, token()) }
        .onFailure { informar(it) }.getOrNull()

    fun abrir(curso: CursoNube) = ejecutar {
        mutable.update { it.copy(seleccionado = curso, aprendizaje = null) }
        val acceso = sesion.token()
        if (acceso != null && mutable.value.matriculas.any { it.cursoId == curso.id }) {
            val aprendizaje = api.aprendizaje(acceso, curso.id)
            mutable.update { it.copy(aprendizaje = aprendizaje) }
            cargarPdfs(acceso, aprendizaje)
        }
    }

    private suspend fun cargarPdfs(acceso: String, aprendizaje: AprendizajeNube) {
        // Los PDF son opcionales: si el almacenamiento no está configurado, el curso sigue disponible.
        val pdfs = medios.pdfsDeLecciones(aprendizaje.modulos.flatMap { it.lecciones }.map { it.id }, acceso)
            .filterValues { it.isNotEmpty() }
        mutable.update { it.copy(pdfs = pdfs) }
    }

    fun volver() {
        if (!operacion.value.ocupado) {
            mutable.update { it.copy(seleccionado = null, aprendizaje = null, pdfs = emptyMap()) }
            limpiarAvisos()
        }
    }

    fun matricular() = ejecutar {
        val curso = mutable.value.seleccionado ?: return@ejecutar
        val acceso = token()
        api.matricular(acceso, curso.id)
        val matriculas = api.matriculas(acceso)
        val aprendizaje = api.aprendizaje(acceso, curso.id)
        mutable.update { it.copy(matriculas = matriculas, aprendizaje = aprendizaje) }
    }

    /** Da de baja la matrícula del curso abierto y vuelve a la lista. */
    fun desmatricular() = ejecutar {
        val curso = mutable.value.seleccionado ?: return@ejecutar
        val acceso = token()
        api.desmatricular(acceso, curso.id)
        val matriculas = api.matriculas(acceso)
        mutable.update { it.copy(matriculas = matriculas, seleccionado = null, aprendizaje = null, pdfs = emptyMap()) }
        avisar("Te has dado de baja de «${curso.titulo}». Tu progreso no se conserva si vuelves a matricularte.")
    }

    fun completar(leccion: LeccionNube, respuestas: List<Int>? = null) = ejecutar {
        val curso = mutable.value.seleccionado ?: return@ejecutar
        val acceso = token()
        api.completar(acceso, curso.id, leccion.id, respuestas)
        val aprendizaje = api.aprendizaje(acceso, curso.id)
        mutable.update { it.copy(aprendizaje = aprendizaje) }
    }
}
