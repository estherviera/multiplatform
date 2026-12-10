package com.example.nexora.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexora.data.Leccion

@Composable
fun PantallaCurso(cursoId: Int, viewModel: NexoraViewModel, volver: () -> Unit) {
    val cursoActual by viewModel.cursoActual.collectAsStateWithLifecycle()
    val curso = cursoActual?.takeIf { it.id == cursoId }
    val lecciones by remember(viewModel, cursoId) { viewModel.leccionesPorCurso(cursoId) }
        .collectAsStateWithLifecycle(initialValue = null)
    val indiceLeccion by viewModel.leccionActual.collectAsStateWithLifecycle()

    LaunchedEffect(cursoId) { viewModel.seleccionarCurso(cursoId) }

    Scaffold(topBar = { BarraEditorial("Curso", volver) }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.anchoEditorial(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (curso == null) {
                    item { EstadoEditorial("Cargando curso…") }
                } else {
                    item { CabeceraEditorial(curso.titulo, curso.descripcion) }
                    item {
                        PanelEditorial(color = MaterialTheme.colorScheme.primaryContainer) {
                            Text("Progreso del curso", style = MaterialTheme.typography.titleMedium)
                            ProgresoEditorial(curso.progreso)
                        }
                    }
                    item { TituloEditorial("Lecciones") }
                    val lista = lecciones
                    when {
                        lista == null -> item { EstadoEditorial("Cargando lecciones…") }
                        lista.isEmpty() -> item { EstadoEditorial("Aún no hay lecciones en este curso") }
                        else -> itemsIndexed(lista, key = { _, leccion -> leccion.id }) { index, leccion ->
                            FilaLeccion(
                                leccion,
                                activa = indiceLeccion == index,
                                seleccionar = { viewModel.cambiarLeccion(index) },
                                completar = { viewModel.completarLeccion(leccion.id, cursoId) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilaLeccion(leccion: Leccion, activa: Boolean, seleccionar: () -> Unit, completar: () -> Unit) {
    val colores = MaterialTheme.colorScheme
    PanelEditorial(color = if (activa) colores.primaryContainer else colores.surface) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = seleccionar)
                .semantics { selected = activa }.heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(color = if (activa) colores.primary else colores.surfaceVariant, shape = MaterialTheme.shapes.extraSmall) {
                Box(Modifier.sizeIn(minWidth = 34.dp, minHeight = 34.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                    if (leccion.completada) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(19.dp))
                    } else {
                        Text("${leccion.orden}", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Column(Modifier.weight(1f)) {
                Text(leccion.titulo, style = MaterialTheme.typography.titleMedium)
                Text(
                    if (leccion.completada) "Completada" else "Pendiente",
                    color = colores.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        if (activa && !leccion.completada) {
            Button(
                onClick = completar,
                modifier = Modifier.heightIn(min = 48.dp),
                shape = MaterialTheme.shapes.small
            ) {
                Text("Completar lección")
            }
        }
    }
}
