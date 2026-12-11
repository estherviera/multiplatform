package com.example.nexora.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun PantallaSubir(videoViewModel: VideoViewModel, authViewModel: AuthViewModel, volver: () -> Unit) {
    var titulo by rememberSaveable { mutableStateOf("") }
    var descripcion by rememberSaveable { mutableStateOf("") }
    var videoElegido by remember { mutableStateOf<Uri?>(null) }
    val usuario by authViewModel.usuario.collectAsStateWithLifecycle()
    val subiendo by videoViewModel.subiendo.collectAsStateWithLifecycle()
    val mensaje by videoViewModel.mensaje.collectAsStateWithLifecycle()

    val selectorDeVideo = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        videoElegido = uri
    }
    LaunchedEffect(Unit) { videoViewModel.limpiarMensaje() }

    Scaffold(topBar = { BarraEditorial("Vídeos", volver) }) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                CabeceraEditorial("Subir vídeo", "Elige un vídeo de la galería y añade un título.")
                PanelEditorial {
                    OutlinedButton(
                        onClick = { selectorDeVideo.launch("video/*") },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(if (videoElegido == null) "Elegir vídeo de la galería" else "Cambiar vídeo elegido")
                    }
                    OutlinedTextField(
                        value = titulo,
                        onValueChange = { titulo = it },
                        label = { Text("Título") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = descripcion,
                        onValueChange = { descripcion = it },
                        label = { Text("Descripción") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            val uri = videoElegido
                            val autor = usuario
                            if (uri != null && autor != null) {
                                videoViewModel.subirVideo(uri, titulo, descripcion, autor)
                                videoElegido = null
                                titulo = ""
                                descripcion = ""
                            }
                        },
                        enabled = videoElegido != null && !subiendo,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text("Guardar vídeo")
                    }
                }
                if (subiendo) {
                    PanelEditorial {
                        Text("Guardando el vídeo…")
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                mensaje?.let { AvisoEditorial(it, error = it.startsWith("Error") || it.startsWith("Ponle")) }
            }
        }
    }
}
