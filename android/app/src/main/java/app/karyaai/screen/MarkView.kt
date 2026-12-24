package app.karyaai.screen

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/**
 * The pen mark: a loop drawn by hand around the thing to tap. Marker yellow alone would
 * vanish on a white screen, so it sits on a dark ink edge.
 */
class MarkView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val ink = pen(Color.rgb(0x14, 0x18, 0x3A), 10f)
    private val marker = pen(Color.rgb(0xFF, 0xC2, 0x1A), 6f)
    private val stroke = Path()
    private val drawn = Path()
    private val measure = PathMeasure()
    private val origin = IntArray(2)
    private var mark: OverlayState.Mark? = null
    private var progress = 0f
    private var animator: ValueAnimator? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun pen(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = width * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun show(next: OverlayState.Mark?) {
        val last = mark
        if (next == last) return
        mark = next
        val moved = last is OverlayState.Mark.Around && next is OverlayState.Mark.Around && near(last.bounds, next.bounds)
        if (!moved) animateIn(repeat = next is OverlayState.Mark.SwipeUp)
        invalidate()
    }

    private fun near(a: Rect, b: Rect) = a.width() == b.width() && a.height() == b.height() && abs(a.top - b.top) < 200 * density

    private fun animateIn(repeat: Boolean) {
        animator?.cancel()
        progress = 0f
        if (mark == null) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (repeat) 1200 else 520
            interpolator = if (repeat) LinearInterpolator() else DecelerateInterpolator()
            repeatCount = if (repeat) ValueAnimator.INFINITE else 0
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        // With animations switched off in the phone's settings, draw the finished mark at once.
        if (!ValueAnimator.areAnimatorsEnabled()) progress = 1f
    }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(origin)
        when (val m = mark) {
            is OverlayState.Mark.Around -> loop(m.bounds)
            OverlayState.Mark.SwipeUp -> arrow()
            null -> return
        }
        measure.setPath(stroke, false)
        drawn.reset()
        measure.getSegment(0f, measure.length * progress, drawn, true)
        canvas.drawPath(drawn, ink)
        canvas.drawPath(drawn, marker)
    }

    /** One and a bit turns of a rounded box, drifting slightly, as a hand would draw it. */
    private fun loop(target: Rect) {
        val gap = 7 * density
        val edge = 6 * density
        val box = RectF(target).apply {
            offset(-origin[0].toFloat(), -origin[1].toFloat())
            inset(-gap, -gap)
            left = left.coerceAtLeast(edge)
            top = top.coerceAtLeast(edge)
            right = right.coerceAtMost(this@MarkView.width - edge)
            bottom = bottom.coerceAtMost(this@MarkView.height - edge)
        }
        stroke.reset()
        val points = 90
        for (i in 0..points) {
            val t = i / points.toFloat()
            val angle = -0.62f * PI.toFloat() + t * 2.1f * PI.toFloat()
            val drift = (t - 0.5f) * 11 * density
            val x = box.centerX() + (box.width() / 2 + drift * 0.4f) * squircle(cos(angle))
            val y = box.centerY() + (box.height() / 2 + drift) * squircle(sin(angle))
            if (i == 0) stroke.moveTo(x, y) else stroke.lineTo(x, y)
        }
    }

    private fun squircle(v: Float) = sign(v) * abs(v).pow(0.45f)

    /** The way the finger moves, which is up. */
    private fun arrow() {
        val x = width / 2f
        val top = height * 0.52f
        val bottom = height * 0.72f
        val wing = 22 * density
        stroke.reset()
        stroke.moveTo(x - 3 * density, bottom)
        stroke.quadTo(x + 9 * density, (top + bottom) / 2, x, top)
        stroke.lineTo(x - wing, top + wing)
        stroke.lineTo(x, top)
        stroke.lineTo(x + wing, top + wing)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
