package dev.gaboron.echo.february

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.jetbrains.skia.Image
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.gaboron.echo.reportapi.LocalReportPageEntrance
import dev.gaboron.echo.reportapi.ReportPage
import kotlin.math.sqrt

private val paper = Color(0xFFFFF6E9)
private val red = Color(0xFFAD180E)
private val scenes by lazy {
    val bytes = Song::class.java.getResourceAsStream("/february/scenes.webp")!!.use { it.readBytes() }
    Image.makeFromEncoded(bytes).use { it.toComposeImageBitmap() }
}

internal fun februaryPages(days: LongArray, first: Song?, longest: Song?) = listOf(
    ReportPage {
        Sheet(0) {
            Line("二月，你听了", 26)
            Gap(38)
            Line(durationText(days.sum()), 55)
        }
    },
    ReportPage {
        Sheet(1) {
            Line("有音乐的日子", 26)
            Gap(28)
            Line("${days.count { it > 0 }} 天", 58)
            Gap(24)
            Calendar(days)
        }
    },
    ReportPage { Sheet(2) { Track("新春第一首", first, "初一以来，暂无播放记录") } },
    ReportPage { Sheet(3) { Track("二月听得最久的歌", longest, "本月暂无曲目记录") } }
)

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private class Layout(val unit: Float, val ink: Color) {
    @Composable
    fun Line(text: String, size: Int, lines: Int = 1) {
        BasicText(
            text, Modifier.fillMaxWidth(),
            style = TextStyle(
                color = ink, fontSize = (size * unit).sp, lineHeight = (size * unit * 1.35f).sp,
                fontFamily = FontFamily("SimSun"), textAlign = TextAlign.Center
            ),
            maxLines = lines, overflow = TextOverflow.Ellipsis
        )
    }

    @Composable
    fun Gap(height: Int) = Spacer(Modifier.height((height * unit).dp))

    @Composable
    fun Track(label: String, song: Song?, missing: String) {
        Line(label, 26)
        Gap(42)
        if (song == null) {
            Line(missing, 28)
        } else {
            Line(song.title, 46, 2)
            Gap(14)
            Line(song.artist, 25)
            Gap(48)
            Line(song.detail, 23)
        }
    }

    @Composable
    fun Calendar(days: LongArray) {
        // February begins on Monday. Disc area follows listening time.
        val peak = days.max().coerceAtLeast(1)
        Row(Modifier.width((350 * unit).dp)) {
            for (day in "一二三四五六日") {
                Box(Modifier.weight(1f)) { Line(day.toString(), 17) }
            }
        }
        Gap(6)
        Canvas(Modifier.size((350 * unit).dp, (200 * unit).dp)) {
            val step = size.width / 7
            days.forEachIndexed { i, ms ->
                val center = Offset((i % 7 + .5f) * step, (i / 7 + .5f) * step)
                val radius = if (ms == 0L) .055f else .11f + .29f * sqrt(ms.toFloat() / peak)
                drawCircle(ink, step * radius, center)
            }
        }
    }
}

@Composable
private fun Sheet(index: Int, content: @Composable Layout.() -> Unit) {
    val animate = LocalReportPageEntrance.current
    val enter = remember(animate) { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(enter) { if (animate) enter.animateTo(1f, tween(850)) }
    BoxWithConstraints(Modifier.fillMaxSize().background(paper)) {
        val unit = minOf(maxWidth.value / 540, maxHeight.value / 960)
        Canvas(Modifier.fillMaxSize()) {
            val width = scenes.width / 2
            val height = scenes.height / 2
            drawImage(
                scenes,
                srcOffset = IntOffset(index % 2 * width + 2, index / 2 * height + 2),
                srcSize = IntSize(width - 4, height - 4),
                dstSize = IntSize(size.width.toInt(), size.height.toInt())
            )
        }
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides androidx.compose.ui.unit.Density(density.density, 1f)) {
            Column(
                Modifier.fillMaxWidth().fillMaxHeight(if (index == 1) .55f else .61f).padding(horizontal = (42 * unit).dp)
                    .graphicsLayer {
                        alpha = enter.value
                        translationY = (1 - enter.value) * size.height * .04f
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) { Layout(unit, red).content() }
        }
    }
}
