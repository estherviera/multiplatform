package com.example.nexora.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.example.nexora.data.Recurso

@Composable
internal fun LectorMaterial(material: Recurso, cerrar: () -> Unit) {
    val contenido = material.contenido ?: return
    val uriHandler = LocalUriHandler.current
    var errorEnlace by remember(material.id) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = cerrar,
        title = { Text(material.titulo) },
        text = {
            SelectionContainer {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    contenido.split("\n\n").forEach { parrafo ->
                        if ('┌' in parrafo) {
                            Text(parrafo, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        } else {
                            Text(parrafo, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    material.url?.let { url ->
                        TextButton(onClick = {
                            errorEnlace = runCatching { uriHandler.openUri(url) }.isFailure
                        }) { Text("Abrir fuente original") }
                    }
                    if (errorEnlace) Text("No se pudo abrir la fuente en el navegador.")
                }
            }
        },
        confirmButton = { TextButton(onClick = cerrar) { Text("Cerrar recurso") } }
    )
}
