package dev.gaboron.echo.annual

import androidx.compose.animation.core.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.*
import dev.gaboron.echo.reportapi.ReportCoverMotion
import kotlin.math.PI
import kotlin.math.sin

private val ink = Color(0xFF191815)
private val paper = Color(0xFFF4E9D4)
private val sliders = listOf(807f, 748f, 784f)
private val levels = listOf(15, 28, 44, 31, 13, 23, 37, 26, 14)

class TurntableMotion : ReportCoverMotion {
    @Composable
    override fun Overlay(): Modifier {
        val phase = rememberInfiniteTransition().animateFloat(
            0f, 1f, infiniteRepeatable(tween(8000, easing = LinearEasing))
        )
        return Modifier.drawWithContent {
            drawContent()
            val t = phase.value
            scale(size.width / 540, size.height / 960, Offset.Zero) {
                grooves(t)
                mixer((2 * PI * t).toFloat())
            }
        }
    }
}

// Keep the grooves behind the split label and clear of the stylus.
private fun DrawScope.grooves(t: Float) {
    val center = Offset(214f, 516f)
    clipRect(40f, 342f, 388f, 516f) {
        drawCircle(ink, 138f, center, style = Stroke(34f))
        repeat(3) { i ->
            val r = 151f - 13 * i
            val origin = center - Offset(r, r)
            repeat(2) { side ->
                drawArc(paper, 180 * side + 720 * t, 90f, false,
                    origin, Size(2 * r, 2 * r), style = Stroke(2.5f))
            }
        }
    }
    drawLine(paper, Offset(383f, 482f), Offset(349f, 516f), 10f)
}

private fun DrawScope.mixer(angle: Float) {
    drawRect(ink, Offset(185f, 696f), Size(189f, 72f))
    levels.forEachIndexed { i, base ->
        val height = base + 9 * sin(8 * angle - i) + 6 * sin(13 * angle + i)
        val h = height.coerceAtLeast(5f)
        drawRect(paper, Offset(194f + 20 * i, 757 - h), Size(10f, h))
    }
    drawRect(Color(0xFFDC3721), Offset(46f, 700f), Size(116f, 167f))
    sliders.forEachIndexed { i, base ->
        val x = 65f + 40 * i
        drawLine(ink, Offset(x, 716f), Offset(x, 854f), 5f)
        drawCircle(Color(0xFFF8B913), 10f, Offset(x, base + 28 * sin((i + 1) * angle)))
    }
}
