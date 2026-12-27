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
 * The page is plain, so the few colours can each have one job:
 * blue is KaryaAI, yellow is its pen, green is yes, red is danger.
 */
@Immutable
data class Palette(
    val paper: Color,
    val surface: Color,
    val ink: Color,
    val soft: Color,
    val line: Color,
    val blue: Color,
    val blueText: Color,
    val blueTint: Color,
    val goldTint: Color,
    val goldText: Color,
    val go: Color,
    val danger: Color,
    val dangerPaper: Color,
) {
    val marker = Color(0xFFFFC21A)
    val onBlue = Color.White
    val onMarker = Color(0xFF14183A)
}

private val Light = Palette(
    paper = Color(0xFFFCFBF8), surface = Color(0xFFF3F1EA), ink = Color(0xFF1A1C22), soft = Color(0xFF565A66), line = Color(0xFFE2DFD5),
    blue = Color(0xFF2A3FD6), blueText = Color(0xFF2336C2), blueTint = Color(0xFFEEF1FF), goldTint = Color(0xFFFFF6D6), goldText = Color(0xFF14183A),
    go = Color(0xFF0B7347), danger = Color(0xFFBF2318), dangerPaper = Color(0xFFFCEBE8),
)
private val Dark = Palette(
    paper = Color(0xFF121318), surface = Color(0xFF1F2128), ink = Color(0xFFE9EAEF), soft = Color(0xFFA6A9B5), line = Color(0xFF343741),
    blue = Color(0xFF4C5EF0), blueText = Color(0xFFA9B4FF), blueTint = Color(0xFF1E2448), goldTint = Color(0xFF332B12), goldText = Color(0xFFFFC21A),
    go = Color(0xFF11804F), danger = Color(0xFFD23A2E), dangerPaper = Color(0xFF3A1D1C),
)

private val LocalPalette = staticCompositionLocalOf { Light }

@OptIn(ExperimentalTextApi::class)
private fun anek(weight: Int, width: Float) = Font(
    R.font.anek, FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(width)),
)

/** Anek is drawn for Indian scripts first, so Hindi and English look equally at home. */
private val Text = FontFamily(anek(430, 100f), anek(600, 100f))
private val Regular = FontWeight(430)
private val Strong = FontWeight(600)

/** Centres each line on its full height. Lines need about 1.5 em, or tall vowel signs get cut off. */
private val Centred = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

private fun style(weight: FontWeight, size: Int, line: Int) =
    TextStyle(fontFamily = Text, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, lineHeightStyle = Centred)

object Type {
    val title = style(Strong, 30, 44)
    val heading = style(Strong, 21, 32)
    val reply = style(Regular, 19, 30)
    val strong = style(Strong, 17, 26)
    val body = style(Regular, 17, 26)
    val small = style(Regular, 15, 23)
}

val palette: Palette @Composable get() = LocalPalette.current

@Composable
fun KaryaTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val p = if (dark) Dark else Light
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.blueText, onPrimary = p.paper, surfaceTint = p.surface, background = p.paper, onBackground = p.ink, surface = p.surface, onSurface = p.ink,
        onSurfaceVariant = p.soft, outline = p.soft, outlineVariant = p.line, error = p.danger,
        surfaceContainerHighest = p.line, primaryContainer = p.surface, onPrimaryContainer = p.ink,
    )
    CompositionLocalProvider(LocalPalette provides p) { MaterialTheme(colorScheme = scheme, content = content) }
}

/** The theme, with text in the language chosen inside the app. */
@Composable
fun Localized(prefs: Prefs, content: @Composable () -> Unit) {
    val language by prefs.language.collectAsStateWithLifecycle()
    val man by prefs.man.collectAsStateWithLifecycle()
    val base = LocalContext.current
    val configuration = LocalConfiguration.current
    val context = remember(language, man, configuration, base) {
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
