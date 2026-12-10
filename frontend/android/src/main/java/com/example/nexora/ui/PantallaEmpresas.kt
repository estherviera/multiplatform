package com.example.nexora.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun PantallaEmpresas(viewModel: NexoraViewModel, abrirEmpresa: (String) -> Unit) {
    val empresas by viewModel.empresas.collectAsStateWithLifecycle(initialValue = null)
    var busqueda by rememberSaveable { mutableStateOf("") }

    val empresasFiltradas = empresas.orEmpty().filter {
        it.nombre.contains(busqueda, ignoreCase = true) || it.categoria.contains(busqueda, ignoreCase = true)
    }

    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(300.dp),
            modifier = Modifier.anchoEditorial(),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                CabeceraEditorial("Comunidades", "Encuentra comunidades por nombre o categoría.")
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                OutlinedTextField(
                    value = busqueda,
                    onValueChange = { busqueda = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Buscar comunidades") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true
                )
            }
            if (empresasFiltradas.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    when {
                        empresas == null -> EstadoEditorial("Cargando comunidades…")
                        busqueda.isNotEmpty() -> EstadoEditorial("Sin resultados", "Prueba con otro nombre o categoría.")
                        else -> EstadoEditorial("Aún no hay comunidades")
                    }
                }
            }
            items(empresasFiltradas, key = { it.id }) { empresa ->
                TarjetaEmpresa(empresa, onClick = { abrirEmpresa(empresa.id) })
            }
        }
    }
}
