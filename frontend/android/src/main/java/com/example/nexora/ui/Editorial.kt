package com.example.nexora.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.nexora.ui.theme.*

internal fun Modifier.anchoEditorial() = widthIn(max = 920.dp).fillMaxWidth()

@Composable
internal fun MarcaNexora(abrirMenu: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = abrirMenu) {
            Surface(color = Pino, contentColor = Ambar, shape = MaterialTheme.shapes.extraSmall) {
                Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Menu, contentDescription = "Abrir menú", modifier = Modifier.size(20.dp))
                }
            }
        }
        Text("Nexora", style = MaterialTheme.typography.titleLarge)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BarraEditorial(
    titulo: String,
    volver: () -> Unit,
    acciones: @Composable RowScope.() -> Unit = {}
) {
    TopAppBar(
        title = { Text(titulo, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            IconButton(onClick = volver) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
            }
        },
        actions = acciones,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
    )
}

@Composable
internal fun CabeceraEditorial(titulo: String, descripcion: String? = null, etiqueta: String? = null) {
    Surface(color = Pino, contentColor = Papel, shape = MaterialTheme.shapes.small) {
        Column(Modifier.fillMaxWidth()) {
            HorizontalDivider(thickness = 4.dp, color = Ambar)
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                if (!etiqueta.isNullOrBlank()) {
                    Text(etiqueta, style = MaterialTheme.typography.labelLarge, color = Ambar)
                }
                Text(titulo, style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() })
                if (!descripcion.isNullOrBlank()) {
                    Text(descripcion, style = MaterialTheme.typography.bodyLarge, color = TextoSobrePino)
                }
            }
        }
    }
}

@Composable
internal fun TituloEditorial(titulo: String, descripcion: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(titulo, modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
        if (!descripcion.isNullOrBlank()) {
            Text(descripcion, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun PanelEditorial(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surface,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = color,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
internal fun EstadoEditorial(titulo: String, descripcion: String? = null) {
    PanelEditorial {
        Text(titulo, style = MaterialTheme.typography.titleMedium)
        if (descripcion != null) {
            Text(descripcion, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun AvisoEditorial(texto: String, error: Boolean = false) {
    val colores = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        color = if (error) colores.errorContainer else colores.primaryContainer,
        contentColor = if (error) colores.onErrorContainer else colores.onPrimaryContainer,
        shape = MaterialTheme.shapes.small
    ) {
        Text(texto, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun ProgresoEditorial(progreso: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("$progreso % completado", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        LinearProgressIndicator(
            progress = { progreso / 100f },
            modifier = Modifier.fillMaxWidth(),
            trackColor = MaterialTheme.colorScheme.primaryContainer
        )
    }
}
