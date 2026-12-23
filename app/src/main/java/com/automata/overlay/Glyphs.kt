package com.automata.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import com.automata.R
import kotlin.math.PI
import kotlin.math.sin

/** The pictures on the action bar's buttons and in the message toast, drawn rather than shipped. */
enum class Glyph { MIC, KEYBOARD, PAUSE, PLAY, STOP, HOME, CANCEL, ALLOW, DOTS }

class GlyphView(context: Context) : View(context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mic = context.getDrawable(R.drawable.ic_agent)!!.mutate()
    private val box = RectF()

    var glyph = Glyph.MIC
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /**
     * A live microphone: the disc gets a halo that swells with [level], and breathes slowly when
     * it is quiet, so "listening" looks alive and "off" looks still.
     */
    var live = false
        set(value) {
            if (field != value) {
                field = value
                if (!value) {
                    level = 0f
                    shown = 0f
                }
                invalidate()
            }
        }

    /** What the microphone hears right now, 0 to 1. Only drawn while [live]. */
    var level = 0f
    private var shown = 0f

    /** Colour of the disc behind the picture; 0 for none. */
    var disc = 0
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy)
        // The disc leaves a rim free, which is where a live microphone's halo moves.
        val core = r * 0.82f
        if (live) {
            // Rise fast, fall slowly: a meter that drops as fast as it jumps only flickers.
            shown += (level - shown) * if (level > shown) 0.45f else 0.10f
            val breath = 0.5f + 0.5f * sin(SystemClock.uptimeMillis() % BREATH_MS / BREATH_MS.toFloat() * 2 * PI).toFloat()
            val reach = maxOf(shown, 0.10f + 0.10f * breath)
            fill.color = disc
            fill.alpha = (70 + 110 * reach).toInt()
            canvas.drawCircle(cx, cy, core + (r - core) * (0.25f + 0.75f * reach), fill)
            fill.alpha = 255
            postInvalidateOnAnimation()
        }
        if (disc != 0) {
            fill.color = disc
            canvas.drawCircle(cx, cy, core, fill)
        }
        val u = r * 0.42f // half the size of the picture inside the disc
        ink.alpha = 255
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = r * 0.13f
        when (glyph) {
            Glyph.MIC -> {
                val half = (r * 0.52f).toInt()
                mic.setBounds(cx.toInt() - half, cy.toInt() - half, cx.toInt() + half, cy.toInt() + half)
                mic.draw(canvas)
            }
            Glyph.KEYBOARD -> {
                box.set(cx - u * 1.25f, cy - u * 0.8f, cx + u * 1.25f, cy + u * 0.8f)
                canvas.drawRoundRect(box, u * 0.25f, u * 0.25f, ink)
                ink.style = Paint.Style.FILL
                for (i in -1..1) canvas.drawCircle(cx + i * u * 0.62f, cy - u * 0.22f, r * 0.055f, ink)
                ink.style = Paint.Style.STROKE
                canvas.drawLine(cx - u * 0.55f, cy + u * 0.32f, cx + u * 0.55f, cy + u * 0.32f, ink)
            }
            Glyph.PAUSE -> {
                ink.strokeWidth = r * 0.2f
                canvas.drawLine(cx - u * 0.45f, cy - u * 0.75f, cx - u * 0.45f, cy + u * 0.75f, ink)
                canvas.drawLine(cx + u * 0.45f, cy - u * 0.75f, cx + u * 0.45f, cy + u * 0.75f, ink)
            }
            Glyph.PLAY -> {
                ink.style = Paint.Style.FILL_AND_STROKE
                val path = android.graphics.Path().apply {
                    moveTo(cx - u * 0.55f, cy - u * 0.8f)
                    lineTo(cx + u * 0.8f, cy)
                    lineTo(cx - u * 0.55f, cy + u * 0.8f)
                    close()
                }
                canvas.drawPath(path, ink)
            }
            Glyph.STOP -> {
                ink.style = Paint.Style.FILL
                box.set(cx - u * 0.7f, cy - u * 0.7f, cx + u * 0.7f, cy + u * 0.7f)
                canvas.drawRoundRect(box, u * 0.2f, u * 0.2f, ink)
            }
            Glyph.HOME -> {
                // A window with a title bar: "open the app".
                box.set(cx - u, cy - u * 0.85f, cx + u, cy + u * 0.85f)
                canvas.drawRoundRect(box, u * 0.25f, u * 0.25f, ink)
                canvas.drawLine(cx - u, cy - u * 0.3f, cx + u, cy - u * 0.3f, ink)
            }
            Glyph.CANCEL -> {
                canvas.drawLine(cx - u * 0.7f, cy - u * 0.7f, cx + u * 0.7f, cy + u * 0.7f, ink)
                canvas.drawLine(cx - u * 0.7f, cy + u * 0.7f, cx + u * 0.7f, cy - u * 0.7f, ink)
            }
            Glyph.ALLOW -> {
                canvas.drawLine(cx - u * 0.8f, cy, cx - u * 0.2f, cy + u * 0.6f, ink)
                canvas.drawLine(cx - u * 0.2f, cy + u * 0.6f, cx + u * 0.85f, cy - u * 0.6f, ink)
            }
            Glyph.DOTS -> {
                // Each dot rises and brightens a beat after the one before it.
                ink.style = Paint.Style.FILL
                val t = SystemClock.uptimeMillis() % PERIOD_MS / PERIOD_MS.toFloat()
                for (i in 0..2) {
                    val wave = sin((t - i * 0.16f) * 2 * PI).toFloat().coerceAtLeast(0f)
                    ink.alpha = (110 + 145 * wave).toInt()
                    canvas.drawCircle(cx + (i - 1) * r * 0.42f, cy - wave * r * 0.18f, r * 0.13f, ink)
                }
                postInvalidateOnAnimation()
            }
        }
    }

    private companion object {
        const val PERIOD_MS = 1100L
        const val BREATH_MS = 2600L
    }
}
