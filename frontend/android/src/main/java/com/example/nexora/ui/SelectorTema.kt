package com.example.nexora.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.example.nexora.data.TemaApp

/** Tema actual y cómo cambiarlo. MainActivity lo proporciona; sin él, el selector no se muestra. */
internal class ControlTema(val tema: TemaApp, val cambiar: (TemaApp) -> Unit)

internal val LocalControlTema = staticCompositionLocalOf<ControlTema?> { null }

/** Sección «Apariencia» de Perfil: el cambio se aplica al momento y se recuerda en este dispositivo. */
@Composable
internal fun SelectorTema() {
    val control = LocalControlTema.current ?: return
    SeccionEditorial("Apariencia", principal = false, descripcion = "Elige el tema de Nexora en este dispositivo.") {
        Column(Modifier.selectableGroup()) {
            TemaApp.entries.forEach { tema ->
                FilaOpcionRadio(control.tema == tema, habilitada = true, etiqueta = tema.etiqueta) { control.cambiar(tema) }
            }
        }
    }
}
