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
import com.example.nexora.data.LeccionFormacion
import com.example.nexora.data.Recurso
import kotlinx.coroutines.launch

@Composable
fun PantallaCurso(cursoId: Int, viewModel: NexoraViewModel, volver: () -> Unit, abrirExamen: () -> Unit) {
    val cursoActual by viewModel.cursoActual.collectAsStateWithLifecycle()
    val curso = cursoActual?.takeIf { it.id == cursoId }
    val formacion by remember(viewModel, cursoId) { viewModel.formacionPorCurso(cursoId) }
        .collectAsStateWithLifecycle(initialValue = null)
    val examen by remember(viewModel, cursoId) { viewModel.examenPorCurso(cursoId) }
        .collectAsStateWithLifecycle(initialValue = null)
    val aprobado by remember(viewModel, cursoId) { viewModel.examenAprobado(cursoId) }
        .collectAsStateWithLifecycle(initialValue = false)
    val seleccion by viewModel.leccionActual.collectAsStateWithLifecycle()
    val modulos = remember(formacion) {
        formacion?.map { modulo ->
            modulo.copy(lecciones = modulo.lecciones.sortedWith(compareBy({ it.leccion.orden }, { it.leccion.id })))
        }
    }
    val lecciones = remember(modulos) { modulos.orEmpty().flatMap { it.lecciones } }
    val leccionActiva = seleccion ?: lecciones.firstOrNull()?.leccion?.id
    val examenHabilitado = examen != null && lecciones.isNotEmpty() && lecciones.all { it.leccion.completada }
    val estadoLista = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var recursoAbiertoId by rememberSaveable(cursoId) { mutableStateOf<Int?>(null) }

    LaunchedEffect(cursoId) { viewModel.seleccionarCurso(cursoId) }

    Scaffold(topBar = {
        BarraEditorial("Curso", volver) {
            if (examenHabilitado) TextButton(onClick = abrirExamen) { Text("Ir al examen") }
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.anchoEditorial(),
                state = estadoLista,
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
                    item { TituloEditorial("Módulos") }
                    when {
                        modulos == null -> item { EstadoEditorial("Cargando módulos…") }
                        modulos.isEmpty() -> item { EstadoEditorial("Aún no hay módulos en este curso") }
                        else -> {
                            // La cabecera, el progreso y el título preceden al primer módulo.
                            var siguienteIndice = 3
                            modulos.forEach { modulo ->
                                item(key = "modulo-${modulo.modulo.id}") { TituloEditorial(modulo.modulo.titulo) }
                                val inicioLecciones = siguienteIndice + 1
                                if (modulo.lecciones.isEmpty()) {
                                    item(key = "modulo-vacio-${modulo.modulo.id}") {
                                        EstadoEditorial("Aún no hay lecciones en este módulo")
                                    }
                                }
                                itemsIndexed(modulo.lecciones, key = { _, fila -> fila.leccion.id }) { index, fila ->
                                    FilaLeccion(
                                        fila,
                                        activa = leccionActiva == fila.leccion.id,
                                        seleccionar = {
                                            viewModel.cambiarLeccion(fila.leccion.id)
                                            if (fila.detalle != null || fila.recursos.isNotEmpty()) {
                                                scope.launch { estadoLista.scrollToItem(inicioLecciones + index) }
                                            }
                                        },
                                        completar = { viewModel.completarLeccion(fila.leccion.id, cursoId) },
                                        abrirMaterial = { recursoAbiertoId = it.id }
                                    )
                                }
                                siguienteIndice = inicioLecciones + modulo.lecciones.size.coerceAtLeast(1)
                            }
                        }
                    }
                    examen?.let { prueba ->
                        item(key = "examen-final") {
                            PanelEditorial {
                                TituloEditorial("Examen final")
                                Text("${prueba.preguntas.size} preguntas · ${prueba.examen.minimoAciertos} aciertos para aprobar")
                                if (aprobado) Text("Examen aprobado")
                                if (!examenHabilitado) Text("Completa las lecciones para acceder al examen.")
                                Button(onClick = abrirExamen, enabled = examenHabilitado, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text("Abrir examen final")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    lecciones.asSequence().flatMap { it.recursos.asSequence() }
        .firstOrNull { it.recurso.id == recursoAbiertoId }?.recurso?.let { recurso ->
            LectorMaterial(recurso) { recursoAbiertoId = null }
        }
}

@Composable
private fun FilaLeccion(
    fila: LeccionFormacion,
    activa: Boolean,
    seleccionar: () -> Unit,
    completar: () -> Unit,
    abrirMaterial: (Recurso) -> Unit
) {
    val leccion = fila.leccion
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
        if (activa) {
            ContenidoLeccion(fila, abrirMaterial)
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

@Composable
private fun ContenidoLeccion(fila: LeccionFormacion, abrirMaterial: (Recurso) -> Unit) {
    fila.detalle?.let { contenido ->
        SeccionLeccion("Objetivo", contenido.objetivo)
        SeccionLeccion("Explicación", contenido.explicacion)
        SeccionLeccion("Ejemplo", contenido.ejemplo)
        SeccionLeccion("Actividad", contenido.actividad)
    }
    if (fila.recursos.isNotEmpty()) {
        Text("Recursos de la actividad", style = MaterialTheme.typography.titleMedium)
    }
    fila.recursos.sortedBy { it.enlace.orden }.forEach { (uso, recurso) ->
        Column {
            Text(if (uso.obligatorio) "Obligatorio" else "Opcional", style = MaterialTheme.typography.labelLarge)
            Text(uso.indicacion, style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(
                onClick = { abrirMaterial(recurso) },
                enabled = recurso.contenido != null,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(if (recurso.contenido != null) "Abrir ${recurso.titulo}" else recurso.titulo)
            }
        }
    }
    fila.detalle?.let { SeccionLeccion("Resultado esperado", it.resultado) }
}

@Composable
private fun SeccionLeccion(titulo: String, texto: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(titulo, style = MaterialTheme.typography.titleMedium)
        Text(texto, style = MaterialTheme.typography.bodyLarge)
    }
}
