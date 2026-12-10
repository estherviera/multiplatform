package com.example.nexora.ui

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import java.io.File

@Composable
fun PantallaReproductor(
    videoViewModel: VideoViewModel,
    authViewModel: AuthViewModel,
    videoId: Int,
    volver: () -> Unit
) {
    val videos by videoViewModel.videos.collectAsStateWithLifecycle(initialValue = null)
    val usuario by authViewModel.usuario.collectAsStateWithLifecycle()
    val video = videos?.find { it.id == videoId }
    val context = LocalContext.current

    // Creamos el reproductor (ExoPlayer) una sola vez
    val reproductor = remember { ExoPlayer.Builder(context).build() }
    var errorReproduccion by remember(videoId) { mutableStateOf(false) }

    // Cuando ya tenemos el vídeo, le decimos al reproductor qué archivo tiene que reproducir
    LaunchedEffect(video?.rutaArchivo) {
        errorReproduccion = false
        if (video != null) {
            reproductor.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(video.rutaArchivo))))
            reproductor.prepare()
            reproductor.play()
        }
    }

    // Callback del ciclo de vida: si la app pasa a segundo plano (onStop) pausamos el vídeo
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        reproductor.pause()
    }

    // Cuando salimos de la pantalla liberamos el reproductor
    DisposableEffect(reproductor) {
        val eventos = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                errorReproduccion = true
            }
        }
        reproductor.addListener(eventos)
        onDispose {
            reproductor.removeListener(eventos)
            reproductor.release()
        }
    }

    Scaffold(
        topBar = {
            BarraEditorial(
                titulo = "Vídeo",
                volver = volver,
                acciones = {
                    // Solo quien ha subido el vídeo puede borrarlo
                    if (video != null && video.autorEmail == usuario?.email) {
                        IconButton(onClick = {
                            videoViewModel.borrarVideo(video)
                            volver()
                        }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Borrar vídeo")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                Modifier.anchoEditorial().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when {
                    videos == null -> EstadoEditorial("Cargando vídeo…")
                    video == null -> EstadoEditorial("Vídeo no disponible")
                    else -> {
                        TituloEditorial(video.titulo, "Subido por ${video.autorNombre}")
                        AndroidView(
                            factory = { ctx -> PlayerView(ctx).apply { player = reproductor } },
                            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                        )
                        if (errorReproduccion) {
                            AvisoEditorial("No se pudo reproducir el vídeo.", error = true)
                            OutlinedButton(
                                onClick = {
                                    errorReproduccion = false
                                    reproductor.prepare()
                                    reproductor.play()
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("Reintentar")
                            }
                        }
                        if (video.descripcion.isNotBlank()) {
                            PanelEditorial {
                                Text(video.descripcion, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
            }
        }
    }
}
