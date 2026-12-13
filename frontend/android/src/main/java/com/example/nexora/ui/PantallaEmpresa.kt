package com.example.nexora.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexora.data.Publicacion
import com.example.nexora.data.Recurso
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PantallaEmpresa(
    empresaId: String,
    viewModel: NexoraViewModel,
    abrirCurso: (Int) -> Unit,
    volver: () -> Unit
) {
    val empresaActual by viewModel.empresaActual.collectAsStateWithLifecycle()
    val empresa = empresaActual?.takeIf { it.id == empresaId }
    val cursos by remember(viewModel, empresaId) { viewModel.cursosPorEmpresa(empresaId) }
        .collectAsStateWithLifecycle(initialValue = null)
    val recursos by remember(viewModel, empresaId) { viewModel.recursosPorEmpresa(empresaId) }
        .collectAsStateWithLifecycle(initialValue = null)
    val publicaciones by remember(viewModel, empresaId) { viewModel.publicacionesPorEmpresa(empresaId) }
        .collectAsStateWithLifecycle(initialValue = null)
    var pestanaSeleccionada by rememberSaveable(empresaId) { mutableIntStateOf(0) }
    var recursoAbiertoId by rememberSaveable(empresaId) { mutableStateOf<Int?>(null) }
    val pestanas = listOf("Cursos", "Recursos", "Comunidad", "Miembros")

    LaunchedEffect(empresaId) { viewModel.seleccionarEmpresa(empresaId) }

    Scaffold(topBar = { BarraEditorial("Comunidad", volver) }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.anchoEditorial(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    if (empresa == null) {
                        EstadoEditorial("Cargando comunidad…")
                    } else {
                        CabeceraEditorial(empresa.nombre, empresa.descripcion, empresa.categoria)
                    }
                }
                item {
                    PrimaryScrollableTabRow(
                        selectedTabIndex = pestanaSeleccionada,
                        edgePadding = 0.dp,
                        containerColor = MaterialTheme.colorScheme.background
                    ) {
                        pestanas.forEachIndexed { index, titulo ->
                            Tab(
                                selected = pestanaSeleccionada == index,
                                onClick = { pestanaSeleccionada = index },
                                text = { Text(titulo) }
                            )
                        }
                    }
                }
                when (pestanaSeleccionada) {
                    0 -> {
                        val lista = cursos
                        when {
                            lista == null -> item { EstadoEditorial("Cargando cursos…") }
                            lista.isEmpty() -> item { EstadoEditorial("Aún no hay cursos disponibles") }
                            else -> items(lista, key = { "curso-${it.id}" }) { curso ->
                                TarjetaCurso(curso, onClick = { abrirCurso(curso.id) })
                            }
                        }
                    }
                    1 -> {
                        val lista = recursos
                        when {
                            lista == null -> item { EstadoEditorial("Cargando recursos…") }
                            lista.isEmpty() -> item { EstadoEditorial("No hay recursos disponibles") }
                            else -> items(lista.sortedBy { it.contenido == null }, key = { "recurso-${it.id}" }) {
                                FichaRecurso(it) { recursoAbiertoId = it.id }
                            }
                        }
                    }
                    2 -> {
                        val lista = publicaciones
                        when {
                            lista == null -> item { EstadoEditorial("Cargando publicaciones…") }
                            lista.isEmpty() -> item { EstadoEditorial("Aún no hay publicaciones") }
                            else -> items(lista, key = { "publicacion-${it.id}" }) { FichaPublicacion(it) }
                        }
                    }
                    3 -> empresa?.let { item { TituloEditorial("${it.miembros} miembros") } }
                }
            }
        }
    }
    recursos.orEmpty().firstOrNull { it.id == recursoAbiertoId }?.let { recurso ->
        LectorMaterial(recurso) { recursoAbiertoId = null }
    }
}

@Composable
private fun FichaRecurso(recurso: Recurso, abrir: () -> Unit) {
    PanelEditorial {
        if (recurso.contenido != null) {
            OutlinedButton(onClick = abrir, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Abrir ${recurso.titulo}")
            }
        } else {
            Text(recurso.titulo, style = MaterialTheme.typography.titleLarge)
        }
        Text(
            "${recurso.tipo} · ${recurso.tamano}",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun FichaPublicacion(publicacion: Publicacion) {
    val fecha = android.text.format.DateFormat.getDateFormat(LocalContext.current).format(Date(publicacion.fecha))
    PanelEditorial {
        Text("${publicacion.autor} · $fecha", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(publicacion.titulo, style = MaterialTheme.typography.titleLarge)
        Text(publicacion.texto, style = MaterialTheme.typography.bodyLarge)
        Text("${publicacion.likes} Me gusta", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
