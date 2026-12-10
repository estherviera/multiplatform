package com.example.nexora.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexora.data.Curso
import com.example.nexora.data.Empresa

@Composable
fun PantallaExplorar(
    viewModel: NexoraViewModel,
    abrirEmpresa: (String) -> Unit,
    abrirCurso: (Int) -> Unit
) {
    val empresas by viewModel.empresas.collectAsStateWithLifecycle(initialValue = null)
    val cursosEnProgreso by viewModel.cursosEnProgreso.collectAsStateWithLifecycle(initialValue = emptyList())

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.anchoEditorial(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                CabeceraEditorial("Explorar", "Descubre cursos y recursos en tus comunidades de aprendizaje.")
            }
            item { TituloEditorial("Comunidades destacadas") }
            item {
                val comunidades = empresas
                when {
                    comunidades == null -> EstadoEditorial("Cargando comunidades…")
                    comunidades.isEmpty() -> EstadoEditorial("Aún no hay comunidades")
                    else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(comunidades, key = { it.id }) { empresa ->
                            TarjetaEmpresa(empresa, { abrirEmpresa(empresa.id) }, Modifier.width(240.dp))
                        }
                    }
                }
            }
            if (cursosEnProgreso.isNotEmpty()) {
                item { TituloEditorial("Continúa aprendiendo") }
                items(cursosEnProgreso.take(3), key = { it.id }) { curso ->
                    TarjetaCurso(curso, onClick = { abrirCurso(curso.id) })
                }
            }
        }
    }
}

@Composable
fun TarjetaEmpresa(empresa: Empresa, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colores = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        onClick = onClick,
        color = colores.surface,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, colores.outlineVariant)
    ) {
        Column(
            Modifier.drawBehind { drawRect(colores.primary, size = Size(3.dp.toPx(), size.height)) }.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                if (empresa.emoji.isNotBlank()) {
                    Text(empresa.emoji, modifier = Modifier.clearAndSetSemantics { })
                }
                Text(empresa.categoria, style = MaterialTheme.typography.labelLarge, color = colores.primary)
            }
            Text(empresa.nombre, style = MaterialTheme.typography.titleLarge)
            Text(
                empresa.descripcion, style = MaterialTheme.typography.bodyMedium, color = colores.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "${empresa.miembros} miembros",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    color = colores.onSurfaceVariant
                )
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = colores.primary)
            }
        }
    }
}

@Composable
fun TarjetaCurso(curso: Curso, onClick: () -> Unit) {
    val colores = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        color = colores.surface,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, colores.outlineVariant)
    ) {
        Column(
            Modifier.drawBehind { drawRect(colores.primary, size = Size(3.dp.toPx(), size.height)) }.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (curso.emoji.isNotBlank()) {
                    Text(curso.emoji, modifier = Modifier.clearAndSetSemantics { })
                }
                Text(curso.titulo, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = colores.primary)
            }
            if (curso.descripcion.isNotBlank()) {
                Text(
                    curso.descripcion, style = MaterialTheme.typography.bodyMedium, color = colores.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            ProgresoEditorial(curso.progreso)
        }
    }
}
