package com.example.nexora.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.UUID

/** Último id de la semilla de Room. Esos seis cursos ya se importaron con importAndroidCatalog. */
internal const val ULTIMO_CURSO_SEMILLA = 6

internal data class CursoLocal(val id: Int, val titulo: String, val descripcion: String, val modulos: List<ModuloFormacion>)
/** Títulos de las publicaciones de ejemplo de la semilla de Room: no se migran. */
private val PUBLICACIONES_SEMILLA = setOf("¡Bienvenidos a Pixel Academy!", "Reto de programación de la semana", "Nuevo recurso disponible")

/** Contenido local que no es un curso. [motivo] explica por qué no se puede subir; null si se puede. */
internal data class ElementoLocal(val clave: String, val titulo: String, val detalle: String, val motivo: String?)

internal data class EstadoMigracion(
    val cursos: List<CursoLocal>, val usuarios: List<String>, val migrados: Map<Int, String>, val invitados: Set<String>,
    val publicaciones: List<ElementoLocal> = emptyList(),
    val videos: List<ElementoLocal> = emptyList(),
    val recursos: List<ElementoLocal> = emptyList(),
    /** Claves de publicaciones, vídeos y recursos ya subidos a este proyecto. */
    val subidos: Set<String> = emptySet(),
)

/**
 * Sube a Supabase, a través de Ktor, los cursos, publicaciones, vídeos y enlaces creados en este
 * dispositivo, y envía invitaciones a las cuentas locales. No borra nada de Room y recuerda lo
 * migrado para no duplicarlo.
 * Las contraseñas locales no se migran: cada persona crea su cuenta en la app y acepta la invitación en Perfil.
 */
internal class MigracionNube(context: Context, private val sesion: SesionNube) {
    private val db = NexoraDatabase.getInstance(context)
    private val registro = context.getSharedPreferences("migracion_nube", Context.MODE_PRIVATE)
    private val cursos = CursosAdminNube(sesion.cliente)
    private val usuarios = UsuariosAdminNube(sesion.cliente)
    private val empresas = EmpresasNube(sesion.cliente)
    private val proyecto get() = sesion.config.proyecto

    suspend fun estado(): EstadoMigracion {
        val locales = db.cursoDao().todos().first().filter { it.id > ULTIMO_CURSO_SEMILLA }.map { curso ->
            CursoLocal(curso.id, curso.titulo, curso.descripcion, db.formacionDao().modulos(curso.id).first())
        }
        val cuentas = db.usuarioDao().todos().map { it.email.trim().lowercase() }.filter { it.contains('@') }.distinct()
        val migrados = locales.mapNotNull { curso ->
            registro.getString("curso_${proyecto}_${curso.id}", null)?.let { curso.id to it }
        }.toMap()
        val invitados = cuentas.filter { registro.getBoolean("usuario_${proyecto}_$it", false) }.toSet()
        val publicaciones = db.publicacionDao().todas().filter { it.titulo !in PUBLICACIONES_SEMILLA }.map {
            ElementoLocal("publicacion_${it.id}", it.titulo.ifBlank { "Publicación ${it.id}" }, it.texto.take(80),
                if (it.texto.isBlank()) "No tiene texto." else null)
        }
        val videos = db.videoDao().obtenerTodos().first().map {
            val archivo = File(it.rutaArchivo)
            ElementoLocal("video_${it.id}", it.titulo.ifBlank { "Vídeo ${it.id}" }, "%.1f MB".format(java.util.Locale.forLanguageTag("es"), archivo.length() / 1_000_000.0),
                motivoVideo(archivo))
        }
        val recursos = db.recursoDao().todos().filter { it.url != null || it.contenido != null }.map {
            ElementoLocal("recurso_${it.id}", it.titulo, it.url ?: it.tipo,
                if (it.url != null && enlaceHttps(it.url)) null else "Solo se pueden subir enlaces HTTPS; este recurso no tiene archivo.")
        }
        val subidos = (publicaciones + videos + recursos).map { it.clave }
            .filter { registro.getBoolean("${it}_${proyecto}_subido", false) }.toSet()
        return EstadoMigracion(locales, cuentas, migrados, invitados, publicaciones, videos, recursos, subidos)
    }

    /** Publica en el muro de la empresa. Se registra al terminar: Ktor no deduplica publicaciones. */
    suspend fun subirPublicacion(id: Int, empresa: String, token: String) {
        val clave = "publicacion_$id"
        if (subido(clave)) return
        val local = db.publicacionDao().todas().first { it.id == id }
        empresas.publicar(empresa, local.titulo.ifBlank { null }, local.texto, emptyList(), token)
        marcar(clave)
    }

    /** Sube el MP4 con una upload_key fija por vídeo y proyecto: un reintento no crea otro registro. */
    suspend fun subirVideo(id: Int, empresa: String, token: String) {
        val clave = "video_$id"
        if (subido(clave)) return
        val local = db.videoDao().obtenerTodos().first().first { it.id == id }
        val archivo = File(local.rutaArchivo)
        motivoVideo(archivo)?.let { throw IllegalStateException(it) }
        val uploadKey = registro.getString("${clave}_${proyecto}_${empresa}_key", null)
            ?: UUID.randomUUID().toString().also { registro.edit { putString("${clave}_${proyecto}_${empresa}_key", it) } }
        archivo.inputStream().use { entrada ->
            empresas.subirVideo(empresa, uploadKey, local.titulo.ifBlank { "Vídeo $id" }, local.descripcion, archivo.length(), entrada, token)
        }
        marcar(clave)
    }

    suspend fun subirRecurso(id: Int, empresa: String, token: String) {
        val clave = "recurso_$id"
        if (subido(clave)) return
        val local = db.recursoDao().todos().first { it.id == id }
        val url = local.url?.takeIf(::enlaceHttps) ?: throw IllegalStateException("Solo se pueden subir enlaces HTTPS.")
        empresas.crearEnlace(empresa, local.titulo, url, token)
        marcar(clave)
    }

    private fun subido(clave: String) = registro.getBoolean("${clave}_${proyecto}_subido", false)
    private fun marcar(clave: String) = registro.edit { putBoolean("${clave}_${proyecto}_subido", true) }

    /** Crea el borrador y publica su temario inicial. Devuelve el id del curso en Supabase. */
    suspend fun subirCurso(curso: CursoLocal, empresa: String, token: String): String {
        registro.getString("curso_${proyecto}_${curso.id}", null)?.let { return it }
        val temario = temarioLocal(curso)
        validarTemario(temario)?.let { throw IllegalStateException(it) }
        val id = cursos.crear(empresa, curso.titulo.trim().ifEmpty { "Curso ${curso.id}" }, token)
        // Se registra antes de publicar el temario: un fallo posterior no duplica el borrador.
        registro.edit { putString("curso_${proyecto}_${curso.id}", id) }
        cursos.publicarRevision(empresa, id, temario, token)
        return id
    }

    /**
     * Invita dentro de la app a la cuenta de Supabase con ese correo exacto. Sin correos: si la
     * persona aún no tiene cuenta, debe crearla en la app antes.
     */
    suspend fun invitarUsuario(email: String, empresa: String, token: String) {
        val candidato = usuarios.candidato(empresa, email, token)
            ?: throw IllegalStateException("$email todavía no tiene cuenta en Supabase. Pídele que la cree en la app y vuelve a intentarlo.")
        if (!candidato.miembro) usuarios.invitarCuenta(empresa, candidato.id, "member", token)
        registro.edit { putBoolean("usuario_${proyecto}_$email", true) }
    }
}

/** Temario de texto equivalente al contenido local del curso. */
internal fun temarioLocal(curso: CursoLocal): RevisionEditable {
    val usadas = mutableSetOf<String>()
    val modulos = curso.modulos.sortedBy { it.modulo.orden }.mapNotNull { modulo ->
        val lecciones = modulo.lecciones.sortedWith(compareBy({ it.leccion.orden }, { it.leccion.id })).map { item ->
            val clave = claveDesdeTitulo(item.leccion.titulo, usadas).also(usadas::add)
            val enlace = item.recursos.sortedBy { it.enlace.orden }.mapNotNull { it.recurso.url }.firstOrNull(::https)
            LeccionEditable(clave, item.leccion.titulo.ifBlank { "Lección ${item.leccion.orden}" },
                cuerpoLocal(item.detalle, curso), enlace, null, null)
        }
        if (lecciones.isEmpty()) null else ModuloEditable(modulo.modulo.titulo.ifBlank { TITULO_MODULO_INICIAL }, lecciones)
    }
    if (modulos.isNotEmpty()) return RevisionEditable(null, modulos)
    val presentacion = LeccionEditable("presentacion", "Presentación",
        curso.descripcion.ifBlank { curso.titulo }, null, null, null)
    return RevisionEditable(null, listOf(ModuloEditable(TITULO_MODULO_INICIAL, listOf(presentacion))))
}

private fun cuerpoLocal(detalle: DetalleLeccion?, curso: CursoLocal): String {
    if (detalle == null) return curso.descripcion.ifBlank { curso.titulo }
    return listOf(
        "Objetivo" to detalle.objetivo, "Explicación" to detalle.explicacion, "Ejemplo" to detalle.ejemplo,
        "Actividad" to detalle.actividad, "Resultado" to detalle.resultado,
    ).filter { it.second.isNotBlank() }.joinToString("\n\n") { (titulo, texto) -> "$titulo\n$texto" }
        .ifBlank { curso.descripcion.ifBlank { curso.titulo } }
}

/** Ktor solo acepta MP4 de hasta 20 MB. Se comprueba la caja «ftyp» de la cabecera. */
internal fun motivoVideo(archivo: File): String? {
    if (!archivo.isFile) return "El archivo ya no está en el dispositivo."
    validarVideo(archivo.length())?.let { return it }
    val cabecera = ByteArray(12)
    val leidos = archivo.inputStream().use { it.read(cabecera) }
    return if (esMp4(cabecera, leidos)) null else "Solo se pueden subir vídeos MP4."
}

internal fun esMp4(cabecera: ByteArray, leidos: Int): Boolean =
    leidos >= 8 && String(cabecera, 4, 4, Charsets.US_ASCII) == "ftyp"
