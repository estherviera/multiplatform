package com.example.nexora.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.example.nexora.data.EmpresaDirectorio
import com.example.nexora.data.EntradaMuro
import com.example.nexora.data.TIPO_MP4
import com.example.nexora.data.TIPO_PDF
import com.example.nexora.data.VideoEmpresa
import com.example.nexora.data.etiquetaRol
import com.example.nexora.data.motivosDenuncia
import com.example.nexora.data.tiposReaccion
import kotlinx.coroutines.launch

/** Pestaña Empresas: directorio público y, para los miembros, muro, vídeos y recursos. */
@Composable
internal fun PantallaEmpresasNube(
    modelo: EmpresasNubeViewModel, formacion: FormacionNubeViewModel, cuenta: CuentaNubeViewModel,
    usuarioId: String?, abrirCurso: () -> Unit,
) {
    val estado by modelo.estado.collectAsStateWithLifecycle()
    val operacion by modelo.operacion.collectAsStateWithLifecycle()
    val disponible = !operacion.ocupado
    val empresa = estado.seleccionada
    BackHandler(empresa != null && disponible, onBack = modelo::volver)
    estado.reproduciendo?.let { (video, url) ->
        ReproductorNube(video, url, modelo::volver)
        return
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (empresa != null) TextButton(enabled = disponible, onClick = modelo::volver) { Text("Volver") }
                else TextButton(enabled = disponible, onClick = modelo::cargar) { Text("Actualizar") }
            }
            BloqueOperacion(modelo, cuenta)
        }
        if (empresa == null) {
            directorio(estado, disponible, modelo)
            return@LazyColumn
        }
        item { FichaEmpresa(empresa, estado.membresia?.rol) }
        if (estado.membresia == null) {
            item {
                AvisoEditorial(if (usuarioId == null) "Inicia sesión en Perfil para ver el contenido de tus empresas."
                else "No eres miembro de esta empresa. Un organizador puede invitarte; la invitación aparecerá en Perfil.")
            }
        } else if (estado.hilo == null) {
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SeccionEmpresa.entries.forEach { s ->
                        FilterChip(estado.seccion == s, { modelo.seccion(s) }, { Text(s.titulo) }, enabled = disponible)
                    }
                }
            }
        }
        val hilo = estado.hilo
        when {
            hilo != null -> hiloMuro(hilo.entrada, hilo.comentarios, hilo.moderador, usuarioId, disponible, modelo)
            estado.membresia == null || estado.seccion == SeccionEmpresa.Cursos -> cursosEmpresa(empresa, formacion, disponible, abrirCurso)
            estado.seccion == SeccionEmpresa.Muro -> muro(estado, usuarioId, disponible, modelo)
            estado.seccion == SeccionEmpresa.Videos -> videos(estado, disponible, modelo)
            estado.seccion == SeccionEmpresa.Recursos -> recursos(estado, disponible, modelo)
        }
    }
}

private fun LazyListScope.directorio(estado: EstadoEmpresas, disponible: Boolean, modelo: EmpresasNubeViewModel) {
    item { TituloEditorial("Empresas", "Organizaciones que publican formación en Nexora.") }
    if (estado.cargado && estado.directorio.isEmpty()) item { EstadoEditorial("Todavía no hay empresas en el directorio.") }
    items(estado.directorio, key = { it.id }) { empresa ->
        val mia = estado.mias.find { it.id == empresa.id && it.activa }
        PanelEditorial {
            TextButton(enabled = disponible, onClick = { modelo.abrir(empresa) }) {
                Column(Modifier.fillMaxWidth()) {
                    Text(listOfNotNull(empresa.icono, empresa.branding?.nombre ?: empresa.nombre).joinToString(" "),
                        style = MaterialTheme.typography.titleMedium)
                    empresa.branding?.lema?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    Text(listOfNotNull(empresa.categoria, "${empresa.miembros} miembros", "${empresa.cursos} cursos",
                        mia?.let { "Tu rol: ${etiquetaRol[it.rol] ?: it.rol}" }).joinToString(" · "),
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
    if (estado.hayMas) item { OutlinedButton(enabled = disponible, onClick = modelo::mas) { Text("Cargar más") } }
}

@Composable
private fun FichaEmpresa(empresa: EmpresaDirectorio, rol: String?) {
    CabeceraEditorial(
        listOfNotNull(empresa.icono, empresa.branding?.nombre ?: empresa.nombre).joinToString(" "),
        empresa.branding?.lema,
        etiqueta = listOfNotNull(empresa.categoria, rol?.let { "Tu rol: ${etiquetaRol[it] ?: it}" }).joinToString(" · ").ifEmpty { null },
    )
}

private fun LazyListScope.cursosEmpresa(
    empresa: EmpresaDirectorio, formacion: FormacionNubeViewModel, disponible: Boolean, abrirCurso: () -> Unit,
) {
    item {
        val estado by formacion.estado.collectAsStateWithLifecycle()
        val cursos = estado.cursos.filter { it.empresaId == empresa.id }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Cursos publicados", style = MaterialTheme.typography.titleMedium)
            if (cursos.isEmpty()) Text("No hay cursos de esta empresa entre los cargados en el catálogo.")
            cursos.forEach { curso ->
                OutlinedButton(enabled = disponible, onClick = { formacion.abrir(curso); abrirCurso() }, modifier = Modifier.fillMaxWidth()) {
                    Text(curso.titulo)
                }
            }
        }
    }
}

// ── Muro ──

private fun LazyListScope.muro(estado: EstadoEmpresas, usuarioId: String?, disponible: Boolean, modelo: EmpresasNubeViewModel) {
    item {
        var titulo by rememberSaveable { mutableStateOf("") }
        var texto by rememberSaveable { mutableStateOf("") }
        var enlace by rememberSaveable { mutableStateOf("") }
        PanelEditorial {
            Text("Nueva publicación", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(titulo, { titulo = it.take(200) }, Modifier.fillMaxWidth(), label = { Text("Título (opcional)") }, singleLine = true)
            OutlinedTextField(texto, { texto = it.take(10_000) }, Modifier.fillMaxWidth(), label = { Text("Texto") }, minLines = 2)
            OutlinedTextField(enlace, { enlace = it.trim().take(2048) }, Modifier.fillMaxWidth(), label = { Text("Enlace HTTPS (opcional)") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            Button(enabled = disponible && texto.isNotBlank(), onClick = {
                modelo.publicar(titulo, texto, enlace); titulo = ""; texto = ""; enlace = ""
            }) { Text("Publicar") }
        }
    }
    if (estado.denuncias.isNotEmpty()) {
        item { Text("Denuncias pendientes", style = MaterialTheme.typography.titleMedium) }
        items(estado.denuncias, key = { "denuncia-${it.id}" }) { denuncia ->
            PanelEditorial {
                Text("${motivosDenuncia.toMap()[denuncia.motivo] ?: denuncia.motivo}" + (denuncia.detalle?.let { ": $it" } ?: ""))
                val entrada = estado.muro.find { it.id == denuncia.entrada }
                entrada?.texto?.let { Text(it, maxLines = 3, style = MaterialTheme.typography.bodySmall) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = disponible, onClick = { modelo.resolver(denuncia, true) }) { Text("Retirar contenido") }
                    TextButton(enabled = disponible, onClick = { modelo.resolver(denuncia, false) }) { Text("Descartar") }
                }
            }
        }
    }
    if (estado.muro.isEmpty()) item { EstadoEditorial("El muro está vacío.", "Comparte la primera novedad con tu empresa.") }
    items(estado.muro, key = { it.id }) { entrada ->
        TarjetaEntrada(entrada, estado.moderador, usuarioId, disponible, modelo, abrir = { modelo.abrirHilo(entrada) })
    }
    if (estado.siguiente != null) item { OutlinedButton(enabled = disponible, onClick = modelo::masMuro) { Text("Ver más") } }
}

private fun LazyListScope.hiloMuro(
    entrada: EntradaMuro, comentarios: List<EntradaMuro>, moderador: Boolean, usuarioId: String?, disponible: Boolean,
    modelo: EmpresasNubeViewModel,
) {
    item { TarjetaEntrada(entrada, moderador, usuarioId, disponible, modelo, abrir = null) }
    item { Text("Comentarios (${comentarios.size})", style = MaterialTheme.typography.titleMedium) }
    items(comentarios, key = { "comentario-${it.id}" }) { comentario ->
        TarjetaEntrada(comentario, moderador, usuarioId, disponible, modelo, abrir = null)
    }
    if (!entrada.retirada) item {
        var texto by rememberSaveable(entrada.id) { mutableStateOf("") }
        Column {
            OutlinedTextField(texto, { texto = it.take(5_000) }, Modifier.fillMaxWidth(), label = { Text("Escribe un comentario") }, minLines = 2)
            Button(enabled = disponible && texto.isNotBlank(), onClick = { modelo.comentar(texto); texto = "" }) { Text("Comentar") }
        }
    }
}

@Composable
private fun TarjetaEntrada(
    entrada: EntradaMuro, moderador: Boolean, usuarioId: String?, disponible: Boolean, modelo: EmpresasNubeViewModel,
    abrir: (() -> Unit)?,
) = TarjetaEntrada(entrada, moderador, usuarioId, disponible, abrir,
    reaccionar = { modelo.reaccionar(entrada, it) }, borrar = { modelo.borrar(entrada) },
    denunciar = { motivo, detalle -> modelo.denunciar(entrada, motivo, detalle) })

/** Publicación o comentario del muro de empresa o de la comunidad de un curso. */
@Composable
internal fun TarjetaEntrada(
    entrada: EntradaMuro, moderador: Boolean, usuarioId: String?, disponible: Boolean, abrir: (() -> Unit)?,
    reaccionar: (String) -> Unit, borrar: () -> Unit, denunciar: (String, String?) -> Unit,
) {
    val uri = LocalUriHandler.current
    var denunciando by remember(entrada.id) { mutableStateOf(false) }
    PanelEditorial {
        if (entrada.retirada) {
            Text("Contenido retirado por moderación.", style = MaterialTheme.typography.bodySmall)
            return@PanelEditorial
        }
        Text(entrada.fecha.take(10) + if (entrada.autor == usuarioId) " · Tú" else "", style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary)
        entrada.titulo?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        entrada.texto?.let { Text(it) }
        entrada.enlaces.forEach { enlace -> TextButton(onClick = { uri.openUri(enlace) }) { Text(enlace, maxLines = 1) } }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            tiposReaccion.forEach { (tipo, etiqueta) ->
                FilterChip(tipo in entrada.reacciones.mias, { reaccionar(tipo) },
                    { Text("$etiqueta ${entrada.reacciones.conteo[tipo] ?: 0}") }, enabled = disponible)
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (abrir != null) TextButton(enabled = disponible, onClick = abrir) { Text("Comentarios (${entrada.comentarios})") }
            if (entrada.autor == usuarioId || moderador) TextButton(enabled = disponible, onClick = borrar) { Text("Borrar") }
            if (entrada.autor != usuarioId) TextButton(enabled = disponible, onClick = { denunciando = !denunciando }) { Text("Denunciar") }
        }
        if (denunciando) {
            var detalle by remember(entrada.id) { mutableStateOf("") }
            OutlinedTextField(detalle, { detalle = it.take(1000) }, Modifier.fillMaxWidth(), label = { Text("Detalle (opcional)") })
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                motivosDenuncia.forEach { (motivo, etiqueta) ->
                    OutlinedButton(enabled = disponible, onClick = { denunciar(motivo, detalle); denunciando = false }) { Text(etiqueta) }
                }
            }
        }
    }
}

// ── Vídeos ──

private fun LazyListScope.videos(estado: EstadoEmpresas, disponible: Boolean, modelo: EmpresasNubeViewModel) {
    if (estado.gestiona) item { SubirVideo(estado.subida, disponible, modelo) }
    val publicados = estado.videos.filter { it.estado == "published" }
    if (publicados.isEmpty()) item { EstadoEditorial("Aún no hay vídeos publicados.") }
    items(publicados, key = { it.id }) { video ->
        PanelEditorial {
            Text(video.titulo, style = MaterialTheme.typography.titleMedium)
            video.descripcion?.let { Text(it, maxLines = 3) }
            Text("${"%.1f".format(video.tamano / 1_000_000.0)} MB · ${video.fecha.take(10)}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = disponible, onClick = { modelo.reproducir(video) }) { Text("Reproducir") }
                if (estado.gestiona) TextButton(enabled = disponible, onClick = { modelo.borrarVideo(video) }) { Text("Borrar") }
            }
        }
    }
    val otros = estado.videos.filter { it.estado != "published" }
    if (estado.gestiona && otros.isNotEmpty()) item {
        Text("${otros.size} subida(s) sin terminar. Repite la subida con «Reintentar subida» o vuelve a elegir el archivo.",
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SubirVideo(subida: SubidaPendiente?, disponible: Boolean, modelo: EmpresasNubeViewModel) {
    var titulo by rememberSaveable { mutableStateOf("") }
    var descripcion by rememberSaveable { mutableStateOf("") }
    val selector = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) modelo.subirVideo(uri, titulo, descripcion)
    }
    PanelEditorial {
        Text("Subir vídeo", style = MaterialTheme.typography.titleMedium)
        Text("MP4 de hasta 20 MB. Se analiza antes de publicarse.", style = MaterialTheme.typography.bodySmall)
        if (subida != null) {
            AvisoEditorial("Subida pendiente: «${subida.titulo}». Si se cortó, reintenta: no se duplicará.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = disponible, onClick = modelo::reintentarSubida) { Text("Reintentar subida") }
                TextButton(enabled = disponible, onClick = modelo::descartarSubida) { Text("Descartar") }
            }
        } else {
            OutlinedTextField(titulo, { titulo = it.take(200) }, Modifier.fillMaxWidth(), label = { Text("Título") }, singleLine = true)
            OutlinedTextField(descripcion, { descripcion = it.take(2000) }, Modifier.fillMaxWidth(), label = { Text("Descripción (opcional)") })
            Button(enabled = disponible && titulo.isNotBlank(), onClick = { selector.launch(arrayOf(TIPO_MP4)) }) { Text("Elegir vídeo y subir") }
        }
    }
}

/** Reproduce con Media3 la URL temporal que autoriza Ktor; no se guarda en el dispositivo. */
@Composable
private fun ReproductorNube(video: VideoEmpresa, url: String, volver: () -> Unit) {
    val context = LocalContext.current
    val reproductor = remember(url) { ExoPlayer.Builder(context).build() }
    var error by remember(url) { mutableStateOf(false) }
    BackHandler(onBack = volver)
    LaunchedEffect(url) {
        reproductor.setMediaItem(MediaItem.fromUri(url))
        reproductor.prepare()
        reproductor.play()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { reproductor.pause() }
    DisposableEffect(reproductor) {
        val eventos = object : Player.Listener {
            override fun onPlayerError(fallo: PlaybackException) { error = true }
        }
        reproductor.addListener(eventos)
        onDispose {
            reproductor.removeListener(eventos)
            reproductor.release()
        }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = volver) { Text("Volver") }
        TituloEditorial(video.titulo, video.descripcion)
        AndroidView(factory = { ctx -> PlayerView(ctx).apply { player = reproductor } },
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f))
        if (error) {
            AvisoEditorial("No se pudo reproducir el vídeo. El enlace temporal puede haber caducado: vuelve y pulsa Reproducir.", error = true)
        }
    }
}

// ── Recursos ──

private fun LazyListScope.recursos(estado: EstadoEmpresas, disponible: Boolean, modelo: EmpresasNubeViewModel) {
    if (estado.gestiona) item { NuevoRecurso(disponible, modelo) }
    if (estado.recursos.isEmpty()) item { EstadoEditorial("No hay recursos.") }
    items(estado.recursos, key = { it.id }) { recurso ->
        val ambito = rememberCoroutineScope()
        val uri = LocalUriHandler.current
        PanelEditorial {
            Text(recurso.titulo, style = MaterialTheme.typography.titleMedium)
            Text(when (recurso.tipo) { "pdf" -> "PDF"; "image" -> "Imagen"; else -> "Enlace" } +
                (recurso.tamano?.let { " · ${(it + 1023) / 1024} KB" } ?: ""), style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = disponible, onClick = { ambito.launch { modelo.abrirRecurso(recurso)?.let(uri::openUri) } }) { Text("Abrir") }
                if (estado.gestiona) TextButton(enabled = disponible, onClick = { modelo.borrarRecurso(recurso) }) { Text("Borrar") }
            }
        }
    }
}

@Composable
private fun NuevoRecurso(disponible: Boolean, modelo: EmpresasNubeViewModel) {
    var titulo by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    val selector = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { elegido ->
        if (elegido != null) { modelo.subirRecurso(titulo, elegido); titulo = "" }
    }
    PanelEditorial {
        Text("Añadir recurso", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(titulo, { titulo = it.take(200) }, Modifier.fillMaxWidth(), label = { Text("Título") }, singleLine = true)
        OutlinedTextField(url, { url = it.trim().take(2048) }, Modifier.fillMaxWidth(), label = { Text("Enlace HTTPS") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = disponible && titulo.isNotBlank() && url.startsWith("https://"),
                onClick = { modelo.crearEnlace(titulo, url); titulo = ""; url = "" }) { Text("Añadir enlace") }
            OutlinedButton(enabled = disponible && titulo.isNotBlank(),
                onClick = { selector.launch(arrayOf(TIPO_PDF, "image/png", "image/jpeg")) }) { Text("Subir archivo") }
        }
        Text("PDF, PNG o JPEG de hasta 5 MiB.", style = MaterialTheme.typography.bodySmall)
    }
}
