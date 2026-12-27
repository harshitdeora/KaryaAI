package app.karyaai.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import app.karyaai.AssistantState
import app.karyaai.Phase
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** How KaryaAI feels. Its face shows what it is doing, also to someone who cannot read the words. */
enum class Mood { Calm, Listening, Thinking, Talking, Happy, Worried, Sleepy, Thirsty }

fun AssistantState.mood(): Mood = when {
    notice != null -> Mood.Worried
    phase == Phase.Listening -> Mood.Listening
    phase == Phase.Thinking || phase == Phase.Acting -> Mood.Thinking
    phase == Phase.Speaking -> Mood.Talking
    else -> Mood.Calm
}

/** [outlined]: with a white edge, so that it can be seen on top of any app. [interactive]: tap for a happy hop. */
@Composable
fun Buddy(mood: Mood, modifier: Modifier = Modifier, level: Float = 0f, outlined: Boolean = false, interactive: Boolean = false) {
    val animEnabled = remember { ValueAnimator.areAnimatorsEnabled() }
    val haptic = LocalHapticFeedback.current
    // It does something for a moment, then rests. A face that never keeps still is tiring, and drawing it costs battery.
    var shown by remember { mutableStateOf(mood) }
    var before by remember { mutableStateOf(mood) }
    var poked by remember { mutableStateOf(0) }
    LaunchedEffect(mood, poked) {
        val worked = before == Mood.Thinking && (mood == Mood.Calm || mood == Mood.Talking)
        before = mood
        if (worked || poked > 0) {
            shown = Mood.Happy
            delay(1100)
            poked = 0
        }
        shown = mood
    }
    val blink = remember { Animatable(0f) }
    LaunchedEffect(animEnabled) {
        if (!animEnabled) return@LaunchedEffect
        while (true) {
            delay(Random.nextLong(2600, 6000))
            blink.animateTo(1f, tween(80))
            blink.animateTo(0f, tween(130))
        }
    }
    val time = if (animEnabled && (shown == Mood.Talking || shown == Mood.Thinking || shown == Mood.Happy || shown == Mood.Listening)) {
        val moving = rememberInfiniteTransition(label = "buddy")
        moving.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "time").value
    } else 0f
    val loud by animateFloatAsState(if (shown == Mood.Listening) level else 0f, tween(90), label = "loud")
    val tapMod = if (interactive) {
        // Not a button to a screen reader: it does nothing that someone would need to know about.
        modifier.pointerInput(Unit) {
            detectTapGestures {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                poked++
            }
        }
    } else modifier
    Canvas(tapMod) { buddy(shown, time, loud, blink.value, outlined) }
}

/** The same face as a picture, for notifications. */
fun buddyPicture(context: Context, mood: Mood): Bitmap {
    val side = (64 * context.resources.displayMetrics.density).toInt()
    val image = ImageBitmap(side, side)
    CanvasDrawScope().draw(Density(context), LayoutDirection.Ltr, Canvas(image), Size(side.toFloat(), side.toFloat())) { buddy(mood, 0.3f, 0f, 0f, false) }
    return image.asAndroidBitmap()
}

private val Skin = Color(0xFF2A3FD6)
private val SkinLight = Color(0xFF5B6CF5)
private val Pen = Color(0xFFFFC21A)
private val Ink = Color(0xFF14183A)
private val Water = Color(0xFF9FD8FF)

private val body = Path().apply {
    moveTo(50f, 22f)
    cubicTo(76f, 22f, 91f, 43f, 91f, 63f)
    cubicTo(91f, 85f, 72f, 93f, 50f, 93f)
    cubicTo(28f, 93f, 9f, 85f, 9f, 63f)
    cubicTo(9f, 43f, 24f, 22f, 50f, 22f)
    close()
}

/** Its curl is the pen stroke from the app's mark. */
private val curl = Path().apply {
    moveTo(50f, 24f)
    cubicTo(48f, 15f, 52f, 7f, 59f, 7f)
    cubicTo(66f, 7f, 67f, 16f, 60f, 16f)
}

private fun line(width: Float) = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)

/** Drawn on a square of 100 by 100. [time] runs from 0 to 1 again and again. */
private fun DrawScope.buddy(mood: Mood, time: Float, loud: Float, blink: Float, outlined: Boolean) {
    val unit = size.minDimension / 100f
    val turn = 2 * PI.toFloat()
    val hop = if (mood == Mood.Happy) kotlin.math.abs(sin(time * turn)) * 4f else 0f
    val stretch = 1f + loud * 0.05f + if (mood == Mood.Talking) sin(time * turn * 2) * 0.012f else 0f
    withTransform({
        scale(unit, unit, Offset.Zero)
        translate(0f, -hop)
        scale(2f - stretch, stretch, Offset(50f, 93f))
    }) {
        if (mood == Mood.Listening) {
            val pulse = 0.5f + 0.5f * sin(time * turn)
            drawCircle(SkinLight.copy(alpha = 0.14f + loud * 0.16f), 44f + loud * 7f + pulse * 3f, Offset(50f, 58f))
            drawCircle(Pen.copy(alpha = 0.18f + loud * 0.22f), 41f + loud * 5f, Offset(50f, 58f), style = line(2.5f))
        }
        if (outlined) {
            drawPath(body, Color.White, style = line(7f))
            drawPath(curl, Color.White, style = line(11f))
        }
        val sway = when (mood) {
            Mood.Thinking -> sin(time * turn) * 14f
            Mood.Listening -> loud * 16f
            else -> 0f
        }
        withTransform({ rotate(sway, Offset(50f, 24f)) }) { drawPath(curl, Pen, style = line(6f)) }
        if (mood == Mood.Thinking) {
            for (i in 0..2) {
                val a = time * turn + i * (turn / 3f)
                val sx = 54f + cos(a) * 16f
                val sy = 14f + sin(a) * 6f
                drawCircle(Pen.copy(alpha = 0.55f + 0.4f * sin(a)), 2.6f, Offset(sx, sy))
            }
        }
        drawPath(body, Brush.verticalGradient(listOf(SkinLight, Skin), 22f, 88f))
        for (x in listOf(20f, 80f)) drawCircle(Color.White.copy(alpha = 0.22f), 6f, Offset(x, 71f))
        for (x in listOf(36f, 64f)) eye(mood, x, time, blink)
        mouth(mood, time)
        when (mood) {
            Mood.Worried -> {
                drawLine(Color.White, Offset(27f, 42f), Offset(41f, 37f), 4f, StrokeCap.Round)
                drawLine(Color.White, Offset(73f, 42f), Offset(59f, 37f), 4f, StrokeCap.Round)
            }
            Mood.Sleepy -> {
                snore(80f, 12f, 12f)
                snore(72f, 28f, 7f)
            }
            Mood.Thirsty -> glass()
            else -> Unit
        }
    }
}

private fun DrawScope.eye(mood: Mood, x: Float, time: Float, blink: Float) {
    val y = 56f
    if (mood == Mood.Happy || mood == Mood.Sleepy) {
        // Closed: curved up when it laughs, down when it sleeps.
        val bend = if (mood == Mood.Happy) -9f else 7f
        val lid = Path().apply {
            moveTo(x - 9f, y - bend * 0.3f)
            quadraticTo(x, y + bend * 1.3f, x + 9f, y - bend * 0.3f)
        }
        drawPath(lid, Color.White, style = line(5f))
        return
    }
    val tall = (if (mood == Mood.Listening) 14f else 12f) * (1f - blink * 0.92f)
    drawOval(Color.White, Offset(x - 10f, y - tall), Size(20f, tall * 2))
    if (blink > 0.6f) return
    val look = when (mood) {
        Mood.Thinking -> Offset(sin(time * 2 * PI.toFloat()) * 3f, -4.5f)
        Mood.Thirsty -> Offset(3f, 4f)
        Mood.Worried -> Offset(0f, 1f)
        else -> Offset(0f, 0f)
    }
    val at = Offset(x, y) + look
    drawCircle(Ink, 6f, at)
    drawCircle(Color.White, 2f, at + Offset(2f, -2.4f))
}

private fun DrawScope.mouth(mood: Mood, time: Float) {
    if (mood == Mood.Talking || mood == Mood.Happy) {
        val open = if (mood == Mood.Happy) 9f else 3f + kotlin.math.abs(sin(time * 4 * PI.toFloat())) * 6f
        val lips = Path().apply {
            moveTo(42f, 73f)
            quadraticTo(50f, 73f + open * 1.9f, 58f, 73f)
            close()
        }
        drawPath(lips, Ink)
        drawPath(lips, Ink, style = line(3f))
        return
    }
    if (mood == Mood.Sleepy || mood == Mood.Listening) {
        drawOval(Ink, Offset(46.5f, 73f), Size(7f, 7f))
        return
    }
    val bend = when (mood) {
        Mood.Worried -> -6f
        Mood.Thinking -> 2f
        else -> 7f
    }
    val smile = Path().apply {
        moveTo(43f, if (bend < 0) 79f else 74f)
        quadraticTo(50f, (if (bend < 0) 79f else 74f) + bend, 57f, if (bend < 0) 79f else 74f)
    }
    drawPath(smile, Color.White, style = line(4f))
}

private fun DrawScope.snore(x: Float, y: Float, side: Float) {
    val z = Path().apply {
        moveTo(x, y)
        lineTo(x + side, y)
        lineTo(x, y + side)
        lineTo(x + side, y + side)
    }
    drawPath(z, SkinLight, style = line(side / 3.4f))
}

private fun DrawScope.glass() {
    fun cup(top: Float) = Path().apply {
        val slope = (top - 62f) / 32f * 3f
        moveTo(70f + slope, top)
        lineTo(96f - slope, top)
        lineTo(93f, 94f)
        lineTo(73f, 94f)
        close()
    }
    drawPath(cup(62f), Color.White)
    drawPath(cup(71f), Water)
    drawPath(cup(62f), Ink, style = line(3f))
}
