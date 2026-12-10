package com.example.nexora.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun PantallaMisCursos(viewModel: NexoraViewModel, abrirCurso: (Int) -> Unit) {
    val cursosEnProgreso by viewModel.cursosEnProgreso.collectAsStateWithLifecycle(initialValue = null)

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.anchoEditorial(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { TituloEditorial("Mis cursos", "Retoma un curso y consulta tu progreso.") }
            val cursos = cursosEnProgreso
            when {
                cursos == null -> item { EstadoEditorial("Cargando tus cursos…") }
                cursos.isEmpty() -> item {
                    EstadoEditorial(
                        "Aún no has empezado ningún curso",
                        "Abre un curso en Comunidades y completa una lección para verlo aquí."
                    )
                }
                else -> items(cursos, key = { it.id }) { curso ->
                    TarjetaCurso(curso, onClick = { abrirCurso(curso.id) })
                }
            }
        }
    }
}
