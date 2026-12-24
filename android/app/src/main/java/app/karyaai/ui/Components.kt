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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.karyaai.Notice
import app.karyaai.Phase
import app.karyaai.R
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

val Round = RoundedCornerShape(18.dp)

/**
 * KaryaAI's voice as one pen stroke. It lies still when idle, moves with the user's voice,
 * and runs along the line while thinking.
 */
@Composable
fun VoiceLine(phase: Phase, level: Float, modifier: Modifier = Modifier, color: Color = palette.marker) {
    val moving = rememberInfiniteTransition(label = "voice")
    val t by moving.animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "time")
    val loud by animateFloatAsState(if (phase == Phase.Listening) 0.12f + level * 0.88f else 0f, tween(90), label = "level")
    val talk by animateFloatAsState(if (phase == Phase.Speaking || phase == Phase.Guiding) 0.34f else 0f, tween(300), label = "talk")
    val busy by animateFloatAsState(if (phase == Phase.Thinking || phase == Phase.Acting) 1f else 0f, tween(300), label = "busy")
    Canvas(modifier) {
        val mid = size.height / 2
        val reach = mid - 4.dp.toPx()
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
        drawPath(path, color, style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@StringRes
fun Phase.label(): Int = when (this) {
    Phase.Idle -> R.string.mic_idle
    Phase.Listening -> R.string.mic_listening
    Phase.Thinking -> R.string.mic_thinking
    Phase.Acting -> R.string.mic_acting
    Phase.Speaking -> R.string.mic_speaking
    Phase.Guiding -> R.string.mic_guiding
}

@StringRes
fun Phase.hint(): Int? = when (this) {
    Phase.Idle, Phase.Speaking -> null
    Phase.Listening -> R.string.mic_listening_hint
    else -> R.string.mic_stop_hint
}

@DrawableRes
fun Phase.icon(): Int = when (this) {
    Phase.Idle, Phase.Speaking, Phase.Listening -> R.drawable.ic_mic
    else -> R.drawable.ic_stop
}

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
        BigButton(R.string.no, { onAnswer(false) }, Modifier.weight(1f), icon = R.drawable.ic_close, filled = false)
        BigButton(R.string.yes, { onAnswer(true) }, Modifier.weight(1f), icon = R.drawable.ic_check, color = palette.go)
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
    val content = when {
        !enabled -> p.soft
        filled -> Color.White
        else -> p.ink
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics { role = Role.Button },
        shape = Round,
        color = if (filled && enabled) color else p.surface,
        contentColor = content,
        border = if (filled && enabled) null else BorderStroke(2.dp, if (enabled) p.ink else p.line),
    ) {
        Row(
            Modifier.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(painterResource(icon), null, Modifier.size(26.dp))
            Text(stringResource(text), style = Type.strong, textAlign = TextAlign.Center)
        }
    }
}

/** Small button with only an icon. Its touch area is still 56 dp. */
@Composable
fun IconTap(@DrawableRes icon: Int, @StringRes name: Int, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = palette.ink) {
    Box(
        modifier.size(56.dp).clip(Round).clickable(onClickLabel = stringResource(name), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), stringResource(name), Modifier.size(28.dp), tint = tint)
    }
}

@Composable
fun TopBar(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTap(R.drawable.ic_back, R.string.back, onBack)
        Text(title, Modifier.padding(start = 4.dp).semantics { heading() }, color = palette.ink, style = Type.heading)
    }
}

@Composable
fun Rule(modifier: Modifier = Modifier) {
    val color = palette.line
    Canvas(modifier.fillMaxWidth().size(1.dp)) { drawLine(color, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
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
    Text(text, Modifier.background(color.copy(alpha = 0.12f), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 4.dp), color = color, style = Type.small)
}
