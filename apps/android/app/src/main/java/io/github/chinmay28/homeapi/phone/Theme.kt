package io.github.chinmay28.homeapi.phone

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

/**
 * The web GUI's design tokens (frontend/src/index.css), light and dark, so the
 * phone's HomeAPI looks like the one in a browser. One palette; every screen
 * reads it from [Tokens.current].
 */
@Immutable
data class Tokens(
    val bg: Color,
    val surface: Color,
    val surfaceSunken: Color,
    val text: Color,
    val muted: Color,
    val border: Color,
    val primary: Color,
    val primaryInk: Color,
    val accent: Color,
    val danger: Color,
    val success: Color,
    val warnBg: Color,
    val warnInk: Color,
) {
    companion object {
        val Light = Tokens(
            bg = Color(0xFFFAFAFA), surface = Color(0xFFFFFFFF), surfaceSunken = Color(0xFFF4F4F5),
            text = Color(0xFF1A1A1A), muted = Color(0xFF6B7280), border = Color(0xFFE5E7EB),
            primary = Color(0xFF4ECDC4), primaryInk = Color(0xFF06403B), accent = Color(0xFF2F9E93),
            danger = Color(0xFFEF4444), success = Color(0xFF16A34A),
            warnBg = Color(0xFFFEF3C7), warnInk = Color(0xFF92400E),
        )
        val Dark = Light.copy(
            bg = Color(0xFF18181B), surface = Color(0xFF232327), surfaceSunken = Color(0xFF1F1F23),
            text = Color(0xFFF4F4F5), muted = Color(0xFFA1A1AA), border = Color(0xFF3F3F46),
            accent = Color(0xFF4ECDC4), warnBg = Color(0xFF422006), warnInk = Color(0xFFFCD34D),
        )

        /** The palette in effect, inside [HomeApiTheme]. */
        val current: Tokens
            @Composable @ReadOnlyComposable get() = LocalTokens.current
    }
}

private val LocalTokens = staticCompositionLocalOf { Tokens.Light }

/** The web's `ui-monospace` stack: keys, values, versions. */
val Mono = FontFamily.Monospace

/** The web GUI's theme setting: follow the system, or pin light or dark. */
enum class ThemePref(val label: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark") }

@Composable
fun HomeApiTheme(pref: ThemePref, content: @Composable () -> Unit) {
    val dark = when (pref) {
        ThemePref.SYSTEM -> isSystemInDarkTheme()
        ThemePref.LIGHT -> false
        ThemePref.DARK -> true
    }
    val t = if (dark) Tokens.Dark else Tokens.Light
    val scheme = if (dark) {
        darkColorScheme(
            primary = t.primary, onPrimary = t.primaryInk, secondary = t.accent, background = t.bg, onBackground = t.text,
            surface = t.surface, onSurface = t.text, surfaceVariant = t.surfaceSunken, onSurfaceVariant = t.muted,
            outline = t.border, outlineVariant = t.border, error = t.danger,
        )
    } else {
        lightColorScheme(
            primary = t.primary, onPrimary = t.primaryInk, secondary = t.accent, background = t.bg, onBackground = t.text,
            surface = t.surface, onSurface = t.text, surfaceVariant = t.surfaceSunken, onSurfaceVariant = t.muted,
            outline = t.border, outlineVariant = t.border, error = t.danger,
        )
    }
    CompositionLocalProvider(LocalTokens provides t) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
