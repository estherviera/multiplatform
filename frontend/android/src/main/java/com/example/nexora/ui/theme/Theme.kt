package com.example.nexora.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val ColoresEditoriales = lightColorScheme(
    primary = Verde,
    onPrimary = Papel,
    primaryContainer = VerdeClaro,
    onPrimaryContainer = Pino,
    secondary = TextoSecundario,
    onSecondary = Papel,
    secondaryContainer = VerdeClaro,
    onSecondaryContainer = Tinta,
    tertiary = Pino,
    onTertiary = Papel,
    tertiaryContainer = Ambar,
    onTertiaryContainer = Pino,
    background = Lienzo,
    onBackground = Tinta,
    surface = Papel,
    onSurface = Tinta,
    surfaceVariant = VerdeClaro,
    onSurfaceVariant = TextoSecundario,
    surfaceContainerLowest = Papel,
    surfaceContainerLow = Lienzo,
    surfaceContainer = Lienzo,
    surfaceContainerHigh = VerdeClaro,
    surfaceContainerHighest = VerdeClaro,
    outline = Contorno,
    outlineVariant = Linea,
    error = Error,
    onError = Papel,
    errorContainer = FondoError,
    onErrorContainer = Error
)

private val FormasEditoriales = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(10.dp),
    extraLarge = RoundedCornerShape(12.dp)
)

@Composable
fun NexoraTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ColoresEditoriales,
        typography = TipografiaEditorial,
        shapes = FormasEditoriales,
        content = content
    )
}
