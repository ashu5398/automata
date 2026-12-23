package com.automata.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import com.automata.llm.Provider
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A small mark per provider, drawn here rather than shipped as artwork. They are plain shapes
 * in each service's usual colour, not the companies' logos, which are theirs to license.
 */
@Composable
fun ProviderGlyph(provider: Provider, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val c = Offset(size.width / 2, size.height / 2)
        val r = size.minDimension / 2
        when (provider) {
            // A six-sided knot outline.
            Provider.OPENAI -> {
                val color = Color(0xFF10A37F)
                val path = Path()
                for (i in 0 until 6) {
                    val a = PI / 3 * i - PI / 2
                    val p = Offset(c.x + (r * 0.82f * cos(a)).toFloat(), c.y + (r * 0.82f * sin(a)).toFloat())
                    if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                }
                path.close()
                drawPath(path, color, style = Stroke(width = r * 0.2f))
                drawCircle(color, r * 0.2f, c)
            }
            // A burst of rays.
            Provider.CLAUDE -> {
                val color = Color(0xFFD97757)
                for (i in 0 until 10) {
                    val a = PI / 5 * i
                    drawLine(
                        color,
                        Offset(c.x + (r * 0.22f * cos(a)).toFloat(), c.y + (r * 0.22f * sin(a)).toFloat()),
                        Offset(c.x + (r * 0.9f * cos(a)).toFloat(), c.y + (r * 0.9f * sin(a)).toFloat()),
                        strokeWidth = r * 0.17f,
                        cap = StrokeCap.Round,
                    )
                }
            }
            // A four-point sparkle.
            Provider.GEMINI -> {
                val path = Path().apply {
                    moveTo(c.x, c.y - r * 0.95f)
                    quadraticTo(c.x, c.y, c.x + r * 0.95f, c.y)
                    quadraticTo(c.x, c.y, c.x, c.y + r * 0.95f)
                    quadraticTo(c.x, c.y, c.x - r * 0.95f, c.y)
                    quadraticTo(c.x, c.y, c.x, c.y - r * 0.95f)
                    close()
                }
                drawPath(path, Color(0xFF4285F4))
            }
            // Two stacked machines with a status light each: a server of your own.
            Provider.LOCAL -> {
                val color = Color(0xFF64748B)
                val w = r * 1.6f
                val h = r * 0.62f
                for (row in 0..1) {
                    val top = c.y - h - r * 0.1f + row * (h + r * 0.2f)
                    drawRoundRect(color, Offset(c.x - w / 2, top), Size(w, h), CornerRadius(r * 0.16f), style = Stroke(r * 0.14f))
                    drawCircle(Color(0xFF22C55E), r * 0.1f, Offset(c.x - w / 2 + r * 0.32f, top + h / 2))
                }
            }
        }
    }
}
