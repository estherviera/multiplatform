package com.example.nexora.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexora.data.Video
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PantallaInicio(
    videoViewModel: VideoViewModel,
    abrirVideo: (Int) -> Unit,
    irASubir: () -> Unit,
    irAPerfil: () -> Unit
) {
    val videos by videoViewModel.videos.collectAsStateWithLifecycle(initialValue = null)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { MarcaNexora() },
                actions = {
                    IconButton(onClick = irAPerfil) {
                        Icon(Icons.Default.Person, contentDescription = "Perfil")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = irASubir,
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("Subir vídeo") }
            )
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.anchoEditorial(),
                contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item { CabeceraEditorial("Vídeos") }
                val lista = videos
                when {
                    lista == null -> item { EstadoEditorial("Cargando vídeos…") }
                    lista.isEmpty() -> item { EstadoEditorial("Aún no hay vídeos", "Pulsa Subir vídeo para añadir el primero.") }
                    else -> items(lista, key = { it.id }) { video ->
                        TarjetaVideo(video, alPulsar = { abrirVideo(video.id) })
                    }
                }
            }
        }
    }
}

@Composable
fun TarjetaVideo(video: Video, alPulsar: () -> Unit) {
    val colores = MaterialTheme.colorScheme
    val fecha = android.text.format.DateFormat.getDateFormat(LocalContext.current).format(Date(video.fecha))
    Surface(
        modifier = Modifier.fillMaxWidth(),
        onClick = alPulsar,
        color = colores.surface,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, colores.outlineVariant)
    ) {
        Row(
            Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(color = colores.primaryContainer, shape = MaterialTheme.shapes.small) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = colores.primary)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(video.titulo, style = MaterialTheme.typography.titleLarge)
                if (video.descripcion.isNotBlank()) {
                    Text(video.descripcion, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    "${video.autorNombre} · $fecha",
                    style = MaterialTheme.typography.bodySmall,
                    color = colores.onSurfaceVariant
                )
            }
        }
    }
}
