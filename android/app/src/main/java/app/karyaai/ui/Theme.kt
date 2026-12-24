package app.karyaai.ui

import android.content.ContextWrapper
import android.content.res.Resources
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.Prefs
import app.karyaai.R
import app.karyaai.localized

/**
 * Every colour has one job, so that it can be learned without reading:
 * blue is KaryaAI, yellow is its voice and its pen, green is yes, red is danger.
 */
@Immutable
data class Palette(
    val paper: Color,
    val surface: Color,
    val ink: Color,
    val soft: Color,
    val line: Color,
    val blueText: Color,
    val go: Color,
    val danger: Color,
    val dangerPaper: Color,
) {
    val blue = Color(0xFF2336C9)
    val marker = Color(0xFFFFC21A)
    val onBlue = Color.White
    val onMarker = Color(0xFF14183A)
}

private val Light = Palette(
    paper = Color(0xFFF6F7FC), surface = Color.White, ink = Color(0xFF14183A), soft = Color(0xFF555B7A), line = Color(0xFFD5D9E9),
    blueText = Color(0xFF2336C9), go = Color(0xFF0B7347), danger = Color(0xFFBF2318), dangerPaper = Color(0xFFFCE9E6),
)
private val Dark = Palette(
    paper = Color(0xFF0E1124), surface = Color(0xFF191D37), ink = Color(0xFFEEF0FB), soft = Color(0xFFA9AFCB), line = Color(0xFF2F3557),
    blueText = Color(0xFFA5B0FF), go = Color(0xFF128A58), danger = Color(0xFFD23A2E), dangerPaper = Color(0xFF3A1A1C),
)

private val LocalPalette = staticCompositionLocalOf { Light }

@OptIn(ExperimentalTextApi::class)
private fun anek(weight: Int, width: Float) = Font(
    R.font.anek, FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(width)),
)

/** Anek is drawn for Indian scripts first. The wide cut, like painted shop signs, is for headings. */
private val Wide = FontFamily(anek(700, 115f))
private val Text = FontFamily(anek(450, 100f), anek(650, 100f))

/** Centres each line on its full height. Single lines need 1.5 em, or tall vowel signs get cut off. */
private val Centred = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

object Type {
    val title = TextStyle(fontFamily = Wide, fontWeight = FontWeight(700), fontSize = 42.sp, lineHeight = 56.sp, lineHeightStyle = Centred)
    val heading = TextStyle(fontFamily = Wide, fontWeight = FontWeight(700), fontSize = 27.sp, lineHeight = 41.sp, lineHeightStyle = Centred)
    val reply = TextStyle(fontFamily = Text, fontWeight = FontWeight(650), fontSize = 27.sp, lineHeight = 41.sp, lineHeightStyle = Centred)
    val strong = TextStyle(fontFamily = Text, fontWeight = FontWeight(650), fontSize = 20.sp, lineHeight = 30.sp, lineHeightStyle = Centred)
    val body = TextStyle(fontFamily = Text, fontWeight = FontWeight(450), fontSize = 18.sp, lineHeight = 27.sp, lineHeightStyle = Centred)
    val small = TextStyle(fontFamily = Text, fontWeight = FontWeight(450), fontSize = 16.sp, lineHeight = 24.sp, lineHeightStyle = Centred)
}

val palette: Palette @Composable get() = LocalPalette.current

@Composable
fun KaryaTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val p = if (dark) Dark else Light
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.blueText, onPrimary = p.paper, background = p.paper, onBackground = p.ink, surface = p.surface, onSurface = p.ink,
        onSurfaceVariant = p.soft, outline = p.soft, outlineVariant = p.line, error = p.danger,
    )
    CompositionLocalProvider(LocalPalette provides p) { MaterialTheme(colorScheme = scheme, content = content) }
}

/** The theme, with text in the language chosen inside the app. */
@Composable
fun Localized(prefs: Prefs, content: @Composable () -> Unit) {
    val language by prefs.language.collectAsStateWithLifecycle()
    val base = LocalContext.current
    val configuration = LocalConfiguration.current
    val context = remember(language, configuration, base) {
        val res = base.localized(language).resources
        // Wrapped, not replaced, so that the activity can still be found from here.
        object : ContextWrapper(base) {
            override fun getResources(): Resources = res
        }
    }
    CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides context.resources.configuration) {
        KaryaTheme(content)
    }
}
