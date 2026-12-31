package dev.gaboron.echo.january

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import dev.gaboron.echo.reportapi.ReportCoverMotion
import kotlinx.coroutines.isActive

private const val FrameMillis = 50.0
private const val Width = 540f
private const val Height = 960f
private val Paper = Color(0xfff7f1de)

class JanuaryCoverMotion : ReportCoverMotion {
    private val motion = readMotion()

    @Composable
    override fun Overlay(): Modifier {
        val shapes = remember { readShapes() }
        val phase = remember { mutableDoubleStateOf(-1.0) }
        LaunchedEffect(Unit) {
            var previous = withFrameNanos { it }
            var elapsed = 0.0
            while (isActive) {
                val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
                if (scale == 0f) break
                val now = withFrameNanos { it }
                elapsed += (now - previous) / (1_000_000.0 * scale)
                previous = now
                phase.doubleValue = elapsed / FrameMillis % motion.poses.size
            }
        }
        return Modifier.drawWithCache {
            val sx = size.width / Width
            val sy = size.height / Height
            // The artwork moves independently of the crisp typeset heading and footer.
            val artwork = Path().apply {
                moveTo(0f, 110f * sy)
                lineTo(390f * sx, 110f * sy)
                lineTo(390f * sx, 235f * sy)
                lineTo(size.width, 235f * sy)
                lineTo(size.width, 830f * sy)
                lineTo(0f, 830f * sy)
                close()
            }
            onDrawWithContent {
                drawContent()
                val position = phase.doubleValue
                if (position < 0.0) return@onDrawWithContent
                val first = position.toInt()
                val next = (first + 1) % motion.poses.size
                val fraction = (position - first).toFloat()
                fun value(i: Int): Float = motion.poses[first][i] +
                    (motion.poses[next][i] - motion.poses[first][i]) * fraction
                clipPath(artwork) {
                    withTransform({ scale(sx, sy, Offset.Zero) }) {
                        drawRect(Paper, size = Size(Width, Height))
                        for (i in 0 until 31) {
                            withTransform({ translate(value(i).coerceIn(-12f, 12f), 0f) }) {
                                shapes[i].draw(this)
                            }
                        }
                        withTransform({
                            translate(value(31), value(32))
                            rotate(value(33), motion.bird)
                        }) {
                            for (i in 31 until 45) shapes[i].draw(this)
                        }
                        // The original reference animation leaves the flowering branch stationary.
                        for (i in 45 until shapes.size) shapes[i].draw(this)
                    }
                }
            }
        }
    }

    private data class Shape(val path: Path, val fill: Color?, val stroke: Color?, val width: Float) {
        fun draw(scope: DrawScope) = with(scope) {
            fill?.let { drawPath(path, it) }
            stroke?.let { drawPath(path, it, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
        }
    }

    private data class Motion(val bird: Offset, val poses: List<FloatArray>)

    private fun readShapes(): List<Shape> = lines("january-geometry.tsv").map { line ->
        val fields = line.split('\t')
        val path = PathParser().parsePathString(fields[5]).toPath().apply {
            if (fields[4] == "1") fillType = PathFillType.EvenOdd
        }
        fun color(value: String): Color? = if (value == "-") null else Color(0xff000000L or value.toLong(16))
        Shape(path, color(fields[1]), color(fields[2]), fields[3].toFloat())
    }.also { check(it.size == 55) }

    private fun readMotion(): Motion {
        val rows = lines("january-poses.tsv").map { line -> line.split('\t').map(String::toFloat).toFloatArray() }
        val pivot = rows.first()
        val poses = rows.drop(1)
        check(poses.size == 80 && poses.all { it.size == 37 })
        // Smooth one-pixel edge measurement noise without changing the timing of the original loop.
        val smoothed = poses.indices.map { i ->
            FloatArray(37) { j ->
                (poses[(i + poses.size - 1) % poses.size][j] + 2f * poses[i][j] + poses[(i + 1) % poses.size][j]) / 4f
            }
        }
        return Motion(Offset(pivot[0], pivot[1]), smoothed)
    }

    private fun lines(name: String): List<String> =
        checkNotNull(javaClass.getResourceAsStream("/$name")).bufferedReader().use { it.readLines() }
}
