package app.vaultstickies.ui

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** The theme picked in Settings, kept on this device. */
enum class AppTheme(val label: String) {
    SYSTEM("System"), LIGHT("Light"), DARK("Dark");

    fun isDark(system: Boolean) = when (this) { SYSTEM -> system; LIGHT -> false; DARK -> true }

    companion object {
        var current by mutableStateOf(SYSTEM)
            private set

        private fun prefs(c: Context) = c.getSharedPreferences("app", Context.MODE_PRIVATE)

        fun load(c: Context) {
            val saved = prefs(c).getString("theme", null)
            current = entries.firstOrNull { it.name == saved } ?: SYSTEM
        }

        fun set(c: Context, t: AppTheme) {
            current = t
            prefs(c).edit().putString("theme", t.name).apply()
        }

        fun systemIsDark(c: Context) =
            c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }
}

/** Whether [StickiesTheme] shows dark colors. */
val LocalDark = staticCompositionLocalOf { false }

/** Note colors, the same as the desktop app's `common.css`. */
data class Paper(val paper: Color, val bar: Color, val swatch: Color, val ink: Color, val faint: Color) {
    /** Light text on dark paper: a charcoal note, or any note in the dark theme. */
    val isDark get() = ink == LIGHT_INK
}

private val DARK_INK = Color(0xFF202124)
private val LIGHT_INK = Color(0xFFEDECE8)

private fun lightPaper(paper: Long, bar: Long, swatch: Long) = Paper(Color(paper), Color(bar), Color(swatch), DARK_INK, Color(0x99202124))
private fun darkPaper(paper: Long, bar: Long, swatch: Long) = Paper(Color(paper), Color(bar), Color(swatch), LIGHT_INK, Color(0x99EDECE8))

val PAPERS: Map<String, Paper> = mapOf(
    "yellow" to lightPaper(0xFFFFF6C4, 0xFFFFEB8A, 0xFFFFE66E),
    "green" to lightPaper(0xFFE2F7D4, 0xFFC4ECAC, 0xFFA8E08A),
    "pink" to lightPaper(0xFFFFE1EC, 0xFFFFC3D8, 0xFFFF9FC1),
    "purple" to lightPaper(0xFFECE3FF, 0xFFD8C7FF, 0xFFBFA5FF),
    "blue" to lightPaper(0xFFDDEFFF, 0xFFBDDFFF, 0xFF94CBFF),
    "gray" to lightPaper(0xFFF1F0EC, 0xFFDFDDD6, 0xFFC8C5BC),
    "charcoal" to darkPaper(0xFF3A3936, 0xFF2C2B29, 0xFF4A4946),
)

/** The dark theme's papers: muted tints like Keep's. The swatches keep their bright colors. */
val DARK_PAPERS: Map<String, Paper> = mapOf(
    "yellow" to darkPaper(0xFF5C5426, 0xFF494319, 0xFFFFE66E),
    "green" to darkPaper(0xFF33502A, 0xFF273F1F, 0xFFA8E08A),
    "pink" to darkPaper(0xFF67384C, 0xFF522A3B, 0xFFFF9FC1),
    "purple" to darkPaper(0xFF4A3A66, 0xFF3A2C53, 0xFFBFA5FF),
    "blue" to darkPaper(0xFF2B4A62, 0xFF203A4E, 0xFF94CBFF),
    "gray" to darkPaper(0xFF3D3C39, 0xFF31302D, 0xFFC8C5BC),
    "charcoal" to darkPaper(0xFF1C1B1A, 0xFF131211, 0xFF4A4946),
)

fun paperOf(color: String, dark: Boolean): Paper = (if (dark) DARK_PAPERS else PAPERS).let { it[color] ?: it.getValue("yellow") }

/** The note color in the theme shown here. */
@Composable
fun paperOf(color: String): Paper = paperOf(color, LocalDark.current)

val Highlight = Color(0xFFFFE066)

/** Keeps a dark-mode phone from recoloring this view: the app has its own dark colors. */
fun View.keepOwnColors() {
    if (Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
}

/** Edge to edge, with status bar icons that show on the app's background. */
fun ComponentActivity.setUpWindow(dark: Boolean = AppTheme.current.isDark(AppTheme.systemIsDark(this))) {
    val clear = android.graphics.Color.TRANSPARENT
    val bars = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
    enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
    window.decorView.keepOwnColors()
}

private val LIGHT = lightColorScheme(
    primary = Color(0xFF8A6D00),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE66E),
    onPrimaryContainer = DARK_INK,
    secondaryContainer = Color(0xFFFFF0B3),
    background = Color(0xFFFBFAF6),
    surface = Color(0xFFFBFAF6),
    surfaceContainerHigh = Color(0xFFF0EEE7),
    surfaceContainerHighest = Color(0xFFEAE7DE),
    onSurface = DARK_INK,
)

private val DARK = darkColorScheme(
    primary = Color(0xFFE8C84A),
    onPrimary = DARK_INK,
    primaryContainer = Color(0xFFFFE66E),
    onPrimaryContainer = DARK_INK,
    secondaryContainer = Color(0xFF4D4522),
    onSecondaryContainer = LIGHT_INK,
    background = Color(0xFF262624),
    onBackground = LIGHT_INK,
    surface = Color(0xFF262624),
    surfaceContainerLowest = Color(0xFF1F1E1D),
    surfaceContainerLow = Color(0xFF2B2A28),
    surfaceContainer = Color(0xFF302F2D),
    surfaceContainerHigh = Color(0xFF373633),
    surfaceContainerHighest = Color(0xFF403F3B),
    onSurface = LIGHT_INK,
)

@Composable
fun StickiesTheme(content: @Composable () -> Unit) {
    val dark = AppTheme.current.isDark(isSystemInDarkTheme())
    // No activity: a floating sticky, which has no system bars.
    val activity = LocalContext.current as? ComponentActivity
    LaunchedEffect(activity, dark) { activity?.setUpWindow(dark) }
    CompositionLocalProvider(LocalDark provides dark) {
        MaterialTheme(colorScheme = if (dark) DARK else LIGHT, content = content)
    }
}
