package com.example.nexora.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val etiquetaAviso = mapOf(
    "company_invitation" to "Invitación", "certificate_issued" to "Certificado", "community_comment" to "Comunidad",
)

/** Bandeja de avisos de la app, guardada en Supabase. */
@Composable
internal fun PantallaAvisosNube(modelo: PerfilNubeViewModel, cuenta: CuentaNubeViewModel) {
    val estado by modelo.estado.collectAsStateWithLifecycle()
    val operacion by modelo.operacion.collectAsStateWithLifecycle()
    val disponible = !operacion.ocupado
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(vertical = 12.dp)) {
        item {
            TituloEditorial("Avisos", if (estado.sinLeer == 0) "Estás al día." else "${estado.sinLeer} sin leer.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !estado.soloSinLeer, enabled = disponible, onClick = { modelo.filtrarSinLeer(false) },
                    label = { Text("Todos") })
                FilterChip(selected = estado.soloSinLeer, enabled = disponible, onClick = { modelo.filtrarSinLeer(true) },
                    label = { Text("Sin leer") })
                TextButton(enabled = disponible, onClick = modelo::recargarAvisos) { Text("Actualizar") }
            }
            if (estado.sinLeer > 0) {
                TextButton(enabled = disponible, onClick = modelo::marcarTodos) { Text("Marcar todos como leídos") }
            }
            BloqueOperacion(modelo, cuenta)
        }
        if (estado.avisos.isEmpty() && disponible && operacion.error == null) {
            item { EstadoEditorial("No hay avisos.", "Aquí verás invitaciones, certificados y actividad de la comunidad.") }
        }
        items(estado.avisos, key = { it.id }) { aviso ->
            PanelEditorial(color = if (aviso.leido) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.primaryContainer) {
                Text("${etiquetaAviso[aviso.tipo] ?: "Aviso"} · ${aviso.fecha.take(10)}" + if (aviso.leido) "" else " · Nuevo",
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(aviso.titulo, style = MaterialTheme.typography.titleMedium)
                Text(aviso.texto)
                if (aviso.tipo == "company_invitation") {
                    Text("Acepta o rechaza la invitación en Perfil.", style = MaterialTheme.typography.bodySmall)
                }
                if (!aviso.leido) TextButton(enabled = disponible, onClick = { modelo.marcarLeido(aviso) }) { Text("Marcar como leído") }
            }
        }
        if (estado.hayMas) item { OutlinedButton(enabled = disponible, onClick = modelo::masAvisos) { Text("Cargar más") } }
    }
}
