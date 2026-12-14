package com.example.nexora

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.nexora.ui.ETIQUETA_CARGA
import com.example.nexora.ui.IndicadorCargaCentrado
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * El indicador depende del estado de carga de la pantalla, no de que un bloque de la lista siga
 * compuesto o visible.
 */
@RunWith(AndroidJUnit4::class)
class CargaCentradaTest {
    @get:Rule val regla = createComposeRule()

    @Test
    fun siguePresenteAunqueUnBloqueSalgaDeComposicion() {
        var bloqueVisible by mutableStateOf(true)
        regla.setContent {
            IndicadorCargaCentrado(ocupado = true) {
                if (bloqueVisible) Text("Bloque A")
                Text("Bloque B")
            }
        }
        regla.onNodeWithTag(ETIQUETA_CARGA).assertIsDisplayed()
        bloqueVisible = false
        regla.waitForIdle()
        regla.onNodeWithTag(ETIQUETA_CARGA).assertIsDisplayed()
    }

    @Test
    fun siguePresenteAlDesplazarLaLista() {
        regla.setContent {
            IndicadorCargaCentrado(ocupado = true) {
                LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState()) {
                    item { Text("Bloque de operación") }
                    items(200) { Text("Fila $it") }
                }
            }
        }
        regla.onNodeWithTag(ETIQUETA_CARGA).assertIsDisplayed()
        regla.onNodeWithText("Bloque de operación").assertIsDisplayed()
        regla.onNode(hasScrollAction()).performScrollToIndex(150)
        regla.onNodeWithTag(ETIQUETA_CARGA).assertIsDisplayed()
        regla.onNodeWithContentDescription("Cargando").assertIsDisplayed()
    }

    @Test
    fun noQuedaIndicadorAlVolverAtrasDuranteLaCarga() {
        var pantalla by mutableStateOf("detalle")
        regla.setContent {
            // Cada pantalla observa su propio estado: la anterior no estaba cargando.
            if (pantalla == "detalle") IndicadorCargaCentrado(ocupado = true) { Text("Detalle") }
            else IndicadorCargaCentrado(ocupado = false) { Text("Inicio") }
        }
        regla.onNodeWithTag(ETIQUETA_CARGA).assertIsDisplayed()
        pantalla = "inicio"
        regla.waitForIdle()
        regla.onNodeWithText("Inicio").assertIsDisplayed()
        regla.onNodeWithTag(ETIQUETA_CARGA).assertDoesNotExist()
    }
}
