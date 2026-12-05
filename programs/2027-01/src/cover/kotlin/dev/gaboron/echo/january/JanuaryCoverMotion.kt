package dev.gaboron.echo.january

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import dev.gaboron.echo.reportapi.ReportCoverMotion
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CoroutineName

private const val MinInterval = 2.6
private const val MaxInterval = 3.9
private const val MinFlight = 5.2
private const val MaxFlight = 7.6
private const val Turn = 2 * PI

class JanuaryCoverMotion : ReportCoverMotion {
    @Composable
    override fun Overlay(): Modifier = FallingLeafMotion()
}

@Composable
private fun FallingLeafMotion(): Modifier {
    val fall = remember { mutableStateOf(LeafFall(Random())) }
    val seconds = remember { mutableDoubleStateOf(-1.0) }
    LaunchedEffect(fall) {
        val name = coroutineContext[CoroutineName]?.name
        val seed = name?.takeIf { it.startsWith("echo-studio-seed:") }?.substringAfter(':')?.toLongOrNull()
        if (seed != null) fall.value = LeafFall(Random(seed))
        var previousFrame = withFrameNanos { it }
        var elapsed = 0.0
        while (isActive) {
            val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
            if (scale == 0f) {
                seconds.doubleValue = -1.0
                break
            }
            val frame = withFrameNanos { it }
            elapsed += (frame - previousFrame) / (1_000_000_000.0 * scale)
            previousFrame = frame
            seconds.doubleValue = elapsed
        }
    }
    return Modifier.drawWithCache {
        // Trace the cover's long, asymmetrical citrus leaf in coordinates centered on its roll axis.
        val blade = Path().apply {
            moveTo(-34f, 2f)
            cubicTo(-28f, -2f, -21f, -13f, -8f, -14f)
            cubicTo(9f, -17f, 25f, -8f, 37f, -8f)
            cubicTo(24f, -1f, 18f, 10f, 2f, 13f)
            cubicTo(-15f, 16f, -24f, 5f, -34f, 2f)
            close()
        }
        val midrib = Path().apply {
            moveTo(-39f, 6f)
            cubicTo(-21f, -6f, 4f, 5f, 34f, -7f)
        }
        val veins = Path().apply {
            moveTo(-20f, -1f)
            quadraticTo(-15f, -4f, -11f, -11f)
            moveTo(-7f, 0f)
            quadraticTo(-2f, 3f, 0f, 10f)
            moveTo(4f, 0f)
            quadraticTo(11f, -4f, 13f, -9f)
            moveTo(13f, -2f)
            quadraticTo(18f, -1f, 20f, 3f)
        }
        val outline = Stroke(width = 1.6f)
        val ribStroke = Stroke(width = 1.15f, cap = StrokeCap.Round)
        val veinStroke = Stroke(width = 0.85f, cap = StrokeCap.Round)
        val front = Color(0xff97ac50)
        val back = Color(0xffbac17a)
        val ink = Color(0xff373b24)
        val veinInk = Color(0xff50592d)
        onDrawWithContent {
            drawContent()
            val time = seconds.doubleValue
            if (time < 0.0) return@onDrawWithContent
            clipRect {
                for (leaf in fall.value.advanceTo(time)) {
                    val progress = leaf.progressAt(time)
                    val alpha = minOf(progress / 0.065, (1.0 - progress) / 0.09, 1.0).toFloat()
                    val angle = leaf.angleAt(progress)
                    val roll = leaf.rollAt(progress)
                    val leafScale = size.width * leaf.width / 76f
                    val thickness = abs(roll).coerceAtLeast(0.09f) * if (roll < 0f) -1f else 1f
                    withTransform({
                        translate(size.width * leaf.xAt(progress), size.height * leaf.yAt(progress))
                        rotate(angle, Offset.Zero)
                        scale(leafScale, leafScale * thickness, Offset.Zero)
                    }) {
                        drawPath(blade, if (roll < 0f) back else front, alpha = alpha)
                        drawPath(blade, ink, alpha = alpha, style = outline)
                        drawPath(midrib, ink, alpha = alpha * 0.82f, style = ribStroke)
                        drawPath(veins, veinInk, alpha = alpha * 0.65f, style = veinStroke)
                    }
                }
            }
        }
    }
}

internal class LeafFall(private val random: Random) {
    private val leaves = ArrayList<LeafFlight>(3)
    private var nextBirth = 0.0

    fun advanceTo(time: Double): List<LeafFlight> {
        // Every flight outlasts one spawn interval, and ends before three can elapse.
        leaves.removeAll { time >= it.birth + it.duration }
        if (time - nextBirth >= MaxFlight) nextBirth = time - MaxInterval
        while (nextBirth <= time) {
            val birth = nextBirth
            nextBirth += random.nextDouble(MinInterval, MaxInterval)
            val duration = random.nextDouble(MinFlight, MaxFlight)
            if (time >= birth + duration) continue
            leaves += LeafFlight(
                birth = birth,
                duration = duration,
                width = random.nextFloat(0.087f, 0.138f),
                originX = random.nextDouble(0.25, 0.75),
                originY = random.nextDouble(-0.06, -0.045),
                sway = random.nextDouble(0.065, 0.14),
                drift = random.nextDouble(-0.08, 0.08),
                phase = random.nextDouble(0.0, Turn),
                swayCycles = random.nextDouble(1.0, 2.3),
                rollCycles = random.nextDouble(1.4, 3.3),
                tilt = random.nextDouble(-50.0, 50.0),
            )
        }
        return leaves
    }
}

internal class LeafFlight(
    val birth: Double,
    val duration: Double,
    val width: Float,
    private val originX: Double,
    private val originY: Double,
    private val sway: Double,
    private val drift: Double,
    private val phase: Double,
    private val swayCycles: Double,
    private val rollCycles: Double,
    private val tilt: Double,
) {
    fun progressAt(time: Double): Double = (time - birth) / duration

    private fun swayPhase(progress: Double): Double = phase + Turn * swayCycles * progress

    fun xAt(progress: Double): Float {
        val weave = sway * sin(swayPhase(progress)) + 0.025 * sin(phase - Turn * 3.1 * progress)
        return (originX + drift * progress + weave).toFloat()
    }

    fun yAt(progress: Double): Float {
        // The derivative of fallProgress stays between 0.38 and 1.62, even during a flip.
        val fallProgress = progress + 0.62 / Turn * (sin(phase + Turn * progress) - sin(phase))
        return (originY + (1.04 - originY) * fallProgress).toFloat()
    }

    fun angleAt(progress: Double): Float =
        (tilt + 48 * cos(swayPhase(progress)) + 13 * sin(phase + Turn * 3.1 * progress)).toFloat()

    fun rollAt(progress: Double): Float = cos(phase + Turn * rollCycles * progress).toFloat()
}
