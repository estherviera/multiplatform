package com.example.nexora

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.nexora.data.CursoFundamentosUxUi
import com.example.nexora.data.MaterialUxUi
import com.example.nexora.ui.theme.NexoraTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CursoFundamentosUxUiInstrumentedTest {
    @get:Rule
    val escenario = ActivityScenarioRule(ComponentActivity::class.java)

    @Test
    fun elCatalogoAbreElCursoYCadaActividadAbreSusMateriales() {
        escenario.scenario.onActivity { activity ->
            activity.setContent {
                NexoraTheme { AppPrincipal(viewModel(), viewModel(), viewModel(), alCerrarSesion = {}) }
            }
        }
        pulsar("Pixel Academy")
        pulsar(CursoFundamentosUxUi.titulo)

        CursoFundamentosUxUi.lecciones.forEach { leccion ->
            pulsar(leccion.titulo, desplazar = true)
            leccion.recursos.forEach { uso ->
                pulsar("Abrir ${uso.material.titulo}", desplazar = true)
                esperarNodo(uso.material.titulo)
                pulsar("Cerrar recurso")
            }
        }

        pulsar("Volver")
        pulsar("Recursos")
        val material = MaterialUxUi.PreguntasUxUi
        pulsar("Abrir ${material.titulo}", desplazar = true)
        esperarNodo(material.titulo)
        pulsar("Cerrar recurso")

        pulsar("Cursos")
        pulsar("Diseño visual para marcas", desplazar = true)
        esperarNodo("Contenido del curso")
        esperarNodo("Principios visuales")
    }

    private fun pulsar(texto: String, desplazar: Boolean = false) {
        val nodo = esperarNodo(texto, desplazar)
        val control = generateSequence(nodo) { it.parent }.firstOrNull { it.isClickable && it.isEnabled }
        assertTrue("No se pudo pulsar $texto", control?.performAction(AccessibilityAction.ACTION_CLICK.id) == true)
    }

    private fun esperarNodo(texto: String, desplazar: Boolean = false): AccessibilityNodeInfo {
        val automatizacion = InstrumentationRegistry.getInstrumentation().uiAutomation
        val limite = SystemClock.uptimeMillis() + 10_000
        var direccion = AccessibilityAction.ACTION_SCROLL_DOWN
        while (SystemClock.uptimeMillis() < limite) {
            val raiz = automatizacion.rootInActiveWindow
            raiz?.buscar { nivel ->
                nivel.isVisibleToUser && (nivel.text?.toString() == texto || nivel.contentDescription?.toString() == texto)
            }?.let { return it }
            if (desplazar) {
                val lista = raiz?.buscar { direccion in it.actionList }
                if (lista?.performAction(direccion.id) != true) {
                    direccion = if (direccion == AccessibilityAction.ACTION_SCROLL_DOWN) {
                        AccessibilityAction.ACTION_SCROLL_UP
                    } else {
                        AccessibilityAction.ACTION_SCROLL_DOWN
                    }
                }
            }
            SystemClock.sleep(300)
        }
        val visibles = automatizacion.rootInActiveWindow?.textosVisibles().orEmpty()
        error("No aparece $texto. Textos visibles: $visibles")
    }

    private fun AccessibilityNodeInfo.buscar(coincide: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (coincide(this)) return this
        return (0 until childCount).firstNotNullOfOrNull { getChild(it)?.buscar(coincide) }
    }

    private fun AccessibilityNodeInfo.textosVisibles(): List<String> {
        val texto = text?.toString()?.takeIf { isVisibleToUser }
        return listOfNotNull(texto) + (0 until childCount).flatMap { getChild(it)?.textosVisibles().orEmpty() }
    }
}
