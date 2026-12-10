package it.smartparking.android.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val Navy = Color(0xFF1F3A8A)

private val Light = lightColorScheme(
    primary = Navy, onPrimary = Color.White,
    secondary = Color(0xFF475569), surface = Color(0xFFFAFAFB), background = Color(0xFFF4F5F7),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF9DB4FF), onPrimary = Color(0xFF0B1B4D),
    secondary = Color(0xFFCBD5E1), surface = Color(0xFF111318), background = Color(0xFF0B0D11),
)

/** Colori semantici dello stato (indipendenti dal tema dinamico). */
object StatusColors {
    val ok = Color(0xFF15803D)
    val warning = Color(0xFFB45309)
    val error = Color(0xFFB91C1C)
}

@Composable
fun SmartParkingTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> Dark
        else -> Light
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
