package com.example.nexora.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import com.example.nexora.data.Adjunto
import com.example.nexora.data.CatalogoNube
import com.example.nexora.data.MediosNube
import com.example.nexora.data.RevisionAutor
import com.example.nexora.data.TIPO_PDF
import com.example.nexora.data.TaxonomiaNube
import com.example.nexora.data.validarPdf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.nexora.data.AmbitoNube
import com.example.nexora.data.Candidato
import com.example.nexora.data.Cuenta
import com.example.nexora.data.CursoAdmin
import com.example.nexora.data.CursoExtrasNube
import com.example.nexora.data.CursoLocal
import com.example.nexora.data.InvitacionCurso
import com.example.nexora.data.CursosAdminNube
import com.example.nexora.data.EmpresaPropia
import com.example.nexora.data.EmpresaSimple
import com.example.nexora.data.ElementoLocal
import com.example.nexora.data.EstadoMigracion
import com.example.nexora.data.Formador
import com.example.nexora.data.MigracionNube
import com.example.nexora.data.PersonaEmpresa
import com.example.nexora.data.RevisionEditable
import com.example.nexora.data.UsuariosAdminNube
import com.example.nexora.data.validarTemario
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class EstadoCursosAdmin(
    val ambito: AmbitoNube = AmbitoNube.Empresa,
    val plataforma: Boolean = false,
    val accesoEquipo: Boolean = false,
    val cursos: List<CursoAdmin> = emptyList(),
    val hayMas: Boolean = false,
    val cargado: Boolean = false,
    val empresas: List<EmpresaPropia> = emptyList(),
    val seleccionado: CursoAdmin? = null,
    val revision: RevisionEditable? = null,
    val formadores: List<Formador> = emptyList(),
    val taxonomia: TaxonomiaNube = TaxonomiaNube(emptyList(), emptyList()),
    /** Revisión publicada con los UUID de lección, para adjuntar PDF. */
    val revisionAutor: RevisionAutor? = null,
    val pdfs: Map<String, List<Adjunto>> = emptyMap(),
    /** Invitaciones emitidas en esta sesión; el código solo se muestra al crearlas. */
    val invitaciones: List<InvitacionCurso> = emptyList(),
)

/** Inventario y edición de cursos con los permisos que decide Ktor en cada acción. */
internal class CursosAdminViewModel(app: Application) : ViewModelNube(app) {
    private val api = CursosAdminNube(sesion.cliente)
    private val catalogo = CatalogoNube(sesion.cliente)
    private val medios = MediosNube(sesion.cliente)
    private val extras = CursoExtrasNube(sesion.cliente)
    private val mutable = MutableStateFlow(EstadoCursosAdmin())
    val estado = mutable.asStateFlow()
    private var busqueda = ""

    fun cargar(ambito: AmbitoNube = mutable.value.ambito, filtro: String = busqueda) = ejecutar {
        busqueda = filtro
        val acceso = token()
        val inventario = api.inventario(ambito, acceso, 0, filtro)
        val empresas = if (ambito == AmbitoNube.Empresa) api.empresas(acceso).filter { it.activa } else mutable.value.empresas
        val taxonomia = mutable.value.taxonomia.takeIf { it.categorias.isNotEmpty() || it.temas.isNotEmpty() }
            ?: runCatching { catalogo.taxonomia() }.getOrDefault(mutable.value.taxonomia)
        mutable.update {
            it.copy(
                ambito = ambito, cursos = inventario.pagina.items, hayMas = inventario.pagina.hayMas, cargado = true,
                plataforma = inventario.plataforma || it.plataforma, accesoEquipo = inventario.accesoEquipo,
                empresas = empresas, seleccionado = null, revision = null, taxonomia = taxonomia,
                revisionAutor = null, pdfs = emptyMap(),
            )
        }
    }

    fun mas() = ejecutar {
        val actual = mutable.value
        val pagina = api.inventario(actual.ambito, token(), actual.cursos.size, busqueda).pagina
        mutable.update { it.copy(cursos = it.cursos + pagina.items, hayMas = pagina.hayMas) }
    }

    fun crear(empresa: String, titulo: String) = ejecutar {
        val acceso = token()
        val id = api.crear(empresa, titulo.trim(), acceso)
        val inventario = api.inventario(AmbitoNube.Empresa, acceso, 0, "")
        mutable.update { it.copy(ambito = AmbitoNube.Empresa, cursos = inventario.pagina.items, hayMas = inventario.pagina.hayMas) }
        inventario.pagina.items.find { it.id == id }?.let { abrirCon(it, acceso) }
        avisar("Borrador creado. Añade el temario y publícalo cuando esté listo.")
    }

    fun abrir(curso: CursoAdmin) = ejecutar { abrirCon(curso, token()) }

    private suspend fun abrirCon(curso: CursoAdmin, acceso: String) {
        val ambito = mutable.value.ambito
        val revision = api.revision(ambito, curso, acceso)
        val formadores = if (ambito == AmbitoNube.Empresa && curso.acciones.asignarFormadores) {
            api.formadores(curso.empresaId, acceso)
        } else emptyList()
        // Los PDF se adjuntan a la revisión publicada; solo quien publica revisiones puede subirlos.
        val autor = if (ambito == AmbitoNube.Empresa && revision != null && curso.acciones.publicarRevision) {
            runCatching { medios.revisionAutor(curso.empresaId, curso.id, acceso) }.getOrNull()
        } else null
        val pdfs = autor?.modulos.orEmpty().flatMap { it.lecciones }.associate { leccion ->
            leccion.id to runCatching { medios.pdfs(leccion.id, acceso) }.getOrDefault(emptyList())
        }
        mutable.update { it.copy(seleccionado = curso, revision = revision, formadores = formadores, revisionAutor = autor, pdfs = pdfs) }
    }

    fun invitarACurso(modo: String, usos: Int, horas: Int) = ejecutar {
        val curso = mutable.value.seleccionado ?: return@ejecutar
        check(usos in 1..1000) { "Los usos deben estar entre 1 y 1000." }
        check(horas in 1..8760) { "La validez debe estar entre 1 hora y 1 año." }
        val invitacion = extras.invitarACurso(curso.id, modo, usos, horas, token())
        mutable.update { it.copy(invitaciones = listOf(invitacion) + it.invitaciones) }
        avisar("Código creado. Cópialo ahora: no se volverá a mostrar.")
    }

    fun revocarInvitacion(invitacion: InvitacionCurso) = ejecutar {
        val revocada = extras.revocar(invitacion.id, token())
        mutable.update { estado ->
            estado.copy(invitaciones = estado.invitaciones.map { if (it.id == revocada.id) revocada.copy(codigo = null) else it })
        }
        avisar("Invitación revocada.")
    }

    fun clasificar(categoria: String?, temas: List<String>) = accion("Clasificación guardada.") { curso, acceso ->
        api.clasificar(mutable.value.ambito, curso, categoria, temas, acceso)
    }

    /**
     * Sube un PDF elegido con el selector del sistema. Se comprueba tipo y tamaño antes de enviar
     * y el archivo viaja en streaming; Ktor vuelve a validarlo y lo analiza antes de guardarlo.
     */
    fun subirPdf(leccion: String, uri: Uri) = ejecutar {
        val acceso = token()
        val resolver = getApplication<Application>().contentResolver
        check(resolver.getType(uri) == TIPO_PDF) { "Selecciona un archivo PDF." }
        val tamano = withContext(Dispatchers.IO) {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        } ?: throw IllegalStateException("No se pudo leer el tamaño del archivo.")
        validarPdf(tamano)?.let { throw IllegalStateException(it) }
        try {
            withContext(Dispatchers.IO) {
                resolver.openInputStream(uri)?.use { entrada -> medios.subirPdf(leccion, tamano, entrada, acceso) }
            } ?: throw IllegalStateException("No se pudo abrir el archivo.")
        } catch (error: java.io.IOException) {
            throw IllegalStateException("Se interrumpió la conexión. Actualiza el curso para comprobar si se guardó el PDF antes de repetir la subida.", error)
        }
        val pdfs = medios.pdfs(leccion, acceso)
        mutable.update { it.copy(pdfs = it.pdfs + (leccion to pdfs)) }
        avisar("PDF adjuntado a la lección.")
    }

    fun volver() {
        if (!operacion.value.ocupado) {
            mutable.update { it.copy(seleccionado = null, revision = null, revisionAutor = null, pdfs = emptyMap(), invitaciones = emptyList()) }
            limpiarAvisos()
        }
    }

    fun renombrar(titulo: String) = accion("Título guardado.") { curso, acceso ->
        api.renombrar(mutable.value.ambito, curso, titulo.trim(), acceso)
    }

    fun publicarTemario(temario: RevisionEditable) {
        validarTemario(temario)?.let { mensaje -> ejecutar { throw IllegalStateException(mensaje) }; return }
        accion("Revisión del temario guardada.") { curso, acceso ->
            api.publicarRevision(mutable.value.ambito, curso, temario, acceso)
        }
    }

    fun publicar(visibilidad: String, precio: Long, moneda: String, alPublicar: () -> Unit) = accion("Curso publicado.") { curso, acceso ->
        api.publicar(mutable.value.ambito, curso, visibilidad, precio, moneda, acceso)
        alPublicar()
    }

    fun archivar() = accion("Curso archivado.") { curso, acceso -> api.archivar(mutable.value.ambito, curso, acceso) }
    fun asignar(formador: String) = accion("Formador asignado.") { curso, acceso -> api.asignar(curso, formador, acceso) }
    fun quitar(formador: String) = accion("Formador retirado.") { curso, acceso -> api.quitar(curso, formador, acceso) }
    fun principal(formador: String) = accion("Formador principal actualizado.") { curso, acceso -> api.principal(curso, formador, acceso) }

    /** Ejecuta la acción y relee el curso: el servidor decide el nuevo estado y las acciones posibles. */
    private fun accion(exito: String, bloque: suspend (CursoAdmin, String) -> Unit) {
        val curso = mutable.value.seleccionado ?: return
        var aplicado = false
        ejecutar {
            val acceso = token()
            if (!aplicado) {
                bloque(curso, acceso)
                aplicado = true
            }
            avisar(exito)
            val inventario = api.inventario(mutable.value.ambito, acceso, 0, busqueda)
            mutable.update { it.copy(cursos = inventario.pagina.items, hayMas = inventario.pagina.hayMas) }
            abrirCon(inventario.pagina.items.find { it.id == curso.id } ?: curso, acceso)
        }
    }
}

internal data class EstadoUsuariosAdmin(
    val empresa: Boolean = false,
    val plataforma: Boolean = false,
    val global: Boolean = false,
    val cargado: Boolean = false,
    val empresas: List<EmpresaSimple> = emptyList(),
    val empresaActual: EmpresaSimple? = null,
    val invitaciones: Boolean = false,
    val personas: List<PersonaEmpresa> = emptyList(),
    val hayMas: Boolean = false,
    val cuentas: List<Cuenta> = emptyList(),
    val cuentasHayMas: Boolean = false,
    val cuenta: Cuenta? = null,
    /** Resultado de buscar una cuenta por correo exacto; [candidatoBuscado] distingue "sin cuenta" de "sin buscar". */
    val candidato: Candidato? = null,
    val candidatoBuscado: String? = null,
)

/** Miembros, invitaciones y, con MFA, el directorio global de cuentas. */
internal class UsuariosAdminViewModel(app: Application) : ViewModelNube(app) {
    private val api = UsuariosAdminNube(sesion.cliente)
    private val mutable = MutableStateFlow(EstadoUsuariosAdmin())
    val estado = mutable.asStateFlow()
    private var busqueda = ""

    fun cargar() = ejecutar {
        val acceso = token()
        val permisos = api.acceso(acceso)
        val empresas = if (permisos.empresa) api.empresasGestionables(acceso) else emptyList()
        mutable.update {
            EstadoUsuariosAdmin(permisos.empresa, permisos.plataforma, false, true, empresas)
        }
        empresas.singleOrNull()?.let { listarCon(it, false, false, acceso) }
    }

    /** Ámbito global: requiere aal2; Ktor responde mfa_required y la UI pide el código. */
    fun modoGlobal(activo: Boolean) = ejecutar {
        if (!activo) {
            val acceso = token()
            val empresas = api.empresasGestionables(acceso)
            mutable.update { it.copy(global = false, empresas = empresas, empresaActual = null, personas = emptyList(), cuenta = null) }
            return@ejecutar
        }
        val acceso = token()
        val empresas = api.empresasPlataforma(acceso, 0).items
        val cuentas = api.cuentas("", acceso, 0)
        mutable.update {
            it.copy(global = true, empresas = empresas, empresaActual = null, personas = emptyList(),
                cuentas = cuentas.items, cuentasHayMas = cuentas.hayMas, cuenta = null)
        }
    }

    fun empresa(empresa: EmpresaSimple, invitaciones: Boolean) = ejecutar {
        listarCon(empresa, mutable.value.global, invitaciones, token())
    }

    fun masPersonas() = ejecutar {
        val actual = mutable.value
        val empresa = actual.empresaActual ?: return@ejecutar
        val pagina = api.personas(empresa.id, actual.global, actual.invitaciones, token(), actual.personas.size)
        mutable.update { it.copy(personas = it.personas + pagina.items, hayMas = pagina.hayMas) }
    }

    private suspend fun listarCon(empresa: EmpresaSimple, global: Boolean, invitaciones: Boolean, acceso: String) {
        val pagina = api.personas(empresa.id, global, invitaciones, acceso, 0)
        mutable.update {
            it.copy(empresaActual = empresa, invitaciones = invitaciones, personas = pagina.items, hayMas = pagina.hayMas, cuenta = null,
                candidato = it.candidato.takeIf { _ -> it.empresaActual?.id == empresa.id },
                candidatoBuscado = it.candidatoBuscado.takeIf { _ -> it.empresaActual?.id == empresa.id })
        }
    }

    fun buscarCandidato(email: String) = enEmpresa { empresa, acceso ->
        val correo = email.trim().lowercase()
        check(correo.contains('@') && correo.length <= 320) { "Escribe el correo completo de la cuenta." }
        val candidato = api.candidato(empresa.id, correo, acceso)
        mutable.update { it.copy(candidato = candidato, candidatoBuscado = correo) }
    }

    /**
     * Invita a la cuenta elegida por su UUID de Supabase Auth. Solo esa cuenta podrá aceptarla
     * desde Perfil; repetir la invitación no la duplica.
     */
    fun invitarCandidato(rol: String) = enEmpresa { empresa, acceso ->
        val candidato = mutable.value.candidato ?: return@enEmpresa
        check(!candidato.miembro) { "${candidato.email} ya es miembro de ${empresa.nombre}." }
        api.invitarCuenta(empresa.id, candidato.id, rol, acceso)
        mutable.update { it.copy(candidato = null, candidatoBuscado = null) }
        listarCon(empresa, false, true, acceso)
        avisar("Invitación creada para ${candidato.email}. La verá en Perfil al iniciar sesión.")
    }

    fun limpiarCandidato() = mutable.update { it.copy(candidato = null, candidatoBuscado = null) }

    /** Clave de idempotencia del alta en curso: un reintento tras un corte no crea otra empresa. */
    private var claveAlta: String? = null

    fun crearEmpresa(slug: String, nombre: String, admin: Cuenta) = ejecutar {
        check(Regex("[a-z0-9]+(-[a-z0-9]+)*").matches(slug) && slug.length in 2..63) {
            "El identificador usa minúsculas, números y guiones simples (2-63 caracteres)."
        }
        check(nombre.isNotBlank() && nombre.trim().length <= 120) { "El nombre debe tener entre 1 y 120 caracteres." }
        val clave = claveAlta ?: java.util.UUID.randomUUID().toString().also { claveAlta = it }
        val acceso = token()
        val creada = api.crearEmpresa(slug, nombre, admin.id, clave, acceso)
        claveAlta = null
        val empresas = api.empresasPlataforma(acceso, 0).items
        mutable.update { it.copy(empresas = empresas) }
        avisar(if (creada.repetida) "La empresa ${creada.nombre} ya estaba creada." else "Empresa ${creada.nombre} creada con ${admin.email} como organizador.")
    }

    /** Un formulario nuevo de alta lleva una clave nueva. */
    fun nuevaAlta() { claveAlta = null }

    fun revocar(persona: PersonaEmpresa) = enEmpresa { empresa, acceso ->
        api.revocar(empresa.id, mutable.value.global, persona.id, acceso)
        listarCon(empresa, mutable.value.global, true, acceso)
        avisar("Invitación revocada.")
    }

    fun membresia(persona: PersonaEmpresa, accion: String, rol: String? = null) = enEmpresa { empresa, acceso ->
        api.membresia(empresa.id, persona.usuarioId, accion, rol, acceso)
        listarCon(empresa, mutable.value.global, false, acceso)
        avisar(when (accion) { "role" -> "Rol actualizado."; "suspend" -> "Membresía suspendida."; else -> "Membresía reactivada." })
    }

    fun buscarCuentas(texto: String) = ejecutar {
        busqueda = texto
        val pagina = api.cuentas(texto, token(), 0)
        mutable.update { it.copy(cuentas = pagina.items, cuentasHayMas = pagina.hayMas, cuenta = null) }
    }

    fun masCuentas() = ejecutar {
        val pagina = api.cuentas(busqueda, token(), mutable.value.cuentas.size)
        mutable.update { it.copy(cuentas = it.cuentas + pagina.items, cuentasHayMas = pagina.hayMas) }
    }

    fun abrirCuenta(cuenta: Cuenta?) = ejecutar {
        mutable.update { it.copy(cuenta = cuenta?.let { c -> api.cuenta(c.id, token()) }) }
    }

    fun accionCuenta(accion: String) = ejecutar {
        val cuenta = mutable.value.cuenta ?: return@ejecutar
        val acceso = token()
        api.accionCuenta(cuenta.id, accion, acceso)
        val actualizada = api.cuenta(cuenta.id, acceso)
        mutable.update { estado ->
            estado.copy(cuenta = actualizada, cuentas = estado.cuentas.map { if (it.id == actualizada.id) actualizada else it })
        }
        avisar(when (accion) {
            "suspend" -> "Cuenta suspendida y sesiones revocadas."
            else -> "Cuenta reactivada."
        })
    }

    private fun enEmpresa(bloque: suspend (EmpresaSimple, String) -> Unit) = ejecutar {
        val empresa = mutable.value.empresaActual ?: return@ejecutar
        bloque(empresa, token())
    }
}

/** Sube a Supabase lo creado en Room en este dispositivo e invita a sus cuentas locales. */
internal class MigracionViewModel(app: Application) : ViewModelNube(app) {
    private val migracion = MigracionNube(app, sesion)
    private val cursos = CursosAdminNube(sesion.cliente)
    private val mutableEstado = MutableStateFlow<EstadoMigracion?>(null)
    private val mutableEmpresas = MutableStateFlow<List<EmpresaPropia>>(emptyList())
    val estado = mutableEstado.asStateFlow()
    val empresas = mutableEmpresas.asStateFlow()

    fun cargar() = ejecutar {
        val acceso = token()
        mutableEstado.value = migracion.estado()
        mutableEmpresas.value = cursos.empresas(acceso).filter { it.activa }
    }

    fun subirCurso(curso: CursoLocal, empresa: EmpresaPropia) = ejecutar {
        if (empresa.rol != "trainer" && empresa.rol != "company_admin") {
            throw IllegalStateException("Para crear cursos necesitas el rol de formador u organizador en ${empresa.nombre}.")
        }
        migracion.subirCurso(curso, empresa.id, token())
        mutableEstado.value = migracion.estado()
        avisar("«${curso.titulo}» subido a ${empresa.nombre} como borrador con su temario.")
    }

    /** Publicaciones, vídeos y enlaces locales. Los miembros activos publican; los vídeos y recursos piden formador u organizador. */
    fun subirElemento(elemento: ElementoLocal, empresa: EmpresaPropia) = ejecutar {
        val (tipo, id) = elemento.clave.split('_').let { it[0] to it[1].toInt() }
        if (tipo != "publicacion" && empresa.rol != "trainer" && empresa.rol != "company_admin") {
            throw IllegalStateException("Para subir vídeos y recursos necesitas el rol de formador u organizador en ${empresa.nombre}.")
        }
        when (tipo) {
            "publicacion" -> migracion.subirPublicacion(id, empresa.id, token())
            "video" -> migracion.subirVideo(id, empresa.id, token())
            else -> migracion.subirRecurso(id, empresa.id, token())
        }
        mutableEstado.value = migracion.estado()
        avisar("«${elemento.titulo}» subido a ${empresa.nombre}.")
    }

    fun invitar(email: String, empresa: EmpresaPropia) = ejecutar {
        if (empresa.rol != "company_admin") {
            throw IllegalStateException("Para invitar necesitas el rol de organizador en ${empresa.nombre}.")
        }
        migracion.invitarUsuario(email, empresa.id, token())
        mutableEstado.value = migracion.estado()
        avisar("Invitación creada para $email. La verá en Perfil al iniciar sesión.")
    }
}
