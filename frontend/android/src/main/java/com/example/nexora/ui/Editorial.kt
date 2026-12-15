package com.example.nexora.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.nexora.ui.theme.*

internal fun Modifier.anchoEditorial() = widthIn(max = 920.dp).fillMaxWidth()

@Composable
internal fun MarcaNexora(abrirMenu: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = abrirMenu) {
            // En modo oscuro el sello Pino se funde con la barra: un borde marca su contorno.
            val oscuro = MaterialTheme.colorScheme.background.luminance() < 0.5f
            Surface(
                color = Pino, contentColor = Ambar, shape = MaterialTheme.shapes.extraSmall,
                border = if (oscuro) BorderStroke(1.dp, MaterialTheme.colorScheme.outline) else null
            ) {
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
    // La cabecera conserva los colores de marca; en modo oscuro un borde la separa del fondo.
    val oscuro = MaterialTheme.colorScheme.background.luminance() < 0.5f
    Surface(
        color = Pino, contentColor = Papel, shape = MaterialTheme.shapes.small,
        border = if (oscuro) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null
    ) {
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

/** Variante visual de un aviso. Cada una lleva icono y colores del tema con contraste AA. */
internal enum class TipoAviso { Info, Aviso, Error, Exito }

/**
 * Aviso con texto, icono decorativo y fondo diferenciado. [anunciar] activa la región viva: déjalo
 * activo solo para mensajes que cambian; los avisos estáticos lo desactivan para no repetir anuncios.
 */
@Composable
internal fun AvisoEditorial(
    texto: String,
    error: Boolean = false,
    tipo: TipoAviso = if (error) TipoAviso.Error else TipoAviso.Info,
    anunciar: Boolean = true,
) {
    val colores = MaterialTheme.colorScheme
    val (fondo, tinta) = when (tipo) {
        TipoAviso.Info -> colores.primaryContainer to colores.onPrimaryContainer
        TipoAviso.Aviso -> colores.tertiaryContainer to colores.onTertiaryContainer
        TipoAviso.Error -> colores.errorContainer to colores.onErrorContainer
        TipoAviso.Exito -> colores.primaryContainer to colores.onPrimaryContainer
    }
    val icono = when (tipo) {
        TipoAviso.Info -> Icons.Default.Info
        TipoAviso.Aviso, TipoAviso.Error -> Icons.Default.Warning
        TipoAviso.Exito -> Icons.Default.CheckCircle
    }
    Surface(
        modifier = Modifier.fillMaxWidth().then(if (anunciar) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
        color = fondo,
        contentColor = tinta,
        shape = MaterialTheme.shapes.small
    ) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icono, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(texto, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * Barra de progreso con una sola lectura para TalkBack: «[etiqueta], N % completado».
 * El texto visible y la barra no se anuncian por separado.
 */
@Composable
internal fun ProgresoEditorial(progreso: Int, etiqueta: String = "Progreso del curso") {
    Column(
        Modifier.clearAndSetSemantics {
            contentDescription = etiqueta
            stateDescription = "$progreso % completado"
            progressBarRangeInfo = ProgressBarRangeInfo(progreso.coerceIn(0, 100) / 100f, 0f..1f)
        },
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("$progreso % completado", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        LinearProgressIndicator(
            progress = { progreso / 100f },
            modifier = Modifier.fillMaxWidth(),
            trackColor = MaterialTheme.colorScheme.primaryContainer
        )
    }
}

/** Sección de una pantalla: separador discreto, título con semántica de encabezado y contenido espaciado. */
@Composable
internal fun SeccionEditorial(
    titulo: String,
    modifier: Modifier = Modifier,
    descripcion: String? = null,
    principal: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                titulo,
                modifier = Modifier.semantics { heading() },
                style = if (principal) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium
            )
            if (!descripcion.isNullOrBlank()) {
                Text(descripcion, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        content()
    }
}

/** Título de módulo o subsección, con semántica de encabezado. [grande] solo para el primer nivel de contenido. */
@Composable
internal fun SubtituloEditorial(texto: String, modifier: Modifier = Modifier, grande: Boolean = false) {
    Text(
        texto,
        modifier = modifier.padding(top = 8.dp, bottom = 4.dp).semantics { heading() },
        style = if (grande) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium
    )
}

/** Tono de una etiqueta de estado: el texto siempre lo nombra, el color solo lo refuerza. */
internal enum class TonoEstado { Positivo, Neutro, Negativo, Aviso }

/** Tono visual de un estado guardado en el servidor. Solo presentación: no cambia ninguna regla. */
internal fun tonoDeEstado(clave: String): TonoEstado = when (clave) {
    "published", "active", "accepted" -> TonoEstado.Positivo
    "archived", "suspended", "disabled", "revoked", "expired" -> TonoEstado.Negativo
    else -> TonoEstado.Neutro
}

@Composable
internal fun EtiquetaEstado(texto: String, tono: TonoEstado = TonoEstado.Neutro, icono: ImageVector? = null) {
    val colores = MaterialTheme.colorScheme
    val (fondo, tinta) = when (tono) {
        TonoEstado.Positivo -> colores.primaryContainer to colores.onPrimaryContainer
        TonoEstado.Neutro -> colores.surface to colores.onSurfaceVariant
        TonoEstado.Negativo -> colores.errorContainer to colores.onErrorContainer
        TonoEstado.Aviso -> colores.tertiaryContainer to colores.onTertiaryContainer
    }
    Surface(
        color = fondo,
        contentColor = tinta,
        shape = MaterialTheme.shapes.extraSmall,
        border = if (tono == TonoEstado.Neutro) BorderStroke(1.dp, colores.outline) else null
    ) {
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icono != null) Icon(icono, contentDescription = null, modifier = Modifier.size(14.dp))
            Text(texto, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/**
 * Información secundaria (fechas, cantidades, responsables). Cada dato es un texto propio que puede
 * pasar a la línea siguiente; el separador «·» es decorativo y TalkBack no lo lee.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MetadatosEditorial(partes: List<String>, modifier: Modifier = Modifier) {
    val visibles = partes.filter { it.isNotBlank() }
    if (visibles.isEmpty()) return
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        visibles.forEachIndexed { indice, parte ->
            if (indice > 0) {
                Text("·", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(parte, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Opción de selección única: toda la fila es pulsable (mínimo 48 dp) y se anuncia como botón de opción.
 * Debe ir dentro de un contenedor con selectableGroup().
 */
@Composable
internal fun FilaOpcionRadio(seleccionada: Boolean, habilitada: Boolean, etiqueta: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected = seleccionada, enabled = habilitada, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        RadioButton(selected = seleccionada, onClick = null, enabled = habilitada)
        Text(etiqueta, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    }
}

/** Tarjeta pulsable para filas de listas de gestión. Conserva el callback y la disponibilidad del control al que sustituye. */
@Composable
internal fun TarjetaEditorial(onClick: () -> Unit, enabled: Boolean, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/**
 * Acción que quita, revoca, suspende o archiva. Usa el color de error y un nombre accesible que
 * identifica el elemento afectado; el texto visible y la acción son los del botón original.
 */
@Composable
internal fun AccionDestructiva(
    texto: String,
    descripcion: String,
    enabled: Boolean = true,
    contorno: Boolean = false,
    onClick: () -> Unit
) {
    val error = MaterialTheme.colorScheme.error
    val nombre = Modifier.semantics { contentDescription = descripcion }
    if (contorno) {
        OutlinedButton(
            onClick = onClick, enabled = enabled, modifier = nombre,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = error),
            border = BorderStroke(1.dp, if (enabled) error else MaterialTheme.colorScheme.outlineVariant)
        ) { Text(texto) }
    } else {
        TextButton(onClick = onClick, enabled = enabled, modifier = nombre,
            colors = ButtonDefaults.textButtonColors(contentColor = error)) { Text(texto) }
    }
}
