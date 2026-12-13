package com.example.nexora.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexora.data.IntentoConRespuestas
import com.example.nexora.data.PreguntaConOpciones
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
internal fun PantallaExamen(cursoId: Int, viewModel: NexoraViewModel, volver: () -> Unit) {
    val examenes by remember(viewModel, cursoId) { viewModel.examenPorCurso(cursoId).map { listOfNotNull(it) } }
        .collectAsStateWithLifecycle(initialValue = null)
    val historial by remember(viewModel, cursoId) { viewModel.ultimoIntentoExamen(cursoId).map { listOfNotNull(it) } }
        .collectAsStateWithLifecycle(initialValue = null)
    val habilitado by remember(viewModel, cursoId) { viewModel.cursoCompletado(cursoId) }
        .collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()
    val lista = rememberLazyListState()
    val examen = examenes?.singleOrNull()
    val preguntas = remember(examen) { examen?.preguntas.orEmpty().sortedBy { it.pregunta.orden } }
    val ultimo = historial?.singleOrNull()
    var elecciones by rememberSaveable(cursoId) { mutableStateOf(IntArray(0)) }
    var reintentando by rememberSaveable(cursoId) { mutableStateOf(false) }
    var enviando by remember(cursoId) { mutableStateOf(false) }
    var error by remember(cursoId) { mutableStateOf(false) }

    LaunchedEffect(ultimo?.intento?.id, reintentando) {
        if (ultimo != null && !reintentando) lista.scrollToItem(0)
    }

    Scaffold(topBar = { BarraEditorial("Examen final", volver) }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.anchoEditorial(),
                state = lista,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when {
                    examenes == null || historial == null -> item { EstadoEditorial("Cargando examen…") }
                    examen == null || preguntas.isEmpty() -> item { EstadoEditorial("Este curso no tiene examen disponible.") }
                    ultimo != null && !reintentando -> {
                        item {
                            ResultadoExamen(ultimo, examen.examen.minimoAciertos, habilitado) {
                                elecciones = IntArray(0)
                                error = false
                                reintentando = true
                                scope.launch { lista.scrollToItem(0) }
                            }
                        }
                        val respuestas = ultimo.respuestas.associate { it.preguntaId to it.opcion }
                        itemsIndexed(preguntas, key = { _, pregunta -> pregunta.pregunta.id }) { index, pregunta ->
                            RevisionPregunta(index + 1, pregunta, respuestas[pregunta.pregunta.id])
                        }
                    }
                    !habilitado -> item { EstadoEditorial("Completa las lecciones para acceder al examen.") }
                    else -> {
                        item {
                            CabeceraEditorial(
                                "Comprueba lo que aprendiste",
                                "Elige una respuesta por pregunta. Necesitas ${examen.examen.minimoAciertos} de ${preguntas.size} aciertos."
                            )
                        }
                        itemsIndexed(preguntas, key = { _, pregunta -> pregunta.pregunta.id }) { index, pregunta ->
                            OpcionesPregunta(index + 1, pregunta, elecciones.getOrNull(index), !enviando) { orden ->
                                elecciones = IntArray(preguntas.size) { elecciones.getOrNull(it) ?: -1 }.apply {
                                    this[index] = orden
                                }
                            }
                        }
                        item {
                            val contestadas = elecciones.count { it >= 0 }
                            PanelEditorial {
                                Text("$contestadas de ${preguntas.size} respondidas")
                                if (error) AvisoEditorial("No se pudo guardar el intento. Tus respuestas siguen en pantalla.", error = true)
                                Button(
                                    enabled = !enviando && contestadas == preguntas.size,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    onClick = entregar@{
                                        if (enviando) return@entregar
                                        val respuestas = preguntas.mapIndexed { index, pregunta ->
                                            pregunta.pregunta.id to elecciones[index]
                                        }.toMap()
                                        enviando = true
                                        error = false
                                        scope.launch {
                                            try {
                                                viewModel.entregarExamen(cursoId, respuestas)
                                                reintentando = false
                                                elecciones = IntArray(0)
                                            } catch (cancelacion: CancellationException) {
                                                throw cancelacion
                                            } catch (_: Exception) {
                                                error = true
                                            } finally {
                                                enviando = false
                                            }
                                        }
                                    }
                                ) { Text(if (enviando) "Guardando…" else "Entregar examen") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OpcionesPregunta(
    numero: Int, item: PreguntaConOpciones, elegida: Int?, habilitado: Boolean, elegir: (Int) -> Unit
) {
    PanelEditorial {
        TituloEditorial("$numero. ${item.pregunta.enunciado}")
        Column(Modifier.selectableGroup()) {
            item.opciones.sortedBy { it.orden }.forEach { opcion ->
                val seleccionada = opcion.orden == elegida
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                        selected = seleccionada, enabled = habilitado, role = Role.RadioButton, onClick = { elegir(opcion.orden) }
                    ).padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = seleccionada, onClick = null, enabled = habilitado)
                    Text(opcion.texto, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
private fun ResultadoExamen(resultado: IntentoConRespuestas, minimo: Int, habilitado: Boolean, repetir: () -> Unit) {
    val intento = resultado.intento
    PanelEditorial {
        TituloEditorial(if (intento.aprobado) "Último intento aprobado" else "Último intento sin aprobar")
        Text("${intento.aciertos} de ${intento.total} aciertos · mínimo $minimo")
        Button(onClick = repetir, enabled = habilitado, modifier = Modifier.heightIn(min = 48.dp)) { Text("Repetir examen") }
    }
}

@Composable
private fun RevisionPregunta(numero: Int, item: PreguntaConOpciones, elegida: Int?) {
    val correcta = item.pregunta.correcta
    PanelEditorial {
        TituloEditorial("$numero. ${item.pregunta.enunciado}")
        Text(if (elegida == correcta) "Correcta" else "Incorrecta", style = MaterialTheme.typography.titleMedium)
        item.opciones.firstOrNull { it.orden == elegida }?.let { Text("Tu respuesta · ${it.texto}") }
        item.opciones.firstOrNull { it.orden == correcta }?.let { Text("Respuesta correcta · ${it.texto}") }
        Text(item.pregunta.explicacion)
    }
}
