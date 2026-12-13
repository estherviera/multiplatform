package com.example.nexora

import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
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
import com.example.nexora.data.MaterialUx
import com.example.nexora.data.NexoraRepository
import com.example.nexora.data.crearBaseLocal
import com.example.nexora.data.preguntasUxUi
import com.example.nexora.ui.NexoraViewModel
import com.example.nexora.ui.theme.NexoraTheme
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

        pulsar("UX, UI y usabilidad", desplazar = true)
        pulsar("Abrir ${MaterialUx.Experiencia.titulo}", desplazar = true)
        esperarNodo("Abrir fuente original", desplazar = true)
        pulsar("Cerrar recurso")
        pulsar("Diseña el flujo", desplazar = true)
        pulsar("Abrir ${MaterialUxUi.PlantillaFlujo.titulo}", desplazar = true)
        esperarNodo(MaterialUxUi.PlantillaFlujo.titulo)
        pulsar("Cerrar recurso")
        esperarNodo("Examen final", desplazar = true)
        esperarNodo("Completa las lecciones para acceder al examen.", desplazar = true)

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

    @Test
    fun entregaElExamenFinalDesdeElCurso() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nombre = "recorrido-examen-ux-${UUID.randomUUID()}"
        val db = crearBaseLocal(context, nombre)
        val repositorio = NexoraRepository(context, db)
        try {
            runBlocking(Dispatchers.IO) {
                val cursoId = CursoFundamentosUxUi.id
                val lecciones = withTimeout(10_000) { repositorio.leccionesPorCurso(cursoId).first { it.size == 15 } }
                lecciones.forEach { repositorio.completarLeccion(it.id, cursoId) }
            }
            escenario.scenario.onActivity { activity ->
                val modelo = NexoraViewModel(activity.application, repositorio)
                activity.setContent {
                    NexoraTheme { AppPrincipal(viewModel(), viewModel(), modelo, alCerrarSesion = {}) }
                }
            }
            pulsar("Pixel Academy")
            pulsar(CursoFundamentosUxUi.titulo)
            pulsar("Ir al examen")
            esperarNodo("Comprueba lo que aprendiste")
            preguntasUxUi.forEach { pregunta ->
                pulsar(pregunta.opciones[pregunta.correcta], desplazar = true)
            }
            pulsar("Entregar examen", desplazar = true)
            esperarNodo("Último intento aprobado")
            esperarNodo("12 de 12 aciertos · mínimo 10")
        } finally {
            escenario.scenario.close()
            db.close()
            context.deleteDatabase(nombre)
        }
    }

    private fun pulsar(texto: String, desplazar: Boolean = false) {
        esperarNodo(texto, desplazar) { nodo ->
            val control = generateSequence(nodo) { it.parent }.firstOrNull { it.isClickable && it.isEnabled }
            control?.performAction(AccessibilityAction.ACTION_CLICK.id) == true
        }
    }

    private fun esperarNodo(
        texto: String, desplazar: Boolean = false, aceptar: (AccessibilityNodeInfo) -> Boolean = { true }
    ): AccessibilityNodeInfo {
        val automatizacion = InstrumentationRegistry.getInstrumentation().uiAutomation
        val limite = SystemClock.uptimeMillis() + 35_000
        var bajar = true
        var visiblesPrevios = emptyList<String>()
        var sinAvance = 0
        while (SystemClock.uptimeMillis() < limite) {
            val raiz = automatizacion.rootInActiveWindow
            raiz?.buscar { nivel ->
                nivel.isVisibleToUser && (nivel.text?.toString() == texto || nivel.contentDescription?.toString() == texto)
            }?.takeIf(aceptar)?.let { return it }
            if (desplazar && raiz != null) {
                val visibles = raiz.textosVisibles()
                sinAvance = if (visibles == visiblesPrevios) sinAvance + 1 else 0
                if (sinAvance == 2) {
                    bajar = !bajar
                    sinAvance = 0
                }
                visiblesPrevios = visibles
                desplazarConGesto(raiz, bajar)
            }
            SystemClock.sleep(300)
        }
        val visibles = automatizacion.rootInActiveWindow?.textosVisibles().orEmpty()
        error("No aparece $texto. Textos visibles: $visibles")
    }

    private fun desplazarConGesto(raiz: AccessibilityNodeInfo, bajar: Boolean) {
        val limites = Rect().also(raiz::getBoundsInScreen)
        val x = limites.exactCenterX()
        val ySuperior = limites.top + limites.height() * 0.37f
        val yInferior = limites.top + limites.height() * 0.74f
        val inicio = if (bajar) yInferior else ySuperior
        val fin = if (bajar) ySuperior else yInferior
        val automatizacion = InstrumentationRegistry.getInstrumentation().uiAutomation
        val desde = SystemClock.uptimeMillis()
        fun enviar(accion: Int, y: Float) {
            val evento = MotionEvent.obtain(desde, SystemClock.uptimeMillis(), accion, x, y, 0)
            try {
                evento.source = InputDevice.SOURCE_TOUCHSCREEN
                automatizacion.injectInputEvent(evento, true)
            } finally {
                evento.recycle()
            }
        }
        enviar(MotionEvent.ACTION_DOWN, inicio)
        repeat(10) { paso ->
            SystemClock.sleep(35)
            enviar(MotionEvent.ACTION_MOVE, inicio + (fin - inicio) * (paso + 1) / 10)
        }
        SystemClock.sleep(140)
        enviar(MotionEvent.ACTION_UP, fin)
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
