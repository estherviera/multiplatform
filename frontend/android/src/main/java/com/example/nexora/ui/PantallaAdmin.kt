package com.example.nexora.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexora.data.Empresa

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PantallaAdmin(viewModel: NexoraViewModel) {
    val empresas by viewModel.empresas.collectAsStateWithLifecycle(initialValue = null)
    val mensaje by viewModel.mensaje.collectAsStateWithLifecycle()
    var empresaCurso by rememberSaveable { mutableStateOf("") }
    var tituloCurso by rememberSaveable { mutableStateOf("") }
    var descripcionCurso by rememberSaveable { mutableStateOf("") }
    var emojiCurso by rememberSaveable { mutableStateOf("📘") }
    var empresaRecurso by rememberSaveable { mutableStateOf("") }
    var tituloRecurso by rememberSaveable { mutableStateOf("") }
    var tipoRecurso by rememberSaveable { mutableStateOf("pdf") }
    var tamanoRecurso by rememberSaveable { mutableStateOf("") }
    var pestana by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(viewModel) { viewModel.limpiarMensaje() }

    Box(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            TituloEditorial("Administración", "Gestiona los cursos y recursos locales de las comunidades.")
            HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.primary)
            PrimaryTabRow(selectedTabIndex = pestana, containerColor = MaterialTheme.colorScheme.background) {
                Tab(selected = pestana == 0, onClick = { pestana = 0 }, text = { Text("Curso") })
                Tab(selected = pestana == 1, onClick = { pestana = 1 }, text = { Text("Recurso") })
                Tab(selected = pestana == 2, onClick = { pestana = 2 }, text = { Text("Lección") })
            }
            mensaje?.takeIf { it.isNotEmpty() }?.let { AvisoEditorial(it) }

            val comunidades = empresas
            if (comunidades == null) {
                EstadoEditorial("Cargando comunidades…")
            } else if (pestana == 0) {
                PanelEditorial {
                    Text("Nuevo curso", style = MaterialTheme.typography.titleLarge)
                    SelectorComunidad(comunidades, empresaCurso) { empresaCurso = it }
                    OutlinedTextField(
                        value = tituloCurso,
                        onValueChange = { tituloCurso = it },
                        label = { Text("Título del curso") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = descripcionCurso,
                        onValueChange = { descripcionCurso = it },
                        label = { Text("Descripción") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2
                    )
                    OutlinedTextField(
                        value = emojiCurso,
                        onValueChange = { emojiCurso = it },
                        label = { Text("Emoji") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            viewModel.crearCurso(empresaCurso, tituloCurso, descripcionCurso, emojiCurso)
                            tituloCurso = ""
                            descripcionCurso = ""
                            emojiCurso = "📘"
                        },
                        enabled = empresaCurso.isNotEmpty() && tituloCurso.isNotEmpty(),
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text("Crear curso")
                    }
                }
            } else if (pestana == 2) {
                FormularioLeccion(viewModel)
            } else {
                PanelEditorial {
                    Text("Nuevo recurso", style = MaterialTheme.typography.titleLarge)
                    SelectorComunidad(comunidades, empresaRecurso) { empresaRecurso = it }
                    OutlinedTextField(
                        value = tituloRecurso,
                        onValueChange = { tituloRecurso = it },
                        label = { Text("Título del recurso") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = tipoRecurso,
                        onValueChange = { tipoRecurso = it },
                        label = { Text("Tipo (pdf, video, enlace)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = tamanoRecurso,
                        onValueChange = { tamanoRecurso = it },
                        label = { Text("Tamaño (ej. 2,4 MB)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            viewModel.crearRecurso(empresaRecurso, tituloRecurso, tipoRecurso, tamanoRecurso)
                            tituloRecurso = ""
                            tipoRecurso = "pdf"
                            tamanoRecurso = ""
                        },
                        enabled = empresaRecurso.isNotEmpty() && tituloRecurso.isNotEmpty(),
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text("Crear recurso")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FormularioLeccion(viewModel: NexoraViewModel) {
    val cursos by viewModel.cursos.collectAsStateWithLifecycle(initialValue = emptyList())
    var cursoId by rememberSaveable { mutableIntStateOf(0) }
    var titulo by rememberSaveable { mutableStateOf("") }
    var expandido by remember { mutableStateOf(false) }

    PanelEditorial {
        Text("Nueva lección", style = MaterialTheme.typography.titleLarge)
        ExposedDropdownMenuBox(expanded = expandido, onExpandedChange = { expandido = it }) {
            OutlinedTextField(
                value = cursos.find { it.id == cursoId }?.titulo.orEmpty(),
                onValueChange = {},
                readOnly = true,
                label = { Text("Curso") },
                enabled = cursos.isNotEmpty(),
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expandido) },
                modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, cursos.isNotEmpty())
                    .fillMaxWidth(),
                singleLine = true
            )
            ExposedDropdownMenu(expanded = expandido, onDismissRequest = { expandido = false }) {
                cursos.forEach { curso ->
                    DropdownMenuItem(
                        text = { Text(curso.titulo) },
                        onClick = {
                            cursoId = curso.id
                            expandido = false
                        }
                    )
                }
            }
        }
        OutlinedTextField(
            value = titulo,
            onValueChange = { titulo = it },
            label = { Text("Título de la lección") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        Button(
            onClick = {
                viewModel.crearLeccion(cursoId, titulo)
                titulo = ""
            },
            enabled = cursoId != 0 && titulo.isNotBlank(),
            modifier = Modifier.heightIn(min = 48.dp),
            shape = MaterialTheme.shapes.small
        ) {
            Text("Añadir lección")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectorComunidad(empresas: List<Empresa>, seleccion: String, elegir: (String) -> Unit) {
    var expandido by remember { mutableStateOf(false) }

    ExposedDropdownMenuBox(expanded = expandido, onExpandedChange = { expandido = it }) {
        OutlinedTextField(
            value = empresas.find { it.id == seleccion }?.nombre.orEmpty(),
            onValueChange = {},
            readOnly = true,
            label = { Text("Comunidad") },
            enabled = empresas.isNotEmpty(),
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expandido) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, empresas.isNotEmpty())
                .fillMaxWidth(),
            singleLine = true
        )
        ExposedDropdownMenu(expanded = expandido, onDismissRequest = { expandido = false }) {
            empresas.forEach { empresa ->
                DropdownMenuItem(
                    text = { Text(empresa.nombre) },
                    onClick = {
                        elegir(empresa.id)
                        expandido = false
                    }
                )
            }
        }
    }
    if (empresas.isEmpty()) {
        Text("Aún no hay comunidades disponibles.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
