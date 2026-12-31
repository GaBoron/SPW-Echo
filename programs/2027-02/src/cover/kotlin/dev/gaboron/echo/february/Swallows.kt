package dev.gaboron.echo.february

import androidx.compose.animation.core.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.withTransform
import dev.gaboron.echo.reportapi.ReportCoverMotion
import kotlin.math.sin

class Swallows : ReportCoverMotion {
    @Composable
    override fun Overlay(): Modifier {
        val flight = rememberInfiniteTransition()
        val time = flight.animateFloat(0f, 1f, infiniteRepeatable(tween(12500, easing = LinearEasing)))
        return Modifier.drawWithContent {
            drawContent()
            val t = time.value
            for (i in 0..1) {
                val x = size.width * (1.16f - 1.4f * t + i * .08f)
                val y = size.height * (.52f - .14f * t + i * .025f)
                val wing = 4f + 5f * sin(t * 94.248f + i)
                val scale = size.width / (540 + i * 160)
                withTransform({
                    translate(x, y)
                    scale(scale, scale, Offset.Zero)
                }) {
                    drawPath(Path().apply {
                        moveTo(-12f, -wing)
                        quadraticTo(-4f, -wing, 0f, 0f)
                        quadraticTo(4f, -wing, 12f, -wing)
                        quadraticTo(6f, 2f - wing, 0f, 4f)
                        quadraticTo(-6f, 2f - wing, -12f, -wing)
                    }, Color(0xFFC4140C))
                }
            }
        }
    }
}
