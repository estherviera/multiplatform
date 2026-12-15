package com.example.nexora

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.nexora.data.PreferenciasApariencia
import com.example.nexora.data.TemaApp
import com.example.nexora.ui.ControlTema
import com.example.nexora.ui.LocalControlTema
import com.example.nexora.ui.PantallaFormacionNube
import com.example.nexora.ui.theme.NexoraTheme
import kotlinx.coroutines.launch

/**
 * Nexora usa siempre Ktor y Supabase. Room solo se conserva para leer lo creado con la versión
 * local anterior y subirlo desde Perfil → Datos de este dispositivo.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val transparente = android.graphics.Color.TRANSPARENT
        // auto: iconos oscuros de las barras del sistema en modo claro y claros en modo oscuro.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(transparente, transparente),
            navigationBarStyle = SystemBarStyle.auto(transparente, transparente)
        )
        val apariencia = PreferenciasApariencia(applicationContext)
        setContent {
            // Hasta leer la preferencia guardada se usa el tema del sistema.
            val tema by apariencia.tema.collectAsStateWithLifecycle(initialValue = TemaApp.Sistema)
            val oscuro = tema.esOscuro(isSystemInDarkTheme())
            // Los iconos de las barras siguen al tema de la app, que puede no coincidir con el del sistema.
            LaunchedEffect(oscuro) {
                val estilo = if (oscuro) SystemBarStyle.dark(transparente) else SystemBarStyle.light(transparente, transparente)
                enableEdgeToEdge(statusBarStyle = estilo, navigationBarStyle = estilo)
            }
            val control = remember(tema) { ControlTema(tema) { nuevo -> lifecycleScope.launch { apariencia.guardar(nuevo) } } }
            CompositionLocalProvider(LocalControlTema provides control) {
                NexoraTheme(oscuro = oscuro) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        PantallaFormacionNube()
                    }
                }
            }
        }
    }
}
