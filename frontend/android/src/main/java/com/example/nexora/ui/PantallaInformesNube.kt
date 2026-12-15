@file:OptIn(ExperimentalLayoutApi::class)

package com.example.nexora.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

private val etiquetaOrigen = mapOf("free" to "Gratis", "purchase" to "Compra", "invitation" to "Invitación")

/** Resumen de la empresa, progreso por curso y registro de auditoría para organizadores. */
@Composable
internal fun PantallaInformesNube(cuenta: CuentaNubeViewModel, usuarioId: String, modelo: InformesNubeViewModel = viewModel()) {
    ConCargaCentrada(modelo, cuenta) { ContenidoInformes(cuenta, usuarioId, modelo) }
}

@Composable
private fun ContenidoInformes(cuenta: CuentaNubeViewModel, usuarioId: String, modelo: InformesNubeViewModel) {
    val estado by modelo.estado.collectAsStateWithLifecycle()
    val operacion by modelo.operacion.collectAsStateWithLifecycle()
    val disponible = !operacion.ocupado
    LaunchedEffect(usuarioId) { modelo.cargar() }
    BackHandler(estado.curso != null || estado.verAuditoria) {
        if (estado.curso != null) modelo.curso(null) else modelo.auditoria(false)
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
        item { BloqueOperacion(modelo, cuenta) }
        if (estado.cargado && estado.empresas.isEmpty()) item { EstadoEditorial("Solo los organizadores de una empresa ven sus informes.") }
        if (estado.empresas.size > 1) item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                estado.empresas.forEach { e -> FilterChip(estado.empresa?.id == e.id, { modelo.elegir(e) }, { Text(e.nombre) }, enabled = disponible) }
            }
        }
        val resumen = estado.resumen ?: return@LazyColumn
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!estado.verAuditoria, { modelo.auditoria(false) }, { Text("Informes") }, enabled = disponible)
                FilterChip(estado.verAuditoria, { modelo.auditoria(true) }, { Text("Auditoría") }, enabled = disponible)
            }
        }
        if (estado.verAuditoria) {
            if (estado.auditoria.isEmpty()) item { EstadoEditorial("No hay eventos.") }
            items(estado.auditoria, key = { it.id }) { e ->
                PanelEditorial {
                    Text(e.accion, style = MaterialTheme.typography.titleMedium)
                    MetadatosEditorial(listOfNotNull(e.fecha.take(19).replace('T', ' '), e.resultado, e.objetivo,
                        e.actor?.let { "cuenta ${it.take(8)}" }))
                }
            }
            if (estado.auditoriaHayMas) item { OutlinedButton(enabled = disponible, onClick = modelo::masAuditoria) { Text("Más eventos") } }
            return@LazyColumn
        }
        val curso = estado.curso
        if (curso != null) {
            item {
                TextButton(onClick = { modelo.curso(null) }) { Text("Volver al resumen") }
                TituloEditorial(curso.titulo, "${curso.matriculas} matrículas · ${curso.completadas} completadas · progreso medio ${curso.progreso} %")
            }
            if (estado.alumnos.isEmpty()) item { EstadoEditorial("Sin alumnos matriculados.") }
            items(estado.alumnos) { a ->
                PanelEditorial {
                    Text(a.nombre, style = MaterialTheme.typography.titleMedium)
                    ProgresoEditorial(a.progreso, etiqueta = "Progreso de ${a.nombre}")
                    MetadatosEditorial(listOfNotNull(
                        "${a.completadas}/${a.total} lecciones", etiquetaOrigen[a.origen] ?: a.origen,
                        "${a.aprobados} ejercicios aprobados en ${a.intentos} intentos", a.mejorNota?.let { "mejor media $it %" },
                    ))
                }
            }
            if (estado.alumnosHayMas) item { OutlinedButton(enabled = disponible, onClick = modelo::masAlumnos) { Text("Más alumnos") } }
            return@LazyColumn
        }
        item {
            PanelEditorial {
                Text(estado.empresa?.nombre.orEmpty(), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                Text("${resumen.cursos} cursos: ${resumen.publicados} publicados, ${resumen.borradores} borradores, ${resumen.archivados} archivados",
                    style = MaterialTheme.typography.bodyLarge)
                MetadatosEditorial(listOf("${resumen.matriculas} matrículas", "${resumen.activos} alumnos activos", "${resumen.completadas} completadas"))
                ProgresoEditorial(resumen.progreso, etiqueta = "Progreso medio de la empresa")
            }
        }
        if (resumen.porCurso.isNotEmpty()) item { SubtituloEditorial("Progreso por curso", grande = true) }
        items(resumen.porCurso, key = { it.id }) { c ->
            TarjetaEditorial(enabled = disponible, onClick = { modelo.curso(c) }) {
                Text(c.titulo, style = MaterialTheme.typography.titleMedium)
                MetadatosEditorial(listOfNotNull("${c.matriculas} matrículas", "progreso ${c.progreso} %", c.nota?.let { "nota $it %" }))
            }
        }
    }
}
