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
    private val glow = pen(Color.argb(0x55, 0xFF, 0xC2, 0x1A), 15f)
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0x22, 0xFF, 0xC2, 0x1A)
        style = Paint.Style.FILL
    }
    private val stroke = Path()
    private val drawn = Path()
    private val boxRect = RectF()
    private val measure = PathMeasure()
    private val origin = IntArray(2)
    private var mark: OverlayState.Mark? = null
    private var progress = 0f
    private var pulse = 0f
    private var animator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null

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
        if (next == null) {
            animator?.cancel()
            pulseAnimator?.cancel()
            invalidate()
            return
        }
        val moved = last != null && near(last.bounds, next.bounds)
        if (!moved) animateIn()
        invalidate()
    }

    private fun near(a: Rect, b: Rect) = a.width() == b.width() && a.height() == b.height() && abs(a.top - b.top) < 200 * density

    private fun animateIn() {
        animator?.cancel()
        pulseAnimator?.cancel()
        progress = 0f
        pulse = 0f
        if (mark == null) return
        if (!ValueAnimator.areAnimatorsEnabled()) {
            progress = 1f
            pulse = 0.5f
            return
        }
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 520
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            startDelay = 520
            duration = 1400
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                pulse = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(origin)
        loop(mark?.bounds ?: return)
        measure.setPath(stroke, false)
        drawn.reset()
        measure.getSegment(0f, measure.length * progress, drawn, true)
        wash.alpha = (progress * (20 + pulse * 24)).toInt()
        canvas.drawRoundRect(boxRect, 14 * density, 14 * density, wash)
        glow.alpha = (progress * (45 + pulse * 65)).toInt()
        glow.strokeWidth = (13f + pulse * 4f) * density
        canvas.drawPath(drawn, glow)
        canvas.drawPath(drawn, ink)
        canvas.drawPath(drawn, marker)
    }

    /** One and a bit turns of a rounded box, drifting slightly, as a hand would draw it. */
    private fun loop(target: Rect) {
        val gap = 7 * density
        val edge = 6 * density
        boxRect.set(target)
        boxRect.offset(-origin[0].toFloat(), -origin[1].toFloat())
        boxRect.inset(-gap, -gap)
        boxRect.left = boxRect.left.coerceAtLeast(edge)
        boxRect.top = boxRect.top.coerceAtLeast(edge)
        boxRect.right = boxRect.right.coerceAtMost(this@MarkView.width - edge)
        boxRect.bottom = boxRect.bottom.coerceAtMost(this@MarkView.height - edge)
        stroke.reset()
        val points = 90
        for (i in 0..points) {
            val t = i / points.toFloat()
            val angle = -0.62f * PI.toFloat() + t * 2.1f * PI.toFloat()
            val drift = (t - 0.5f) * 11 * density
            val x = boxRect.centerX() + (boxRect.width() / 2 + drift * 0.4f) * squircle(cos(angle))
            val y = boxRect.centerY() + (boxRect.height() / 2 + drift) * squircle(sin(angle))
            if (i == 0) stroke.moveTo(x, y) else stroke.lineTo(x, y)
        }
    }

    private fun squircle(v: Float) = sign(v) * abs(v).pow(0.45f)

    override fun onDetachedFromWindow() {
        animator?.cancel()
        pulseAnimator?.cancel()
        super.onDetachedFromWindow()
    }
}
