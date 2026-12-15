package com.example.nexora.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.nexora.data.Adjunto
import com.example.nexora.data.AmbitoNube
import com.example.nexora.data.Cuenta
import com.example.nexora.data.CursoAdmin
import com.example.nexora.data.EjercicioEditable
import com.example.nexora.data.LeccionEditable
import com.example.nexora.data.ModuloEditable
import com.example.nexora.data.PersonaEmpresa
import com.example.nexora.data.PreguntaEditable
import com.example.nexora.data.RevisionAutor
import com.example.nexora.data.TIPO_PDF
import com.example.nexora.data.RevisionEditable
import com.example.nexora.data.claveDesdeTitulo
import com.example.nexora.data.etiquetaRol
import com.example.nexora.data.modosInvitacion
import com.example.nexora.data.rolesEmpresa

private val etiquetaEstado = mapOf(
    "draft" to "Borrador", "published" to "Publicado", "archived" to "Archivado",
    "active" to "Activa", "suspended" to "Suspendida", "pending" to "Pendiente", "unconfirmed" to "Sin confirmar",
    "disabled" to "Suspendida", "revoked" to "Revocada", "expired" to "Caducada", "accepted" to "Aceptada",
)
private val etiquetaVisibilidad = mapOf("public" to "Público", "unlisted" to "No listado", "private" to "Privado")
private val descripcionVisibilidad = mapOf(
    "public" to "Aparece en el catálogo y en Inicio; cualquier cliente puede matricularse.",
    "unlisted" to "No aparece en el catálogo; solo se matriculan quienes tengan un código de invitación.",
    "private" to "No aparece en el catálogo; solo se matriculan quienes tengan un código de invitación.",
)

private fun precio(minor: Long, moneda: String) =
    if (minor == 0L) "Gratis" else "%d,%02d %s".format(minor / 100, minor % 100, moneda)

// ── Cursos ──

@Composable
internal fun PantallaCursosAdmin(
    cuenta: CuentaNubeViewModel, usuarioId: String, alPublicar: () -> Unit,
    modelo: CursosAdminViewModel = viewModel(),
) {
    ConCargaCentrada(modelo, cuenta) { ContenidoCursosAdmin(cuenta, usuarioId, alPublicar, modelo) }
}

@Composable
private fun ContenidoCursosAdmin(
    cuenta: CuentaNubeViewModel, usuarioId: String, alPublicar: () -> Unit, modelo: CursosAdminViewModel,
) {
    val estado by modelo.estado.collectAsStateWithLifecycle()
    val operacion by modelo.operacion.collectAsStateWithLifecycle()
    LaunchedEffect(usuarioId) { modelo.cargar() }
    val curso = estado.seleccionado
    BackHandler(curso != null && !operacion.ocupado, onBack = modelo::volver)
    if (curso != null) {
        Column(Modifier.fillMaxSize()) {
            BloqueOperacion(modelo, cuenta)
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    TextButton(enabled = !operacion.ocupado, onClick = modelo::volver) { Text("Volver al inventario") }
                }
                editorCurso(curso, estado, !operacion.ocupado, modelo, alPublicar)
            }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            var busqueda by rememberSaveable { mutableStateOf("") }
            if (estado.plataforma) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(estado.ambito == AmbitoNube.Empresa, { modelo.cargar(AmbitoNube.Empresa) }, { Text("Mis empresas") })
                FilterChip(estado.ambito == AmbitoNube.Plataforma, { modelo.cargar(AmbitoNube.Plataforma) }, { Text("Toda la plataforma") })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(busqueda, { busqueda = it }, Modifier.weight(1f), label = { Text("Buscar por título") }, singleLine = true)
                TextButton(enabled = !operacion.ocupado, onClick = { modelo.cargar(filtro = busqueda) }) { Text("Buscar") }
            }
            BloqueOperacion(modelo, cuenta)
        }
        // Formadores y organizadores crean borradores; el organizador no queda asignado como tutor.
        val creables = estado.empresas.filter { it.rol == "trainer" || it.rol == "company_admin" }
        if (estado.ambito == AmbitoNube.Empresa && creables.isNotEmpty()) item {
            var titulo by rememberSaveable { mutableStateOf("") }
            var empresa by rememberSaveable { mutableStateOf(creables.first().id) }
            Column {
                Text("Nuevo borrador", style = MaterialTheme.typography.titleMedium)
                if (creables.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    creables.forEach { FilterChip(empresa == it.id, { empresa = it.id }, { Text(it.nombre) }) }
                }
                OutlinedTextField(titulo, { titulo = it.take(200) }, Modifier.fillMaxWidth(), label = { Text("Título") }, singleLine = true)
                Button(enabled = !operacion.ocupado && titulo.isNotBlank(), onClick = { modelo.crear(empresa, titulo); titulo = "" }) {
                    Text("Crear borrador")
                }
            }
        }
        if (estado.cargado && estado.cursos.isEmpty() && operacion.error == null) item {
            Text(if (estado.accesoEquipo || estado.ambito == AmbitoNube.Plataforma) "No hay cursos que coincidan."
            else "Tu cuenta no tiene cursos que gestionar. Necesitas el rol de formador u organizador en una empresa.")
        }
        items(estado.cursos, key = { it.id }) { item ->
            TextButton(enabled = !operacion.ocupado, onClick = { modelo.abrir(item) }) {
                Column(Modifier.fillMaxWidth()) {
                    Text(item.titulo)
                    Text("${item.empresa} · ${etiquetaEstado[item.estado] ?: item.estado} · " +
                        "${etiquetaVisibilidad[item.visibilidad] ?: item.visibilidad} · ${precio(item.precio, item.moneda)}",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (estado.hayMas) item { TextButton(enabled = !operacion.ocupado, onClick = modelo::mas) { Text("Cargar más") } }
    }
}

private fun LazyListScope.editorCurso(
    curso: CursoAdmin, estado: EstadoCursosAdmin, disponible: Boolean, modelo: CursosAdminViewModel, alPublicar: () -> Unit,
) {
    val acciones = curso.acciones
    item(key = "cabecera-${curso.id}") {
        var titulo by rememberSaveable(curso.id, curso.titulo) { mutableStateOf(curso.titulo) }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(curso.titulo, style = MaterialTheme.typography.headlineSmall)
            Text("${curso.empresa} · ${etiquetaEstado[curso.estado] ?: curso.estado} · " +
                "${etiquetaVisibilidad[curso.visibilidad] ?: curso.visibilidad} · ${precio(curso.precio, curso.moneda)}")
            if (!curso.empresaActiva) Text(
                if (estado.ambito == AmbitoNube.Plataforma && acciones.archivar) "La empresa está suspendida: solo puedes archivar el curso."
                else "La empresa está suspendida: el curso es de solo lectura.",
            )
            if (acciones.editarTitulo) {
                OutlinedTextField(titulo, { titulo = it.take(200) }, Modifier.fillMaxWidth(), label = { Text("Título") }, singleLine = true)
                OutlinedButton(enabled = disponible && titulo.isNotBlank() && titulo != curso.titulo, onClick = { modelo.renombrar(titulo) }) {
                    Text("Guardar título")
                }
            }
        }
    }
    if (curso.estado == "draft") item(key = "publicar-${curso.id}") {
        // Un borrador siempre es privado en la base de datos; al publicar se propone Público por defecto.
        var visibilidad by rememberSaveable(curso.id) { mutableStateOf("public") }
        var importe by rememberSaveable(curso.id) { mutableStateOf(curso.precio.toString()) }
        var moneda by rememberSaveable(curso.id) { mutableStateOf(curso.moneda) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HorizontalDivider()
            Text("Publicación del curso", style = MaterialTheme.typography.titleMedium)
            if (acciones.publicar) {
                Text("Guarda antes el temario con al menos una lección. Selecciona Público para que el curso aparezca en el catálogo.")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    etiquetaVisibilidad.forEach { (valor, etiqueta) ->
                        FilterChip(visibilidad == valor, { visibilidad = valor }, { Text(etiqueta) }, enabled = disponible)
                    }
                }
                Text(descripcionVisibilidad[visibilidad].orEmpty() + " La visibilidad no se puede cambiar después de publicar.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(importe, { importe = it.filter(Char::isDigit).take(9) }, Modifier.fillMaxWidth(),
                    label = { Text("Precio en céntimos (0 = gratis)") }, singleLine = true, enabled = disponible,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedTextField(moneda, { moneda = it.uppercase().take(3) }, Modifier.fillMaxWidth(),
                    label = { Text("Moneda") }, singleLine = true, enabled = disponible)
            } else {
                Text(when {
                    !curso.empresaActiva -> "La empresa debe estar activa para publicar el curso."
                    curso.principalActivo -> "El formador principal puede publicar este curso desde su cuenta."
                    acciones.asignarFormadores -> "En Formadores, pulsa Hacer principal junto al formador que publicará el curso."
                    else -> "Un organizador debe designar a un formador principal activo para publicar el curso."
                })
            }
            Button(
                enabled = acciones.publicar && disponible && importe.isNotEmpty() && Regex("[A-Z]{3}").matches(moneda),
                onClick = { modelo.publicar(visibilidad, importe.toLong(), moneda, alPublicar) },
            ) { Text("Publicar curso") }
        }
    }
    if (acciones.asignarFormadores || acciones.quitarFormadores) {
        item { HorizontalDivider(); Text("Formadores", style = MaterialTheme.typography.titleMedium) }
        val conocidos = estado.formadores.associateBy { it.id }
        val ids = (curso.formadores + estado.formadores.map { it.id }).distinct()
        items(ids, key = { "formador-$it" }) { id ->
            val asignado = id in curso.formadores
            val principal = id == curso.formadorPrincipal
            Column {
                Text((conocidos[id]?.nombre?.ifBlank { null } ?: "Formador ${id.take(8)}") +
                    when { principal -> " · principal"; asignado -> " · asignado"; else -> "" })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!asignado && acciones.asignarFormadores) TextButton(enabled = disponible, onClick = { modelo.asignar(id) }) { Text("Asignar") }
                    if (asignado && !principal && acciones.asignarFormadores) TextButton(enabled = disponible, onClick = { modelo.principal(id) }) { Text("Hacer principal") }
                    if (asignado && !principal && acciones.quitarFormadores) TextButton(enabled = disponible, onClick = { modelo.quitar(id) }) { Text("Retirar") }
                }
            }
        }
    }
    if (acciones.clasificar && (estado.taxonomia.categorias.isNotEmpty() || estado.taxonomia.temas.isNotEmpty())) {
        item(key = "clasificar-${curso.id}") { Clasificacion(curso, estado, disponible, modelo::clasificar) }
    }
    item(key = "temario-${curso.id}") {
        HorizontalDivider()
        EditorTemario(curso, estado.revision, acciones.publicarRevision, disponible, modelo::publicarTemario)
    }
    estado.revisionAutor?.let { autor ->
        item(key = "pdf-${curso.id}") { PdfsLecciones(autor, estado.pdfs, disponible, modelo::subirPdf) }
    }
    if (estado.ambito == AmbitoNube.Empresa && curso.estado == "published") item(key = "invitar-${curso.id}") {
        InvitacionesCurso(estado, disponible, modelo)
    }
    if (acciones.archivar) item(key = "archivar-${curso.id}") {
        OutlinedButton(enabled = disponible, onClick = modelo::archivar) { Text("Archivar curso") }
    }
}

/** Editor del temario. Las lecciones de ejercicio se conservan tal como están en el servidor. */
@Composable
private fun EditorTemario(
    curso: CursoAdmin, revision: RevisionEditable?, editable: Boolean, disponible: Boolean,
    publicar: (RevisionEditable) -> Unit,
) {
    var modulos by remember(curso.id, revision) {
        mutableStateOf(revision?.modulos ?: listOf(ModuloEditable("Contenido del curso", emptyList())))
    }
    fun cambiarModulo(indice: Int, cambio: (ModuloEditable) -> ModuloEditable) {
        modulos = modulos.mapIndexed { i, modulo -> if (i == indice) cambio(modulo) else modulo }
    }
    fun cambiarLeccion(m: Int, l: Int, cambio: (LeccionEditable) -> LeccionEditable) =
        cambiarModulo(m) { modulo -> modulo.copy(lecciones = modulo.lecciones.mapIndexed { i, x -> if (i == l) cambio(x) else x }) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Temario" + (revision?.numero?.let { " · revisión $it" } ?: " · sin publicar"), style = MaterialTheme.typography.titleMedium)
        if (!editable) Text("Tu cuenta no puede guardar el temario de este curso. Pueden hacerlo el organizador de la empresa y el formador asignado.")
        modulos.forEachIndexed { m, modulo ->
            OutlinedTextField(modulo.titulo, { valor -> cambiarModulo(m) { it.copy(titulo = valor.take(200)) } }, Modifier.fillMaxWidth(),
                label = { Text("Módulo ${m + 1}") }, singleLine = true, enabled = editable)
            modulo.lecciones.forEachIndexed { l, leccion ->
                Column(Modifier.padding(start = 12.dp)) {
                    OutlinedTextField(leccion.titulo, { valor -> cambiarLeccion(m, l) { it.copy(titulo = valor.take(200)) } },
                        Modifier.fillMaxWidth(), label = { Text("Lección ${l + 1}") }, singleLine = true, enabled = editable)
                    val ejercicio = leccion.ejercicio
                    if (ejercicio != null) {
                        EditorEjercicio(ejercicio, editable) { nuevo -> cambiarLeccion(m, l) { it.copy(ejercicio = nuevo) } }
                    } else {
                        OutlinedTextField(leccion.cuerpo, { valor -> cambiarLeccion(m, l) { it.copy(cuerpo = valor.take(50_000)) } },
                            Modifier.fillMaxWidth(), label = { Text("Contenido") }, minLines = 2, enabled = editable)
                        OutlinedTextField(leccion.recurso.orEmpty(), { valor -> cambiarLeccion(m, l) { it.copy(recurso = valor.trim().ifEmpty { null }) } },
                            Modifier.fillMaxWidth(), label = { Text("Enlace HTTPS opcional") }, singleLine = true, enabled = editable,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    }
                    if (editable) TextButton(onClick = {
                        cambiarModulo(m) { mod -> mod.copy(lecciones = mod.lecciones.filterIndexed { i, _ -> i != l }) }
                    }) { Text("Quitar lección") }
                }
            }
            if (editable) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    val usadas = modulos.flatMap { it.lecciones }.map { it.clave }.toSet()
                    val titulo = "Lección ${modulo.lecciones.size + 1}"
                    val clave = claveDesdeTitulo("${modulo.titulo} $titulo", usadas)
                    cambiarModulo(m) { it.copy(lecciones = it.lecciones + LeccionEditable(clave, titulo, "", null, null, null)) }
                }) { Text("Añadir lección") }
                TextButton(onClick = {
                    val usadas = modulos.flatMap { it.lecciones }.map { it.clave }.toSet()
                    val titulo = "Ejercicio ${modulo.lecciones.size + 1}"
                    val clave = claveDesdeTitulo("${modulo.titulo} $titulo", usadas)
                    cambiarModulo(m) { it.copy(lecciones = it.lecciones + LeccionEditable(clave, titulo, "", null, null, null, EjercicioEditable.nuevo)) }
                }) { Text("Añadir ejercicio") }
                if (modulos.size > 1) TextButton(onClick = { modulos = modulos.filterIndexed { i, _ -> i != m } }) { Text("Quitar módulo") }
            }
        }
        if (editable) {
            TextButton(onClick = { modulos = modulos + ModuloEditable("Módulo ${modulos.size + 1}", emptyList()) }) { Text("Añadir módulo") }
            Button(enabled = disponible, onClick = {
                // Un prerrequisito cuya lección se quitó dejaría el temario inválido: se descarta.
                val claves = mutableSetOf<String>()
                val limpio = modulos.map { modulo ->
                    modulo.copy(lecciones = modulo.lecciones.map { leccion ->
                        leccion.copy(requiere = leccion.requiere?.takeIf { it in claves }).also { claves += it.clave }
                    })
                }
                publicar(RevisionEditable(revision?.numero, limpio))
            }) { Text("Guardar revisión del temario") }
        }
    }
}

/** Códigos de invitación al curso. El código solo se ve al crearlo; Ktor guarda su huella. */
@Composable
private fun InvitacionesCurso(estado: EstadoCursosAdmin, disponible: Boolean, modelo: CursosAdminViewModel) {
    var modo by rememberSaveable { mutableStateOf(modosInvitacion.first().first) }
    var usos by rememberSaveable { mutableStateOf("1") }
    var horas by rememberSaveable { mutableStateOf("168") }
    val portapapeles = LocalClipboardManager.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HorizontalDivider()
        Text("Invitaciones con código", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            modosInvitacion.forEach { (valor, etiqueta) -> FilterChip(modo == valor, { modo = valor }, { Text(etiqueta) }) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(usos, { usos = it.filter(Char::isDigit).take(4) }, Modifier.weight(1f), label = { Text("Usos") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(horas, { horas = it.filter(Char::isDigit).take(4) }, Modifier.weight(1f), label = { Text("Validez (horas)") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }
        Button(enabled = disponible && usos.isNotEmpty() && horas.isNotEmpty(),
            onClick = { modelo.invitarACurso(modo, usos.toInt(), horas.toInt()) }) { Text("Crear código") }
        estado.invitaciones.forEach { inv ->
            PanelEditorial {
                Text("${modosInvitacion.toMap()[inv.modo] ?: inv.modo} · ${inv.usos}/${inv.maxUsos} usos · caduca ${inv.caduca.take(10)}" +
                    if (inv.revocada) " · revocada" else "")
                inv.codigo?.let { codigo ->
                    Text(codigo, style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { portapapeles.setText(AnnotatedString(codigo)) }) { Text("Copiar código") }
                }
                if (!inv.revocada) TextButton(enabled = disponible, onClick = { modelo.revocarInvitacion(inv) }) { Text("Revocar") }
            }
        }
    }
}

/** Preguntas de opción única con su respuesta correcta, intentos y nota mínima. */
@Composable
private fun EditorEjercicio(ejercicio: EjercicioEditable, editable: Boolean, cambiar: (EjercicioEditable) -> Unit) {
    fun pregunta(i: Int, cambio: (PreguntaEditable) -> PreguntaEditable) =
        cambiar(ejercicio.copy(preguntas = ejercicio.preguntas.mapIndexed { j, p -> if (j == i) cambio(p) else p }))
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Ejercicio evaluable", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(ejercicio.intentos.toString(), { v -> cambiar(ejercicio.copy(intentos = v.filter(Char::isDigit).take(2).toIntOrNull() ?: 0)) },
                Modifier.weight(1f), label = { Text("Intentos (1-20)") }, singleLine = true, enabled = editable,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(ejercicio.aprobado.toString(), { v -> cambiar(ejercicio.copy(aprobado = v.filter(Char::isDigit).take(3).toIntOrNull() ?: 0)) },
                Modifier.weight(1f), label = { Text("Aprobado %") }, singleLine = true, enabled = editable,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }
        ejercicio.preguntas.forEachIndexed { i, p ->
            OutlinedTextField(p.enunciado, { v -> pregunta(i) { it.copy(enunciado = v.take(1000)) } }, Modifier.fillMaxWidth(),
                label = { Text("Pregunta ${i + 1}") }, enabled = editable)
            p.opciones.forEachIndexed { o, opcion ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = p.correcta == o, enabled = editable, onClick = { pregunta(i) { it.copy(correcta = o) } })
                    OutlinedTextField(opcion, { v -> pregunta(i) { q -> q.copy(opciones = q.opciones.mapIndexed { k, x -> if (k == o) v.take(300) else x }) } },
                        Modifier.weight(1f), label = { Text("Opción ${o + 1}" + if (p.correcta == o) " · correcta" else "") },
                        singleLine = true, enabled = editable)
                    if (editable && p.opciones.size > 2) IconButton(onClick = {
                        pregunta(i) { q -> q.copy(opciones = q.opciones.filterIndexed { k, _ -> k != o },
                            correcta = when { q.correcta == o -> 0; q.correcta > o -> q.correcta - 1; else -> q.correcta }) }
                    }) { Icon(Icons.Default.Close, contentDescription = "Quitar opción ${o + 1}") }
                }
            }
            if (editable) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (p.opciones.size < 8) TextButton(onClick = { pregunta(i) { it.copy(opciones = it.opciones + "") } }) { Text("Añadir opción") }
                if (ejercicio.preguntas.size > 1) TextButton(onClick = {
                    cambiar(ejercicio.copy(preguntas = ejercicio.preguntas.filterIndexed { j, _ -> j != i }))
                }) { Text("Quitar pregunta") }
            }
        }
        if (editable && ejercicio.preguntas.size < 50) TextButton(onClick = {
            cambiar(ejercicio.copy(preguntas = ejercicio.preguntas + PreguntaEditable("", listOf("", ""), 0)))
        }) { Text("Añadir pregunta") }
    }
}

@Composable
private fun Clasificacion(curso: CursoAdmin, estado: EstadoCursosAdmin, disponible: Boolean, guardar: (String?, List<String>) -> Unit) {
    var categoria by remember(curso.id, curso.categoria) { mutableStateOf(curso.categoria) }
    var temas by remember(curso.id, curso.temas) { mutableStateOf(curso.temas.toSet()) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HorizontalDivider()
        Text("Clasificación en el catálogo", style = MaterialTheme.typography.titleMedium)
        if (estado.taxonomia.categorias.isNotEmpty()) {
            Text("Categoría", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(categoria == null, { categoria = null }, { Text("Sin categoría") })
                estado.taxonomia.categorias.forEach { c -> FilterChip(categoria == c.id, { categoria = c.id }, { Text(c.etiqueta) }) }
            }
        }
        if (estado.taxonomia.temas.isNotEmpty()) {
            Text("Temas", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                estado.taxonomia.temas.forEach { t ->
                    FilterChip(t.id in temas, { temas = if (t.id in temas) temas - t.id else temas + t.id }, { Text(t.etiqueta) })
                }
            }
        }
        OutlinedButton(enabled = disponible && (categoria != curso.categoria || temas != curso.temas.toSet()),
            onClick = { guardar(categoria, estado.taxonomia.temas.map { it.id }.filter { it in temas }) }) { Text("Guardar clasificación") }
    }
}

/** PDF por lección: selector del sistema, máximo 5 MiB, almacenamiento privado tras el análisis de Ktor. */
@Composable
private fun PdfsLecciones(autor: RevisionAutor, pdfs: Map<String, List<Adjunto>>, disponible: Boolean, subir: (String, Uri) -> Unit) {
    var destino by rememberSaveable { mutableStateOf<String?>(null) }
    val selector = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val leccion = destino
        if (uri != null && leccion != null) subir(leccion, uri)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HorizontalDivider()
        Text("PDF de las lecciones · revisión ${autor.numero}", style = MaterialTheme.typography.titleMedium)
        Text("Hasta 5 MiB por archivo. Se adjuntan a la revisión publicada; publica el temario antes de añadirlos.",
            style = MaterialTheme.typography.bodySmall)
        autor.modulos.forEach { modulo ->
            Text(modulo.titulo, style = MaterialTheme.typography.labelLarge)
            modulo.lecciones.forEach { leccion ->
                val adjuntos = pdfs[leccion.id].orEmpty()
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${leccion.titulo} · ${adjuntos.size} PDF", Modifier.weight(1f))
                    TextButton(enabled = disponible, onClick = { destino = leccion.id; selector.launch(arrayOf(TIPO_PDF)) }) {
                        Text("Adjuntar PDF")
                    }
                }
            }
        }
    }
}

// ── Usuarios ──

@Composable
internal fun PantallaUsuariosAdmin(cuenta: CuentaNubeViewModel, usuarioId: String, modelo: UsuariosAdminViewModel = viewModel()) {
    ConCargaCentrada(modelo, cuenta) { ContenidoUsuariosAdmin(cuenta, usuarioId, modelo) }
}

@Composable
private fun ContenidoUsuariosAdmin(cuenta: CuentaNubeViewModel, usuarioId: String, modelo: UsuariosAdminViewModel) {
    val estado by modelo.estado.collectAsStateWithLifecycle()
    val operacion by modelo.operacion.collectAsStateWithLifecycle()
    val disponible = !operacion.ocupado
    LaunchedEffect(usuarioId) { modelo.cargar() }
    BackHandler(estado.cuenta != null && disponible) { modelo.abrirCuenta(null) }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            if (estado.plataforma) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!estado.global, { modelo.modoGlobal(false) }, { Text("Mis empresas") })
                FilterChip(estado.global, { modelo.modoGlobal(true) }, { Text("Administración global") })
            }
            BloqueOperacion(modelo, cuenta)
            if (estado.cargado && !estado.empresa && !estado.plataforma) {
                Text("Tu cuenta no administra ninguna empresa. Las invitaciones que recibas aparecen en Perfil.")
            }
        }
        if (estado.global) cuentasGlobales(estado, disponible, modelo)
        if (estado.empresas.isNotEmpty()) item {
            Text("Empresa", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                estado.empresas.forEach { empresa ->
                    FilterChip(estado.empresaActual?.id == empresa.id, { modelo.empresa(empresa, estado.invitaciones) }, { Text(empresa.nombre) })
                }
            }
        }
        val empresa = estado.empresaActual ?: return@LazyColumn
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!estado.invitaciones, { modelo.empresa(empresa, false) }, { Text("Miembros") })
                FilterChip(estado.invitaciones, { modelo.empresa(empresa, true) }, { Text("Invitaciones") })
            }
            if (!estado.global) InvitarCuentaExistente(empresa.nombre, estado, disponible, modelo)
        }
        if (estado.personas.isEmpty() && operacion.error == null) item { Text(if (estado.invitaciones) "No hay invitaciones." else "No hay miembros.") }
        items(estado.personas, key = { it.id }) { persona ->
            FilaPersona(persona, estado.invitaciones, persona.usuarioId == usuarioId, !estado.global, disponible, modelo)
        }
        if (estado.hayMas) item { TextButton(enabled = disponible, onClick = modelo::masPersonas) { Text("Cargar más") } }
    }
}

/**
 * Invitación dentro de la app: el organizador busca una cuenta existente por su correo exacto y la
 * invita por su UUID. No se envía ningún correo; el invitado la acepta en Perfil.
 */
@Composable
private fun InvitarCuentaExistente(empresa: String, estado: EstadoUsuariosAdmin, disponible: Boolean, modelo: UsuariosAdminViewModel) {
    var email by rememberSaveable { mutableStateOf("") }
    var rol by rememberSaveable { mutableStateOf("member") }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Invitar a una cuenta existente", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(email, { email = it; modelo.limpiarCandidato() }, Modifier.weight(1f), label = { Text("Correo exacto de la cuenta") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
            TextButton(enabled = disponible && email.trim().contains('@'), onClick = { modelo.buscarCandidato(email) }) { Text("Buscar") }
        }
        val candidato = estado.candidato
        when {
            candidato != null -> PanelEditorial {
                Text(candidato.nombre ?: candidato.email, style = MaterialTheme.typography.titleMedium)
                Text(candidato.email, style = MaterialTheme.typography.bodySmall)
                if (candidato.miembro) Text("Ya es miembro de $empresa.")
                else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        rolesEmpresa.forEach { valor -> FilterChip(rol == valor, { rol = valor }, { Text(etiquetaRol.getValue(valor)) }) }
                    }
                    Button(enabled = disponible, onClick = { modelo.invitarCandidato(rol); email = "" }) {
                        Text("Invitar como ${etiquetaRol.getValue(rol)}")
                    }
                }
            }
            estado.candidatoBuscado != null -> Text("No hay ninguna cuenta con ese correo. La persona debe crear su cuenta en la app antes de invitarla.")
        }
    }
}

/** Alta de empresa por la administración global, con la cuenta abierta como primer organizador. */
@Composable
private fun AltaEmpresa(admin: Cuenta, disponible: Boolean, modelo: UsuariosAdminViewModel) {
    var nombre by rememberSaveable(admin.id) { mutableStateOf("") }
    var slug by rememberSaveable(admin.id) { mutableStateOf("") }
    LaunchedEffect(admin.id) { modelo.nuevaAlta() }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Crear empresa con esta cuenta como organizador", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(nombre, { valor ->
            nombre = valor.take(120)
            slug = claveDesdeTitulo(valor, emptySet()).take(63).trim('-')
        }, Modifier.fillMaxWidth(), label = { Text("Nombre") }, singleLine = true)
        OutlinedTextField(slug, { slug = it.lowercase().filter { c -> c.isLetterOrDigit() || c == '-' }.take(63) }, Modifier.fillMaxWidth(),
            label = { Text("Identificador") }, singleLine = true, supportingText = { Text("Minúsculas, números y guiones.") })
        Button(enabled = disponible && nombre.isNotBlank() && slug.length >= 2 && admin.estado == "active",
            onClick = { modelo.crearEmpresa(slug, nombre, admin) }) { Text("Crear empresa") }
    }
}

@Composable
private fun FilaPersona(
    persona: PersonaEmpresa, invitacion: Boolean, propia: Boolean, gestionaMembresias: Boolean,
    disponible: Boolean, modelo: UsuariosAdminViewModel,
) {
    Column {
        HorizontalDivider()
        Text(persona.nombre ?: persona.email ?: "Cuenta ${persona.usuarioId.take(8)}")
        Text(listOfNotNull(persona.email.takeIf { persona.nombre != null }, etiquetaRol[persona.rol] ?: persona.rol,
            etiquetaEstado[persona.estado] ?: persona.estado, "cuenta suspendida".takeIf { persona.desactivada })
            .joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (invitacion && persona.estado == "pending") {
                TextButton(enabled = disponible, onClick = { modelo.revocar(persona) }) { Text("Revocar") }
            }
            // Las membresías se modifican desde el ámbito de empresa; el global solo consulta.
            if (!invitacion && gestionaMembresias && !propia) {
                rolesEmpresa.filter { it != persona.rol }.forEach { rol ->
                    TextButton(enabled = disponible, onClick = { modelo.membresia(persona, "role", rol) }) { Text("Pasar a ${etiquetaRol.getValue(rol)}") }
                }
                if (persona.estado == "active") TextButton(enabled = disponible, onClick = { modelo.membresia(persona, "suspend") }) { Text("Suspender") }
                else TextButton(enabled = disponible, onClick = { modelo.membresia(persona, "reactivate") }) { Text("Reactivar") }
            }
        }
    }
}

private fun LazyListScope.cuentasGlobales(estado: EstadoUsuariosAdmin, disponible: Boolean, modelo: UsuariosAdminViewModel) {
    val cuenta = estado.cuenta
    if (cuenta != null) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(enabled = disponible, onClick = { modelo.abrirCuenta(null) }) { Text("Volver al directorio") }
                Text(cuenta.email, style = MaterialTheme.typography.titleLarge)
                Text("Estado: ${etiquetaEstado[cuenta.estado] ?: cuenta.estado}")
                cuenta.membresias.forEach {
                    Text("${it.empresa} · ${etiquetaRol[it.rol] ?: it.rol} · ${etiquetaEstado[it.estado] ?: it.estado}",
                        style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (cuenta.estado == "disabled") Button(enabled = disponible, onClick = { modelo.accionCuenta("reactivate") }) { Text("Reactivar cuenta") }
                    else OutlinedButton(enabled = disponible, onClick = { modelo.accionCuenta("suspend") }) { Text("Suspender cuenta") }
                }
                HorizontalDivider()
                AltaEmpresa(cuenta, disponible, modelo)
                HorizontalDivider()
            }
        }
        return
    }
    item {
        var texto by rememberSaveable { mutableStateOf("") }
        Text("Directorio de cuentas", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(texto, { texto = it }, Modifier.weight(1f), label = { Text("Correo o nombre") }, singleLine = true)
            TextButton(enabled = disponible, onClick = { modelo.buscarCuentas(texto) }) { Text("Buscar") }
        }
    }
    items(estado.cuentas, key = { "cuenta-${it.id}" }) { fila ->
        TextButton(enabled = disponible, onClick = { modelo.abrirCuenta(fila) }) {
            Column(Modifier.fillMaxWidth()) {
                Text(fila.email)
                Text("${etiquetaEstado[fila.estado] ?: fila.estado} · ${fila.membresias.size} membresías", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (estado.cuentasHayMas) item { TextButton(enabled = disponible, onClick = modelo::masCuentas) { Text("Más cuentas") } }
    item { HorizontalDivider() }
}
