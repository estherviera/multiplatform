package com.example.nexora.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun PantallaPerfil(
    authViewModel: AuthViewModel,
    videoViewModel: VideoViewModel,
    volver: () -> Unit,
    alCerrarSesion: () -> Unit,
    subirVideo: () -> Unit,
    abrirVideo: (Int) -> Unit
) {
    val usuario by authViewModel.usuario.collectAsStateWithLifecycle()
    val videos by videoViewModel.videos.collectAsStateWithLifecycle(initialValue = emptyList())
    val misVideos = videos.filter { it.autorEmail == usuario?.email }

    Scaffold(topBar = { BarraEditorial("Mi perfil", volver) }) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                usuario?.let { CabeceraEditorial(it.nombre, it.email, "Cuenta local") }
                PanelEditorial {
                    Text("Actividad", style = MaterialTheme.typography.titleLarge)
                    Text("Vídeos subidos: ${misVideos.size}", style = MaterialTheme.typography.bodyLarge)
                    misVideos.forEach { video ->
                        TextButton(onClick = { abrirVideo(video.id) }) { Text("▶ ${video.titulo}") }
                    }
                    Button(
                        onClick = subirVideo,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text("Subir un vídeo")
                    }
                }
                OutlinedButton(
                    onClick = alCerrarSesion,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.small
                ) {
                    Text("Cerrar sesión")
                }
            }
        }
    }
}
