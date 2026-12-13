package com.example.nexora.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexora.data.FundamentosUx
import com.example.nexora.data.Leccion
import kotlinx.coroutines.launch

@Composable
fun PantallaCurso(cursoId: Int, viewModel: NexoraViewModel, volver: () -> Unit) {
    val cursoActual by viewModel.cursoActual.collectAsStateWithLifecycle()
    val curso = cursoActual?.takeIf { it.id == cursoId }
    val lecciones by remember(viewModel, cursoId) { viewModel.leccionesPorCurso(cursoId) }
        .collectAsStateWithLifecycle(initialValue = null)
    val indiceLeccion by viewModel.leccionActual.collectAsStateWithLifecycle()
    val esCursoUx = cursoId == FundamentosUx.CURSO_ID
    var seleccionUx by rememberSaveable(cursoId) { mutableStateOf<Int?>(null) }
    val listaEstado = rememberLazyListState()
    val snackbar = remember { SnackbarHostState() }
    val corrutinas = rememberCoroutineScope()

    LaunchedEffect(cursoId) { viewModel.seleccionarCurso(cursoId) }

    Scaffold(
        topBar = { BarraEditorial("Curso", volver) },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.anchoEditorial(),
                state = listaEstado,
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
                    val primeraPendiente = lista?.indexOfFirst { !it.completada } ?: -1
                    when {
                        lista == null -> item { EstadoEditorial("Cargando lecciones…") }
                        lista.isEmpty() -> item { EstadoEditorial("Aún no hay lecciones en este curso") }
                        else -> itemsIndexed(lista, key = { _, leccion -> leccion.id }) { index, leccion ->
                            val bloqueada = esCursoUx && !leccion.completada && index > primeraPendiente
                            val activa = if (esCursoUx) {
                                !bloqueada && leccion.id == (seleccionUx ?: lista.getOrNull(primeraPendiente)?.id)
                            } else indiceLeccion == index
                            FilaLeccion(
                                leccion,
                                activa = activa,
                                bloqueada = bloqueada,
                                seleccionar = {
                                    if (esCursoUx) seleccionUx = leccion.id else viewModel.cambiarLeccion(index)
                                },
                                completar = { respuestas, alGuardar ->
                                    viewModel.completarLeccion(leccion.id, cursoId, respuestas) { guardado ->
                                        alGuardar(guardado)
                                        if (guardado && esCursoUx) {
                                            val siguiente = lista.indices.firstOrNull {
                                                it > index && !lista[it].completada
                                            }
                                            seleccionUx = siguiente?.let { lista[it].id } ?: leccion.id
                                            corrutinas.launch {
                                                siguiente?.let { listaEstado.animateScrollToItem(it + 3) }
                                                val resultado = respuestas?.let {
                                                    FundamentosUx.material(leccion)?.aciertos(it)
                                                }
                                                val mensaje = resultado?.let { "Lección completada. Aciertos: $it de 3." }
                                                    ?: "Lección completada."
                                                snackbar.showSnackbar(mensaje)
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilaLeccion(
    leccion: Leccion,
    activa: Boolean,
    bloqueada: Boolean,
    seleccionar: () -> Unit,
    completar: (List<Int>?, (Boolean) -> Unit) -> Unit
) {
    val colores = MaterialTheme.colorScheme
    val material = FundamentosUx.material(leccion)
    PanelEditorial(color = if (activa) colores.primaryContainer else colores.surface) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = !bloqueada, onClick = seleccionar)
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
                    when {
                        leccion.completada -> "Completada"
                        bloqueada -> "Bloqueada · completa la lección anterior"
                        else -> "Pendiente"
                    },
                    color = colores.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        if (activa && material != null) {
            AccionesMaterialUx(leccion.titulo, material, leccion.completada) { respuestas, alGuardar ->
                completar(respuestas, alGuardar)
            }
        } else if (activa && !leccion.completada) {
            Button(
                onClick = { completar(null) {} },
                modifier = Modifier.heightIn(min = 48.dp),
                shape = MaterialTheme.shapes.small
            ) {
                Text("Completar lección")
            }
        }
    }
}
