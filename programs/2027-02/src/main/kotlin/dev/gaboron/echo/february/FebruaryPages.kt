package dev.gaboron.echo.february

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.gaboron.echo.reportapi.LocalReportPageEntrance
import dev.gaboron.echo.reportapi.ReportPage
import org.jetbrains.skia.Image
import kotlin.math.sqrt

private val paper = Color(0xFFFFF2E1)
private val ink = Color(0xFF58251C)
private val red = Color(0xFFB51C10)
private val peach = Color(0xFFED9A6A)

private fun asset(name: String) = Month::class.java.getResourceAsStream("/february/$name")!!.use { it.readBytes() }
private fun family(name: String) = lazy { FontFamily(Font("echo-feb27-$name", asset("$name.ttf"))) }
private val brush by family("Brush")
private val digits by family("BodoniModa-Bold")
private val body by family("Serif")
private fun sheet(name: String) = lazy { Image.makeFromEncoded(asset(name)).use { it.toComposeImageBitmap() } }
private val river by sheet("scenes.webp")
private val mountain by sheet("spring.webp")

private fun two(i: Int) = i.toString().padStart(2, '0')
private fun longestRun(days: LongArray): IntRange {
    var best = IntRange.EMPTY
    var start = 0
    for (i in days.indices) {
        if (days[i] == 0L) start = i + 1
        else if (i - start + 1 > best.count()) best = start..i
    }
    return best
}

internal fun februaryPages(month: Month): List<ReportPage> = with(month) {
    val active = days.count { it > 0 }
    val run = longestRun(days)
    val peak = days.indices.maxBy { days[it] }
    val hour = hours.indices.maxBy { hours[it] }
    val festival = days.sliceArray(12..26)
    buildList {
        fun page(scene: Int, title: String, content: @Composable Page.() -> Unit) {
            val number = size + 1
            add(ReportPage { Paper(scene, number, title, content) })
        }
        page(0, "二月回响") {
            Label("这个二月，你听了")
            Duration(days.sum())
            Bars(days, peak)
            PairLine("听歌天数", "$active 天", "日均收听", durationText(days.sum() / 28))
            songs?.let { Label("共听过 $it 首歌", 21, red) }
        }
        page(1, "听歌日历") {
            Label("二十八天里，有 $active 天听见音乐", 23)
            Calendar(days)
            Label(if (active == 0) "二月还没有听歌记录" else "听得最久   ·   2 月 ${peak + 1} 日   ${durationText(days[peak])}", 21)
        }
        if (songs != null) page(4, "昼夜之声") {
            Label(if (active == 0) "暂无听歌记录" else "一天里，听歌最久的时段")
            Hero(if (active == 0) "—" else "${two(hour)}:00 – ${two((hour + 1) % 24)}:00", 54)
            Bars(hours, hour)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (tick in listOf("00", "06", "12", "18", "24")) Label(tick, 18, ink, digits)
            }
            Label("这一时段累计听了 ${durationText(hours[hour])}", 22)
        }
        page(5, "一路相伴") {
            Label("最长连续听歌")
            Count(run.count(), "天")
            Label(if (run.isEmpty()) "暂无连续听歌记录" else "2 月 ${run.first + 1} 日   至   2 月 ${run.last + 1} 日", 24)
            Bars(days, run = run)
            Label("这段时间共听了 ${durationText(run.sumOf { days[it] })}", 22)
        }
        page(2, "新春第一首") {
            Track(first, firstDays, "正月初一起，第一首播放的歌", "初一以来，暂无播放记录")
        }
        page(3, "心头曲") {
            Track(longest, longestDays, "二月听得最久的一首歌", "本月暂无曲目记录")
        }
        if (songs != null) page(6, "常听的声音") {
            Label("按二月累计收听时长", 21)
            if (artists.isEmpty()) Label("暂无可识别的艺人", 30)
            artists.forEachIndexed { index, artist -> ArtistLine(index, artist, artists.first().millis) }
        }
        page(7, "元宵灯火") {
            Label("正月十五   ·   2 月 20 日", 22)
            Duration(days[19])
            PairLine("节前七天", durationText(festival.take(7).sum()), "节后七天", durationText(festival.takeLast(7).sum()))
            Label("三月见", 32, red)
        }
    }
}

private class Page(val scale: Float) {
    fun d(n: Int) = (n * scale).dp

    @Composable
    fun Label(
        text: String, size: Int = 25, color: Color = ink, face: FontFamily = body,
        lines: Int = 1, modifier: Modifier = Modifier, tracking: Float = 0f,
    ) {
        BasicText(
            text, modifier,
            style = TextStyle(color = color, fontSize = (size * scale).sp, fontFamily = face,
                textAlign = TextAlign.Center, letterSpacing = (tracking * scale).sp,
                lineHeight = (size * scale * 1.33f).sp),
            maxLines = lines, overflow = TextOverflow.Ellipsis
        )
    }

    @Composable
    fun Hero(text: String, size: Int) = Label(text, size, red, digits)

    @Composable
    fun Count(count: Int, suffix: String) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(d(12))) {
            Hero(count.toString(), 88)
            Label(suffix, 30, red)
        }
    }

    @Composable
    fun Duration(ms: Long) {
        if (ms in 1..999) {
            Label("不足 1 秒", 38, red)
            return
        }
        val minutes = ms / 60000
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(d(10))) {
            if (minutes >= 60) {
                Hero((minutes / 60).toString(), 82)
                Label("小时", 26, red)
            }
            if (minutes < 60 || minutes % 60 != 0L) {
                Hero((if (minutes == 0L) ms / 1000 else minutes % 60).toString(), 82)
                Label(if (minutes == 0L) "秒" else "分", 26, red)
            }
        }
    }

    @Composable
    fun PairLine(left: String, a: String, right: String, b: String) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            for ((key, value) in listOf(left to a, right to b)) {
                if (key == right) Box(Modifier.size(d(1), d(54)).background(peach))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Label(key, 18, red, tracking = 2f)
                    Label(value, if (value.length > 10) 21 else 24)
                }
            }
        }
    }

    @Composable
    fun Track(song: Song?, days: Int, label: String, missing: String) {
        Label(label, 23)
        if (song == null) {
            Label(missing, 27, red)
            return
        }
        Label(song.title, if (song.title.length > 16) 35 else 46, red, lines = 2)
        Label(song.artist, 26)
        Divider()
        Label(song.detail, 28, red)
        if (days > 0) Label("二月里，有 $days 天听过这首歌", 21)
    }

    @Composable
    fun ArtistLine(index: Int, artist: Artist, peak: Long) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Hero(two(index + 1), 38)
            Spacer(Modifier.width(d(16)))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Label(artist.name, 25) }
                    Spacer(Modifier.width(d(12)))
                    Label("${artist.songs} 首", 18)
                    Spacer(Modifier.width(d(14)))
                    Label(durationText(artist.millis), 19, red)
                }
                Spacer(Modifier.height(d(9)))
                Box(Modifier.fillMaxWidth().height(d(4)).background(peach.copy(alpha = .4f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(artist.millis.toFloat() / peak).background(red))
                }
            }
        }
    }

    @Composable
    fun Calendar(days: LongArray) {
        val peak = days.max().coerceAtLeast(1)
        Column {
            Ticks("一", "二", "三", "四", "五", "六", "日")
            repeat(4) { week ->
                Row(Modifier.fillMaxWidth()) {
                    repeat(7) { column ->
                        val i = week * 7 + column
                        val ratio = sqrt(days[i].toFloat() / peak)
                        Box(Modifier.weight(1f).height(d(49)), contentAlignment = Alignment.Center) {
                            if (ratio > 0) Box(Modifier.size(d(38 + (8 * ratio).toInt()))
                                .background(peach.copy(alpha = .3f + ratio * .7f), CircleShape))
                            Label((i + 1).toString(), 20, if (ratio > 0) ink else ink.copy(alpha = .55f), digits)
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun Ticks(vararg titles: String) {
        Row(Modifier.fillMaxWidth()) {
            for (title in titles) Label(title, 17, red, modifier = Modifier.weight(1f))
        }
    }

    @Composable
    fun Bars(values: LongArray, peak: Int = -1, run: IntRange = IntRange.EMPTY) {
        Canvas(Modifier.fillMaxWidth().height(d(74))) {
            val step = size.width / values.size
            val max = values.max().coerceAtLeast(1L)
            values.forEachIndexed { i, value ->
                val x = (i + .5f) * step
                val y = size.height - step * .22f
                val color = when {
                    value == 0L -> peach.copy(alpha = .45f)
                    i == peak || i in run -> red
                    else -> peach
                }
                drawLine(color, Offset(x, y), Offset(x, y - (y - step * .22f) * value / max), step * .44f, StrokeCap.Round)
            }
        }
    }

    @Composable
    fun Divider() {
        Canvas(Modifier.size(d(184), d(12))) {
            val mid = center
            drawLine(peach, Offset(0f, mid.y), Offset(mid.x - size.height, mid.y), scale)
            drawLine(peach, Offset(mid.x + size.height, mid.y), Offset(size.width, mid.y), scale)
            drawCircle(red, size.height * .36f, mid)
        }
    }
}

@Composable
private fun Paper(scene: Int, number: Int, title: String, content: @Composable Page.() -> Unit) {
    val animate = LocalReportPageEntrance.current
    val enter = remember(animate) { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(enter) { if (animate) enter.animateTo(1f, tween(850)) }
    BoxWithConstraints(Modifier.fillMaxSize().background(paper)) {
        val unit = minOf(maxWidth.value / 540, maxHeight.value / 960)
        val page = remember(unit) { Page(unit) }
        val image = if (scene < 4) river else mountain
        Canvas(Modifier.fillMaxSize()) {
            val w = image.width / 2
            val h = image.height / 2
            val origin = IntOffset(scene % 2 * w + 2, scene % 4 / 2 * h + 2)
            val width = size.width.toInt()
            val height = size.height.toInt()
            // Leave room for all three artists above the willow canopy.
            val top = if (scene == 6) (height * .22f).toInt() else 0
            if (top > 0) {
                drawImage(image, srcOffset = origin, srcSize = IntSize(w - 4, h / 5),
                    dstSize = IntSize(width, top))
            }
            drawImage(image, srcOffset = origin, srcSize = IntSize(w - 4, h - 4),
                dstOffset = IntOffset(0, top), dstSize = IntSize(width, height - top))
        }
        val limit = listOf(594, 531, 550, 567, 511, 565, 472, 454)[scene]
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
            with(page) {
                Column(Modifier.fillMaxWidth().padding(horizontal = d(44)).padding(top = d(40))
                    .graphicsLayer {
                        alpha = enter.value
                        translationY = (1 - enter.value) * size.height * .04f
                    }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Label("二〇二七   ·   二月", 17, red, tracking = 2f)
                        Box(Modifier.weight(1f).padding(horizontal = d(17)).height(d(1)).background(peach))
                        Label(two(number), 23, red, digits)
                    }
                    Spacer(Modifier.height(d(21)))
                    Label(title, 65, red, brush, tracking = 3f)
                    Column(Modifier.fillMaxWidth().height(d(limit - 180)),
                        verticalArrangement = Arrangement.SpaceEvenly,
                        horizontalAlignment = Alignment.CenterHorizontally) { content() }
                }
            }
        }
    }
}
