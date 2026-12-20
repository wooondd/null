package it.smartparking.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.smartparking.android.R

/**
 * Identità visiva "navigatore amichevole": mappa al centro, colori vivi, angoli molto arrotondati,
 * testi grandi e leggibili alla guida. Font: Nunito (SIL Open Font License, licenza in assets/licenses).
 */
object Brand {
    val Blue = Color(0xFF2563EB)          // strisce blu, azione principale
    val BlueDeep = Color(0xFF1E3A8A)
    val Sky = Color(0xFFDCE8FF)
    val Sun = Color(0xFFFFC53D)           // accento, auto parcheggiata
    val Ink = Color(0xFF0F172A)
    val Paper = Color(0xFFF4F6FB)
    val Night = Color(0xFF0D1322)
    val NightCard = Color(0xFF172033)
}

/** Colori semantici dello stato (uguali in tema chiaro e scuro). */
object StatusColors {
    val ok = Color(0xFF12B76A)
    val warning = Color(0xFFF79009)
    val error = Color(0xFFF04438)
}

@OptIn(ExperimentalTextApi::class)
private fun nunito(weight: Int) = Font(
    R.font.nunito, FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val Nunito = FontFamily(nunito(400), nunito(500), nunito(600), nunito(700), nunito(800), nunito(900))

private val Light = lightColorScheme(
    primary = Brand.Blue, onPrimary = Color.White,
    primaryContainer = Brand.Sky, onPrimaryContainer = Brand.BlueDeep,
    secondary = Brand.Sun, onSecondary = Brand.Ink,
    secondaryContainer = Color(0xFFFFF1C7), onSecondaryContainer = Color(0xFF5C4300),
    background = Brand.Paper, onBackground = Brand.Ink,
    surface = Color.White, onSurface = Brand.Ink,
    surfaceVariant = Color(0xFFEEF2F8), onSurfaceVariant = Color(0xFF55627A),
    surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFF1F4FA), surfaceContainerLow = Color(0xFFF8FAFD),
    outline = Color(0xFFD5DCE8), outlineVariant = Color(0xFFE6EBF3),
    error = StatusColors.error,
)

private val Dark = darkColorScheme(
    primary = Color(0xFF6E9BFF), onPrimary = Color(0xFF071A4A),
    primaryContainer = Color(0xFF1E3A8A), onPrimaryContainer = Color(0xFFDCE8FF),
    secondary = Brand.Sun, onSecondary = Brand.Ink,
    secondaryContainer = Color(0xFF4A3800), onSecondaryContainer = Color(0xFFFFE08A),
    background = Brand.Night, onBackground = Color(0xFFE8EDF7),
    surface = Brand.NightCard, onSurface = Color(0xFFE8EDF7),
    surfaceVariant = Color(0xFF222C42), onSurfaceVariant = Color(0xFFA7B3CC),
    surfaceContainer = Brand.NightCard, surfaceContainerHigh = Color(0xFF1F2940), surfaceContainerLow = Color(0xFF131A2B),
    outline = Color(0xFF34405A), outlineVariant = Color(0xFF2A3550),
    error = Color(0xFFFF6B5E),
)

private fun style(size: Int, weight: Int, line: Int, spacing: Double = 0.0) =
    TextStyle(fontFamily = Nunito, fontWeight = FontWeight(weight), fontSize = size.sp, lineHeight = line.sp, letterSpacing = spacing.sp)

val AppTypography = Typography(
    displayLarge = style(52, 900, 58, -1.0),
    displayMedium = style(42, 900, 48, -0.5),
    displaySmall = style(34, 800, 40),
    headlineLarge = style(30, 800, 36),
    headlineMedium = style(26, 800, 32),
    headlineSmall = style(22, 800, 28),
    titleLarge = style(20, 800, 26),
    titleMedium = style(17, 700, 23),
    titleSmall = style(15, 700, 20),
    bodyLarge = style(17, 500, 24),
    bodyMedium = style(15, 500, 21),
    bodySmall = style(13, 500, 18),
    labelLarge = style(16, 800, 20, 0.2),
    labelMedium = style(13, 700, 16, 0.3),
    labelSmall = style(11, 800, 14, 0.5),
)

val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

@Composable
fun SmartParkingTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    // Niente colori dinamici: l'identità e il significato dei colori restano uguali su ogni telefono.
    MaterialTheme(colorScheme = if (dark) Dark else Light, typography = AppTypography, shapes = AppShapes, content = content)
}
