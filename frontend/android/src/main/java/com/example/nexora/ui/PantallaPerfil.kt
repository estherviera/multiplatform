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
    alCerrarSesion: () -> Unit
) {
    val usuario by authViewModel.usuario.collectAsStateWithLifecycle()
    val videos by videoViewModel.videos.collectAsStateWithLifecycle(initialValue = emptyList())
    val misVideos = videos.count { it.autorEmail == usuario?.email }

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
                    Text("Vídeos subidos: $misVideos", style = MaterialTheme.typography.bodyLarge)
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
