package com.example.nexora

import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.example.nexora.data.NexoraRepository
import com.example.nexora.ui.PantallaLogin
import com.example.nexora.ui.PantallaReproductor
import com.example.nexora.ui.PantallaSubir
import com.example.nexora.ui.theme.NexoraTheme
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditorialInstrumentedTest {
    @get:Rule
    val escenario = ActivityScenarioRule(ComponentActivity::class.java)

    @Test
    fun elAccesoMuestraElErrorDeCamposVacios() {
        escenario.scenario.onActivity { activity ->
            activity.setContent {
                NexoraTheme { PantallaLogin(viewModel(), irARegistro = {}, alEntrar = {}) }
            }
        }

        val textoBoton = esperarNodo("Iniciar sesión") { botonDe(it) != null }
        val boton = checkNotNull(botonDe(textoBoton))
        assertTrue(boton.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK.id))
        esperarNodo("Rellena todos los campos")
    }

    @Test
    fun laSubidaMantieneLaSeleccionComoRequisito() {
        escenario.scenario.onActivity { activity ->
            activity.setContent {
                NexoraTheme { PantallaSubir(viewModel(), viewModel(), volver = {}) }
            }
        }

        esperarNodo("Elegir vídeo de la galería")
        val textoBoton = esperarNodo("Guardar vídeo")
        assertFalse(generateSequence(textoBoton) { it.parent }.any { it.isClickable && it.isEnabled })
    }

    @Test
    fun elReproductorRenderizaUnVideoLocal() {
        val context = InstrumentationRegistry.getInstrumentation()
        val repositorio = NexoraRepository(context.targetContext)
        val titulo = "Vídeo editorial ${UUID.randomUUID()}"
        val video = runBlocking(Dispatchers.IO) {
            context.context.assets.open("video-editorial.webm").use { clip ->
                repositorio.subirVideo(titulo, "Prueba de reproducción", clip, "prueba@example.test", "Nexora QA")
            }
            repositorio.todosLosVideos().first().first { it.titulo == titulo }
        }

        try {
            escenario.scenario.onActivity { activity ->
                activity.setContent {
                    NexoraTheme { PantallaReproductor(viewModel(), viewModel(), video.id, volver = {}) }
                }
            }
            esperarNodo("Prueba de reproducción")
            var errorReproduccion: PlaybackException? = null
            esperar("El vídeo local no inició ni informó de un error") {
                var reprodujo = false
                escenario.scenario.onActivity { activity ->
                    val player = buscarReproductor(activity.findViewById(android.R.id.content))?.player
                    errorReproduccion = player?.playerError
                    reprodujo = player != null && player.playbackState != Player.STATE_IDLE && player.currentPosition > 0
                }
                reprodujo || errorReproduccion != null
            }
            errorReproduccion?.let { error ->
                val codecDelEmulador = Build.HARDWARE in setOf("ranchu", "goldfish") &&
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED
                if (!codecDelEmulador) throw AssertionError("El vídeo de prueba no se reprodujo", error)
                esperarNodo("No se pudo reproducir el vídeo.")
                val reintentar = checkNotNull(botonDe(esperarNodo("Reintentar") { botonDe(it) != null }))
                assertTrue(reintentar.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK.id))
                esperarNodo("No se pudo reproducir el vídeo.")
                assumeTrue("El códec del emulador falló. Se comprobó el aviso y el reintento.", false)
            }
        } finally {
            runBlocking(Dispatchers.IO) { repositorio.borrarVideo(video) }
        }
    }

    private fun esperarNodo(
        texto: String,
        condicion: (AccessibilityNodeInfo) -> Boolean = { true }
    ): AccessibilityNodeInfo {
        val automatizacion = InstrumentationRegistry.getInstrumentation().uiAutomation
        var nodo: AccessibilityNodeInfo? = null
        esperar("No se encontró el control: $texto") {
            nodo = automatizacion.rootInActiveWindow?.let { buscarNodo(it, texto, condicion) }
            nodo != null
        }
        return checkNotNull(nodo)
    }

    private fun buscarNodo(
        nodo: AccessibilityNodeInfo,
        texto: String,
        condicion: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (nodo.text?.toString() == texto && nodo.isVisibleToUser && condicion(nodo)) return nodo
        return (0 until nodo.childCount).firstNotNullOfOrNull { indice ->
            nodo.getChild(indice)?.let { buscarNodo(it, texto, condicion) }
        }
    }

    private fun botonDe(nodo: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        generateSequence(nodo) { it.parent }.firstOrNull { it.isClickable && it.isEnabled }

    private fun esperar(mensaje: String, condicion: () -> Boolean) {
        val limite = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < limite) {
            if (condicion()) return
            SystemClock.sleep(100)
        }
        check(condicion()) { mensaje }
    }

    private fun buscarReproductor(view: View): PlayerView? = when (view) {
        is PlayerView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { buscarReproductor(view.getChildAt(it)) }
        else -> null
    }
}
