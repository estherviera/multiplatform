package com.example.nexora.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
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

/*
 * Tema oscuro: verdes profundos de la misma familia que Pino, nunca negro absoluto, con superficies
 * escalonadas para distinguir fondo, tarjetas, paneles y campos. Contraste medido (WCAG 2.x):
 * texto principal 13,5:1 sobre superficie y 14,8:1 sobre fondo; texto secundario 9,0:1; primario
 * 9,3:1; parejas de contenedor y texto entre 7,4:1 y 8,5:1; error 9,6:1; contorno 5,7:1.
 */
private val FondoOscuro = Color(0xFF0F1A17)
private val SuperficieOscura = Color(0xFF15231F)
private val TextoOscuro = Color(0xFFE3ECE6)
private val TextoSecundarioOscuro = Color(0xFFB4C5BC)

private val ColoresEditorialesOscuros = darkColorScheme(
    primary = Color(0xFF8FD1B8),
    onPrimary = Color(0xFF00382B),
    primaryContainer = Color(0xFF1F4F42),
    onPrimaryContainer = Color(0xFFCDEFE1),
    secondary = TextoSecundarioOscuro,
    onSecondary = Color(0xFF20352D),
    secondaryContainer = Color(0xFF2B403A),
    onSecondaryContainer = Color(0xFFD3E6DC),
    tertiary = Ambar,
    onTertiary = Color(0xFF3A2A00),
    tertiaryContainer = Color(0xFF5A4410),
    onTertiaryContainer = Color(0xFFFCE3A6),
    background = FondoOscuro,
    onBackground = TextoOscuro,
    surface = SuperficieOscura,
    onSurface = TextoOscuro,
    surfaceVariant = Color(0xFF263832),
    onSurfaceVariant = TextoSecundarioOscuro,
    surfaceContainerLowest = Color(0xFF0B1411),
    surfaceContainerLow = Color(0xFF13201C),
    surfaceContainer = Color(0xFF182722),
    surfaceContainerHigh = Color(0xFF1F302A),
    surfaceContainerHighest = Color(0xFF263832),
    inverseSurface = TextoOscuro,
    inverseOnSurface = Color(0xFF1A2B25),
    inversePrimary = Verde,
    outline = Color(0xFF8A9E94),
    outlineVariant = Color(0xFF3B4E47),
    scrim = Color.Black,
    error = Color(0xFFFFB3B5),
    onError = Color(0xFF5F1420),
    errorContainer = Color(0xFF7A2532),
    onErrorContainer = Color(0xFFFFDADB)
)

private val FormasEditoriales = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(10.dp),
    extraLarge = RoundedCornerShape(12.dp)
)

/** Sigue el modo claro u oscuro del sistema; la app no tiene un selector propio. */
@Composable
fun NexoraTheme(oscuro: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (oscuro) ColoresEditorialesOscuros else ColoresEditoriales,
        typography = TipografiaEditorial,
        shapes = FormasEditoriales,
        content = content
    )
}
