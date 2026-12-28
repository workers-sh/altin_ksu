package dev.local.altinvpn.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.materialkolor.rememberDynamicColorScheme

/** Meaning-bearing colors that must not follow the wallpaper: "OK" stays green on a red palette. */
@Immutable
data class SignalColors(val ok: Color, val warn: Color, val direct: Color)

val LocalSignals = staticCompositionLocalOf { DarkSignals }

private val DarkSignals = SignalColors(ok = Color(0xFF4ADE9C), warn = Color(0xFFFBBF24), direct = Color(0xFF8AB4F8))
private val LightSignals = SignalColors(ok = Color(0xFF0B7A53), warn = Color(0xFF8A5300), direct = Color(0xFF1D5FBF))

private val AltinGold = Color(0xFFF2BE38)

@Composable
fun AltinTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> rememberDynamicColorScheme(seedColor = AltinGold, isDark = dark)
        dark -> dynamicDarkColorScheme(context)
        else -> dynamicLightColorScheme(context)
    }
    CompositionLocalProvider(LocalSignals provides if (dark) DarkSignals else LightSignals) {
        MaterialExpressiveTheme(colorScheme = colors, motionScheme = MotionScheme.expressive(), content = content)
    }
}
