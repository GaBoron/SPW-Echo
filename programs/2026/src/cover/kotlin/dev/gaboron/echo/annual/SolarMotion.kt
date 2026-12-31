package dev.gaboron.echo.annual

import androidx.compose.animation.core.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import dev.gaboron.echo.reportapi.ReportCoverMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class SolarMotion : ReportCoverMotion {
    @Composable
    override fun Overlay(): Modifier {
        val phase = rememberInfiniteTransition().animateFloat(
            0f, 1f, infiniteRepeatable(tween(12000, easing = LinearEasing))
        )
        return Modifier.drawWithContent {
            drawContent()
            val t = phase.value
            val angle = (2 * PI * t).toFloat()
            val lift = (1f - cos(angle)) / 2
            scale(size.width / 540, size.height / 960, Offset.Zero) {
                val center = Offset(273 + 46 * lift, 490 - 64 * sin(angle))
                val radius = 169f + 13 * lift
                // The printed date stays in front of the moving record.
                clipRect(left = 273f, right = 540f, top = 0f, bottom = 960f) {
                    drawRect(Color(0xFFFCFAFA), size = Size(540f, 960f))
                    drawCircle(Brush.verticalGradient(listOf(Color(0xFFFFBD80), Color(0xFFFF8014)),
                        center.y - radius, center.y + radius), radius, center)
                    val shine = Brush.sweepGradient(listOf(Color.Transparent, Color.White.copy(.55f),
                        Color.Transparent, Color.White.copy(.12f), Color.Transparent), center)
                    rotate(360 * t, center) {
                        repeat(27) { i ->
                            drawCircle(shine, radius * (.32f + i * .025f), center, style = Stroke(1.6f))
                        }
                    }
                    drawCircle(Color(0xFF201D19), 42 * lift, center)
                    drawCircle(Color.White, 7 * lift, center)
                    repeat(2) { i ->
                        val orbit = radius + 24 + 20 * i
                        drawCircle(Color(0x30221A11), orbit, center, style = Stroke(1f))
                        val a = angle * (i + 1) + i * 2f
                        drawCircle(if (i == 0) Color(0xFF201D19) else Color(0xFFFF8A19),
                            8f - 3 * i, center + Offset(cos(a), sin(a)) * orbit)
                    }
                }
                clipRect(left = 18f, right = 272f, top = 110f, bottom = 820f) {
                    drawCircle(Brush.radialGradient(listOf(Color(0x88FF9627), Color.Transparent),
                        center, 231f), 231f, center, blendMode = BlendMode.Multiply)
                }
            }
        }
    }
}
