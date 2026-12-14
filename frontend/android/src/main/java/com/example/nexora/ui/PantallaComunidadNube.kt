package com.example.nexora.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexora.data.motivosDenuncia

/** Comunidad del curso y, en la otra sección, la conversación con el tutor. */
@Composable
internal fun PantallaComunidadNube(
    modelo: ComunidadNubeViewModel, cuenta: CuentaNubeViewModel, usuarioId: String, soloTutor: Boolean,
) {
    val estado by modelo.estado.collectAsStateWithLifecycle()
    val operacion by modelo.operacion.collectAsStateWithLifecycle()
    val disponible = !operacion.ocupado
    var tutor by rememberSaveable { mutableStateOf(soloTutor) }
    LaunchedEffect(tutor) { if (tutor) modelo.cargarConversaciones() }
    BackHandler(estado.hilo != null || estado.conversacion != null) {
        if (estado.conversacion != null) modelo.cerrarConversacion() else modelo.cerrarHilo()
    }
    val conversacion = estado.conversacion
    if (conversacion != null) {
        ChatTutor(modelo, cuenta, usuarioId)
        return
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
        if (!soloTutor) item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!tutor, { tutor = false }, { Text("Comunidad") })
                FilterChip(tutor, { tutor = true }, { Text("Tutor") })
            }
        }
        item { BloqueOperacion(modelo, cuenta) }
        if (tutor) {
            if (!soloTutor && estado.cursoId != null) item {
                PanelEditorial {
                    Text("Pregunta al tutor de «${estado.cursoTitulo}»", style = MaterialTheme.typography.titleMedium)
                    Text("La conversación es privada entre tú y el formador.", style = MaterialTheme.typography.bodySmall)
                    Button(enabled = disponible, onClick = modelo::hablarConTutor) { Text("Abrir conversación") }
                }
            }
            val lista = estado.conversaciones.filter { soloTutor || it.cursoId == estado.cursoId }
            item { Text("Conversaciones", style = MaterialTheme.typography.titleMedium) }
            if (lista.isEmpty()) item { Text("No hay conversaciones.") }
            items(lista, key = { it.id }) { c ->
                OutlinedButton(enabled = disponible, onClick = { modelo.abrirConversacion(c) }, modifier = Modifier.fillMaxWidth()) {
                    Text((if (c.alumno == usuarioId) "Con tu tutor" else "Con un alumno") +
                        (c.ultimaFecha?.let { " · ${it.take(10)}" } ?: "") + if (c.sinLeer > 0) " · ${c.sinLeer} sin leer" else "")
                }
            }
            return@LazyColumn
        }
        val hilo = estado.hilo
        if (hilo != null) {
            item { TextButton(onClick = modelo::cerrarHilo) { Text("Volver a la comunidad") } }
            item {
                TarjetaEntrada(hilo.entrada, estado.moderador, usuarioId, disponible, null,
                    { modelo.reaccionar(hilo.entrada, it) }, { modelo.borrar(hilo.entrada) }, { m, d -> modelo.denunciar(hilo.entrada, m, d) })
            }
            items(hilo.comentarios, key = { "c-${it.id}" }) { c ->
                TarjetaEntrada(c, estado.moderador, usuarioId, disponible, null,
                    { modelo.reaccionar(c, it) }, { modelo.borrar(c) }, { m, d -> modelo.denunciar(c, m, d) })
            }
            if (hilo.escribe) item {
                var texto by rememberSaveable(hilo.entrada.id) { mutableStateOf("") }
                OutlinedTextField(texto, { texto = it.take(5000) }, Modifier.fillMaxWidth(), label = { Text("Comentario") }, minLines = 2)
                Button(enabled = disponible && texto.isNotBlank(), onClick = { modelo.comentar(texto); texto = "" }) { Text("Comentar") }
            }
            return@LazyColumn
        }
        item {
            var titulo by rememberSaveable { mutableStateOf("") }
            var texto by rememberSaveable { mutableStateOf("") }
            PanelEditorial {
                Text("Nueva pregunta o aporte", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(titulo, { titulo = it.take(200) }, Modifier.fillMaxWidth(), label = { Text("Título") }, singleLine = true)
                OutlinedTextField(texto, { texto = it.take(10_000) }, Modifier.fillMaxWidth(), label = { Text("Texto") }, minLines = 2)
                Button(enabled = disponible && titulo.isNotBlank() && texto.isNotBlank(), onClick = {
                    modelo.publicar(titulo, texto); titulo = ""; texto = ""
                }) { Text("Publicar") }
            }
        }
        if (estado.denuncias.isNotEmpty()) {
            item { Text("Denuncias pendientes", style = MaterialTheme.typography.titleMedium) }
            items(estado.denuncias, key = { "d-${it.id}" }) { denuncia ->
                PanelEditorial {
                    Text((motivosDenuncia.toMap()[denuncia.motivo] ?: denuncia.motivo) + (denuncia.detalle?.let { ": $it" } ?: ""))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = disponible, onClick = { modelo.resolver(denuncia, true) }) { Text("Retirar contenido") }
                        TextButton(enabled = disponible, onClick = { modelo.resolver(denuncia, false) }) { Text("Descartar") }
                    }
                }
            }
        }
        if (estado.entradas.isEmpty()) item { EstadoEditorial("Aún no hay publicaciones.", "Abre la conversación del curso.") }
        items(estado.entradas, key = { it.id }) { e ->
            TarjetaEntrada(e, estado.moderador, usuarioId, disponible, { modelo.abrirHilo(e) },
                { modelo.reaccionar(e, it) }, { modelo.borrar(e) }, { m, d -> modelo.denunciar(e, m, d) })
        }
        if (estado.siguiente != null) item { OutlinedButton(enabled = disponible, onClick = modelo::mas) { Text("Ver más") } }
    }
}

@Composable
private fun ChatTutor(modelo: ComunidadNubeViewModel, cuenta: CuentaNubeViewModel, usuarioId: String) {
    val estado by modelo.estado.collectAsStateWithLifecycle()
    val operacion by modelo.operacion.collectAsStateWithLifecycle()
    var texto by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = modelo::cerrarConversacion) { Text("Volver") }
            Text(if (estado.enDirecto) "En directo" else "Sin conexión en directo", style = MaterialTheme.typography.labelLarge,
                color = if (estado.enDirecto) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        BloqueOperacion(modelo, cuenta)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp), reverseLayout = true) {
            items(estado.mensajes.asReversed(), key = { it.seq }) { m ->
                val propio = m.autor == usuarioId
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (propio) Arrangement.End else Arrangement.Start) {
                    PanelEditorial(Modifier.padding(start = if (propio) 48.dp else 0.dp, end = if (propio) 0.dp else 48.dp),
                        color = if (propio) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface) {
                        Text(m.texto)
                        Text(m.fecha.take(16).replace('T', ' '), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            if (estado.mensajes.isEmpty()) item { Text("Escribe el primer mensaje.") }
        }
        if (estado.escribe) {
            OutlinedTextField(texto, { texto = it.take(5000) }, Modifier.fillMaxWidth(), label = { Text("Mensaje") }, minLines = 1)
            Button(enabled = !operacion.ocupado && texto.isNotBlank(), onClick = { modelo.enviar(texto); texto = "" }) { Text("Enviar") }
        } else {
            Text("La conversación es de solo lectura.", style = MaterialTheme.typography.bodySmall)
        }
    }
}
