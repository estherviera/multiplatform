package com.example.nexora

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.example.nexora.ui.PantallaFormacionNube
import com.example.nexora.ui.theme.NexoraTheme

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
        setContent {
            NexoraTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    PantallaFormacionNube()
                }
            }
        }
    }
}
