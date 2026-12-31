package dev.gaboron.echo.february

import androidx.compose.animation.core.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.withTransform
import dev.gaboron.echo.reportapi.ReportCoverMotion
import kotlin.math.sin

class Swallows : ReportCoverMotion {
    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    override fun Overlay(): Modifier {
        val flight = rememberInfiniteTransition()
        val time = flight.animateFloat(0f, 1f, infiniteRepeatable(tween(12500, easing = LinearEasing)))
        var target by remember { mutableStateOf(Offset.Zero) }
        val drift = animateOffsetAsState(target, spring(dampingRatio = 1f, stiffness = 115f))
        return Modifier
            .onPointerEvent(PointerEventType.Move) { event ->
                val p = event.changes.first().position
                target = Offset(
                    (2 * p.x / size.width.coerceAtLeast(1) - 1).coerceIn(-1f, 1f),
                    (2 * p.y / size.height.coerceAtLeast(1) - 1).coerceIn(-1f, 1f)
                )
            }
            .onPointerEvent(PointerEventType.Exit) { target = Offset.Zero }
            .drawWithContent {
                val w = size.width
                val h = size.height
                val delta = drift.value
                drawContent()
                // Both masks end in unprinted paper. Overscan grows with displacement
                // so the resting composition exactly matches the static cover.
                val extent = maxOf(kotlin.math.abs(delta.x), kotlin.math.abs(delta.y))
                if (extent > 0f) {
                    val branch = Path().apply {
                        moveTo(0f, 0f)
                        lineTo(.73f * w, 0f)
                        lineTo(.73f * w, .15f * h)
                        lineTo(.27f * w, .16f * h)
                        lineTo(.23f * w, .34f * h)
                        lineTo(0f, .34f * h)
                        close()
                    }
                    clipPath(branch) {
                        withTransform({
                            scale(1 + .046f * extent, 1 + .046f * extent, Offset(.5f * w, .32f * h))
                            translate(-.021f * w * delta.x, -.012f * h * delta.y)
                        }) { this@drawWithContent.drawContent() }
                    }
                    clipRect(top = .49f * h) {
                        withTransform({
                            scale(1 + .032f * extent, 1 + .032f * extent, Offset(.5f * w, .72f * h))
                            translate(.015f * w * delta.x, .008f * h * delta.y)
                        }) { this@drawWithContent.drawContent() }
                    }
                }
                val t = time.value
                for (i in 0..1) {
                    val x = size.width * (1.16f - 1.4f * t + i * .08f - .035f * delta.x)
                    val y = size.height * (.52f - .14f * t + i * .025f - .019f * delta.y)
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
