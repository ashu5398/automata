package com.automata.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.hypot

/**
 * The agent's pointer: an arrow that travels across the screen to wherever the next action lands
 * and pulses there as the action happens, so a watcher sees where it is going before it gets
 * there instead of finding the screen changed.
 *
 * One see-through view the size of the whole display, never touchable. The arrow is drawn inside
 * it, which keeps the movement smooth (moving a window sixty times a second is not).
 */
class CursorView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val size = 26 * density

    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF111827.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
        strokeJoin = Paint.Join.ROUND
    }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x333B82F6 }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF3B82F6.toInt()
        style = Paint.Style.STROKE
    }

    // The usual arrow, tip at the origin, drawn in units of [size].
    private val arrow = Path().apply {
        moveTo(0f, 0f)
        lineTo(0f, 0.92f)
        lineTo(0.26f, 0.68f)
        lineTo(0.43f, 1.06f)
        lineTo(0.58f, 0.99f)
        lineTo(0.41f, 0.62f)
        lineTo(0.72f, 0.62f)
        close()
    }
    private val drawn = Path()

    private var x0 = Float.NaN
    private var y0 = Float.NaN
    private var pulse = -1f
    private var travel: ValueAnimator? = null
    private var beat: ValueAnimator? = null

    val placed: Boolean get() = !x0.isNaN()

    /**
     * Glides to a point on the screen and calls [onArrive] the moment the tip is there; the pulse
     * plays on after that, over the action itself. The first time, it comes in from [fromX],
     * [fromY] (the action bar, where the agent "lives").
     */
    fun glideTo(x: Float, y: Float, fromX: Float, fromY: Float, onArrive: () -> Unit) {
        travel?.cancel()
        beat?.cancel()
        pulse = -1f
        if (!placed) {
            x0 = fromX
            y0 = fromY
        }
        val sx = x0
        val sy = y0
        val far = hypot(x - sx, y - sy)
        // Long enough to follow with the eye, short enough not to feel like waiting.
        val ms = (MIN_MS + far / density * 0.45f).toLong().coerceAtMost(MAX_MS)
        alpha = 1f
        travel = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                val t = it.animatedValue as Float
                x0 = sx + (x - sx) * t
                y0 = sy + (y - sy) * t
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    x0 = x
                    y0 = y
                    tapPulse()
                    onArrive()
                }
            })
            start()
        }
    }

    private fun tapPulse() {
        beat = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = PULSE_MS
            addUpdateListener {
                pulse = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    pulse = -1f
                    invalidate()
                }
            })
            start()
        }
    }

    /** Fades out and forgets where it was: the next request starts from the bar again. */
    fun leave() {
        travel?.cancel()
        beat?.cancel()
        if (!placed) return
        animate().alpha(0f).setDuration(220).withEndAction {
            x0 = Float.NaN
            y0 = Float.NaN
            pulse = -1f
            invalidate()
        }.start()
    }

    override fun onDraw(canvas: Canvas) {
        if (!placed) return
        canvas.drawCircle(x0, y0, size * 0.62f, halo)
        if (pulse >= 0f) {
            ring.alpha = (255 * (1f - pulse)).toInt()
            ring.strokeWidth = (3.5f - 2f * pulse) * density
            canvas.drawCircle(x0, y0, size * (0.35f + 1.15f * pulse), ring)
        }
        drawn.rewind()
        val m = android.graphics.Matrix().apply {
            setScale(size, size)
            postTranslate(x0, y0)
        }
        arrow.transform(m, drawn)
        canvas.drawPath(drawn, edge)
        canvas.drawPath(drawn, body)
    }

    private companion object {
        const val MIN_MS = 180f
        const val MAX_MS = 520L
        const val PULSE_MS = 420L
    }
}
