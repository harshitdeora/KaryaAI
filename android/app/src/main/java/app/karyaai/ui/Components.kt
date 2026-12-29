package app.karyaai.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.karyaai.Notice
import app.karyaai.Phase
import app.karyaai.R
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

val Round = RoundedCornerShape(20.dp)
val Pill = RoundedCornerShape(percent = 50)

/**
 * KaryaAI's voice as one line. It lies still when idle, moves with the user's voice,
 * and runs along the line while thinking.
 */
@Composable
fun VoiceLine(phase: Phase, level: Float, modifier: Modifier = Modifier, color: Color = palette.blueText) {
    val moving = rememberInfiniteTransition(label = "voice")
    val t by moving.animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "time")
    val loud by animateFloatAsState(if (phase == Phase.Listening) 0.12f + level * 0.88f else 0f, tween(90), label = "level")
    val talk by animateFloatAsState(if (phase == Phase.Speaking) 0.34f else 0f, tween(300), label = "talk")
    val busy by animateFloatAsState(if (phase == Phase.Thinking || phase == Phase.Acting) 1f else 0f, tween(300), label = "busy")
    val accent = palette.marker
    Canvas(modifier) {
        val mid = size.height / 2
        val pen = (size.height / 10).coerceIn(2.dp.toPx(), 4.dp.toPx())
        val reach = mid - pen
        val turn = 2 * PI.toFloat()
        val path = Path()
        val steps = 96
        for (i in 0..steps) {
            val u = i / steps.toFloat()
            val edge = sin(u * PI.toFloat()) // the ends of the stroke stay still
            val voice = sin(u * 9 * turn / 2 + t * turn * 2) * 0.62f + sin(u * 15 * turn / 2 - t * turn * 3) * 0.38f
            val speech = sin(u * 5 * turn / 2 - t * turn * 2)
            val at = (u - (t * 1.4f - 0.2f)) / 0.07f
            val thought = exp(-at * at) * sin((u - t) * 40)
            val y = mid - reach * (voice * loud * edge + speech * talk * edge * edge + thought * busy * 0.9f)
            val x = u * size.width
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val brush = Brush.horizontalGradient(listOf(color, accent, color))
        drawPath(path, brush, style = Stroke(pen, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@StringRes
fun Phase.label(): Int = when (this) {
    Phase.Idle -> R.string.mic_idle
    Phase.Listening -> R.string.mic_listening
    Phase.Thinking -> R.string.mic_thinking
    Phase.Acting -> R.string.mic_acting
    Phase.Speaking -> R.string.mic_speaking
    Phase.Waiting -> R.string.mic_waiting
}

/** KaryaAI is working, and the button stops it. */
val Phase.working get() = this == Phase.Thinking || this == Phase.Acting || this == Phase.Waiting

@StringRes
fun Notice.text(): Int = when (this) {
    Notice.Offline -> R.string.notice_offline
    Notice.NotAllowed -> R.string.notice_not_allowed
    Notice.Busy -> R.string.notice_busy
    Notice.Server -> R.string.notice_server
    Notice.Mic -> R.string.notice_mic
    Notice.NotHeard -> R.string.notice_not_heard
}

/** Haan and Nahi: the same size, side by side, and told apart by more than colour. */
@Composable
fun YesNo(onAnswer: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        BigButton(R.string.no, { onAnswer(false) }, Modifier.weight(1f).heightIn(min = 60.dp), icon = R.drawable.ic_close, filled = false)
        BigButton(R.string.yes, { onAnswer(true) }, Modifier.weight(1f).heightIn(min = 60.dp), icon = R.drawable.ic_check, color = palette.go)
    }
}

@Composable
fun BigButton(
    @StringRes text: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    color: Color = palette.blue,
    filled: Boolean = true,
    enabled: Boolean = true,
) {
    val p = palette
    val haptic = LocalHapticFeedback.current
    val content = when {
        !enabled -> p.soft
        filled -> Color.White
        else -> p.ink
    }
    Surface(
        onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() },
        enabled = enabled,
        modifier = modifier.semantics { role = Role.Button },
        shape = Round,
        color = if (filled && enabled) color else if (enabled) p.paper else p.surface,
        contentColor = content,
        border = if (filled || !enabled) null else BorderStroke(1.dp, p.soft.copy(alpha = 0.6f)),
    ) {
        Row(
            Modifier.heightIn(min = 54.dp).padding(horizontal = 18.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(painterResource(icon), null, Modifier.size(22.dp))
            Text(stringResource(text), style = Type.strong, textAlign = TextAlign.Center)
        }
    }
}

/** Small button with only an icon. Its touch area is 48 dp. */
@Composable
fun IconTap(@DrawableRes icon: Int, @StringRes name: Int, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = palette.ink, iconSize: Dp = 24.dp) {
    Box(
        modifier.size(48.dp).clip(CircleShape).clickable(onClickLabel = stringResource(name), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), stringResource(name), Modifier.size(iconSize), tint = tint)
    }
}

/** The one main button beside a text box: mic, send or stop. */
@Composable
fun RoundTap(@DrawableRes icon: Int, @StringRes name: Int, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = palette.blue) {
    val haptic = LocalHapticFeedback.current
    Box(
        modifier.size(48.dp).clip(CircleShape).background(color).clickable(role = Role.Button) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), stringResource(name), Modifier.size(24.dp), tint = palette.onBlue)
    }
}

/** A small button with words, for the less important things. */
@Composable
fun SmallButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = palette.blueText, filled: Boolean = false) {
    val haptic = LocalHapticFeedback.current
    Surface(
        onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() },
        modifier = modifier.semantics { role = Role.Button },
        shape = Pill, color = if (filled) palette.blue else color.copy(alpha = 0.12f), contentColor = if (filled) palette.onBlue else color,
    ) {
        Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 18.dp), contentAlignment = Alignment.Center) { Text(text, style = Type.strong) }
    }
}

/** A task the user interrupted waits for one of these, or for new words. */
@Composable
fun StopOrGoOn(onStop: () -> Unit, onGoOn: () -> Unit, modifier: Modifier = Modifier) =
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SmallButton(stringResource(R.string.stop), onStop, Modifier.weight(1f))
        SmallButton(stringResource(R.string.go_on), onGoOn, Modifier.weight(1f))
    }

/** The app's mark: the pen stroke from the launcher icon. */
@Composable
fun Mark(modifier: Modifier = Modifier) {
    Box(modifier.size(48.dp).clip(RoundedCornerShape(15.dp)).background(Color(0xFF2336C9)), contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_mark), null, Modifier.requiredSize(66.dp), tint = Color.Unspecified)
    }
}

@Composable
fun TopBar(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 20.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTap(R.drawable.ic_back, R.string.back, onBack)
        Text(title, Modifier.padding(start = 4.dp).semantics { heading() }, color = palette.ink, style = Type.heading)
    }
}

@Composable
fun Rule(modifier: Modifier = Modifier) {
    val color = palette.line
    Canvas(modifier.fillMaxWidth().size(1.dp)) { drawLine(color, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
}

/** Rows that belong together, on one card. */
@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = Round, color = palette.surface) { Column(content = content) }
}

@Composable
fun RowScope.Labels(title: String, hint: String?) {
    Column(Modifier.weight(1f)) {
        Text(title, color = palette.ink, style = Type.strong)
        if (hint != null) Text(hint, color = palette.soft, style = Type.small)
    }
}

@Composable
fun Tag(text: String, color: Color) {
    Text(text, Modifier.background(color.copy(alpha = 0.12f), Pill).padding(horizontal = 12.dp, vertical = 4.dp), color = color, style = Type.small)
}
