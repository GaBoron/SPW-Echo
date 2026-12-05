package dev.gaboron.echo.december

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.gaboron.echo.reportapi.LocalReportPageEntrance
import dev.gaboron.echo.reportapi.ReportArtwork
import dev.gaboron.echo.reportapi.ReportPage
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.jetbrains.skia.Data
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint

private object WinterArtwork {
    private fun resource(name: String) = requireNotNull(javaClass.getResourceAsStream("/winter/$name")).use { it.readBytes() }
    val paper by lazy { Image.makeFromEncoded(resource("paper.webp")).use { it.toComposeImageBitmap() } }
    val brush by lazy { Data.makeFromBytes(resource("WinterBrush.ttf")).use { FontMgr.default.makeFromData(it) } }
}

internal fun winterPages(listening: WinterListening, covers: List<ReportArtwork.Picture?> = emptyList(),
                         portraits: List<ReportArtwork.Picture?> = emptyList()): List<ReportPage> = listOf(
    ReportPage { ListeningTime(listening) },
    ReportPage { ThirtyOneDays(listening) },
    ReportPage { Favorite(listening.songs.firstOrNull(), covers.firstOrNull()) },
    ReportPage { SongList(listening.songs, covers) },
    ReportPage { ArtistBranch(listening.artists, portraits) },
    ReportPage { Discoveries(listening) },
    ReportPage { ListeningClock(listening.hours) },
    ReportPage { ClosingPage() },
)

private class Folio(private val unit: Float, private val elapsed: () -> Float) {
    fun fade(start: Int, duration: Int = 280): Float {
        val p = ((elapsed() - start) / duration).coerceIn(0f, 1f)
        return p * (2 - p)
    }

    @Composable
    fun Sketch(description: String? = null, draw: DrawScope.() -> Unit) {
        val modifier = if (description == null) Modifier else Modifier.semantics { contentDescription = description }
        Canvas(modifier.fillMaxSize()) {
            scale(size.width / 540f, size.height / 960f, Offset.Zero, draw)
        }
    }

    @Composable
    fun InkText(text: String, x: Int, y: Int, fontSize: Int, start: Int = 0, width: Int = 450,
                color: Color = Ink, center: Boolean = false, duration: Int = 300, slideY: Int = 0) {
        val font = remember(fontSize) { Font(WinterArtwork.brush, fontSize.toFloat()) }
        val paint = remember(color) { Paint().apply { this.color = color.toArgb(); isAntiAlias = true } }
        androidx.compose.runtime.DisposableEffect(font, paint) { onDispose { font.close(); paint.close() } }
        Sketch(text) {
            val alpha = fade(start, duration)
            if (alpha <= 0f) return@Sketch
            val measured = font.measureTextWidth(text)
            val fit = (width / measured.coerceAtLeast(1f)).coerceAtMost(1f)
            val left = x + if (center) (width - measured * fit) / 2 else 0f
            paint.alpha = (alpha * 255).roundToInt()
            val baseline = y + (1 - alpha) * slideY
            scale(fit, fit, Offset(left, baseline)) {
                drawContext.canvas.skiaCanvas.drawString(text, left, baseline, font, paint)
            }
        }
    }

    @Composable
    fun Copy(text: String, x: Int, y: Int, width: Int, size: Int = 21, start: Int = 0, lines: Int = 1,
             center: Boolean = false, color: Color = SoftInk, dx: Int = 0, dy: Int = 0, duration: Int = 300) {
        BasicText(text, Modifier.offset((x * unit).dp, (y * unit).dp).width((width * unit).dp).graphicsLayer {
            alpha = fade(start, duration)
            translationX = (dx * unit).dp.toPx() * (1 - alpha)
            translationY = (dy * unit).dp.toPx() * (1 - alpha)
        }, style = TextStyle(color = color, fontSize = (size * unit).sp, lineHeight = (size * unit * 1.32f).sp,
            textAlign = if (center) TextAlign.Center else TextAlign.Start), maxLines = lines,
            overflow = TextOverflow.Ellipsis)
    }

}

@Composable
private fun rememberPicture(picture: ReportArtwork.Picture?): ImageBitmap? = remember(picture) {
    picture ?: return@remember null
    try {
        Image.makeFromEncoded(picture.bytes()).use { it.toComposeImageBitmap() }
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    }
}

@Composable
private fun Folio(duration: Int = 1050, content: @Composable Folio.() -> Unit) {
    val playEntrance = LocalReportPageEntrance.current
    val settled = duration.toFloat()
    val time = remember { Animatable(if (playEntrance) 0f else settled) }
    if (playEntrance) LaunchedEffect(time, duration) {
        time.animateTo(settled, tween(duration, easing = LinearEasing))
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Paper)) {
        val paper = WinterArtwork.paper
        Canvas(Modifier.fillMaxSize()) {
            drawImage(paper, IntOffset.Zero, IntSize(paper.width, paper.height),
                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), alpha = .88f)
        }
        Folio(maxWidth.value / 540f) { if (playEntrance) time.value else settled }.content()
    }
}

@Composable
private fun ListeningTime(listening: WinterListening) = Folio(duration = 1180) {
    InkText("冬日拾音", 53, 140, 42, color = SealRed)
    InkText("听了多久", 51, 236, 78, start = 85)
    Copy("这个十二月，音乐陪伴了你这么久。", 57, 297, 425, size = 24, start = 190)
    val minutes = NumberFormat.getIntegerInstance(Locale.US).format(listening.totalMillis / 60_000)
    InkText(minutes, 48, 572, 174, start = 310, width = 430, duration = 410)
    Copy("分钟", 60, 595, 200, size = 28, start = 410, color = Ink)
    Sketch {
        val opacity = fade(670, 400)
        rotate(-12f, Offset(405f, 743f)) {
            val stem = Path().apply {
                moveTo(403f, 675f)
                cubicTo(436f, 640f, 388f, 604f, 407f, 573f)
            }
            drawPath(stem, Ink, alpha = opacity * .8f, style = Stroke(2.3f))
            leaf(383f, 611f, 73f, -51f, opacity)
            orange(405f, 754f, 79f, .94f, opacity)
        }
        brushMark(50f, 758f, 140f, Orange, opacity * .64f)
    }
}

@Composable
private fun ThirtyOneDays(listening: WinterListening) = Folio(duration = 910) {
    InkText("三十一日", 55, 148, 76)
    Copy("把一天的收听，收进一枚小橘子。", 61, 178, 430, start = 100)
    val peak = listening.days.maxOrNull() ?: 0
    val best = listening.days.indexOf(peak) + 1
    val active = listening.days.count { it > 0 }
    Sketch {
        val thread = Path().apply {
            moveTo(46f, 247f)
            cubicTo(132f, 223f, 344f, 265f, 485f, 243f)
        }
        drawPath(thread, Orange, alpha = fade(80) * .65f, style = Stroke(2f))
    }
    for ((i, time) in listening.days.withIndex()) {
        val col = i % 7
        val row = i / 7
        val x = 70 + 67 * col + listOf(-2, 2, -1, 3, -2)[row]
        val y = 310 + 93 * row + (col % 3 - 1) * 4
        val start = 130 + i * 19
        val fill = if (time == 0L || peak == 0L) 0f else .24f + .76f * sqrt(time.toFloat() / peak)
        Sketch("${i + 1} 日，${duration(time)}") {
            rotate((i % 5 - 2) * 5f, Offset(x.toFloat(), y.toFloat())) {
                orange(x.toFloat(), y.toFloat(), 20f + i % 4, fill, fade(start, 160))
            }
        }
        Copy((i + 1).toString(), x - 23, y + 27, 46, size = 17, start = start, center = true, duration = 160)
    }
    InkText("$active", 60, 858, 74, start = 550, width = 125)
    Copy("天有歌声", 177, 820, 286, size = 25, start = 560, color = Ink)
    Copy(if (peak > 0) "$best 日听得最久 · ${duration(peak)}" else "这个月还没有收听记录。",
        65, 886, 423, start = 620)
}

@Composable
private fun Favorite(song: RankedSong?, artwork: ReportArtwork.Picture?) = Folio(duration = 1180) {
    val cover = rememberPicture(artwork)
    InkText("心头好", 44, 154, 77, center = true)
    Sketch {
        val reveal = fade(170, 590)
        record(270f, 444f, 156f, reveal, -25f * (1 - reveal), cover)
    }
    Copy(song?.title ?: "这一页留给下一首心头好", 49, 689, 442, size = 42, start = 560, lines = 2,
        center = true, color = Ink, dy = 12)
    if (song != null) {
        Copy(song.credit, 54, 808, 432, size = 25, start = 645, center = true)
        Copy("${duration(song.millis)}　·　${song.plays} 次播放", 45, 866, 450, size = 23, start = 730, center = true)
    }
}

@Composable
private fun SongList(songs: List<RankedSong>, covers: List<ReportArtwork.Picture?>) = Folio(duration = 1200) {
    InkText("余音", 49, 147, 88)
    Copy("十二月反复听见的歌", 56, 177, 430, size = 23, start = 115)
    val peak = songs.firstOrNull()?.millis?.coerceAtLeast(1) ?: 1L
    if (songs.isEmpty()) Copy("有了喜欢的歌，再把它们写在这里。", 57, 403, 424, size = 23, lines = 2)
    for ((i, song) in songs.withIndex()) {
        val y = 265 + i * 128
        val start = 185 + i * 117
        val cover = rememberPicture(covers.getOrNull(i))
        InkText((i + 1).toString(), 53, y + 47, 57, start = start, width = 53, color = if (i == 0) SealRed else Ink)
        Copy(song.title, 193, y, 292, size = 28, start = start, color = Ink)
        Copy(song.credit, 193, y + 41, 158, size = 18, start = start + 25)
        Copy(duration(song.millis), 356, y + 41, 129, size = 18, start = start + 25)
        Sketch {
            val opacity = fade(start + 60, 395)
            if (cover == null) {
                drawRect(Orange, Offset(115f, y + 1f), Size(62f, 62f), alpha = .24f * fade(start))
                drawCircle(SoftInk, 15f, Offset(146f, y + 32f), alpha = fade(start), style = Stroke(2f))
                drawCircle(SoftInk, 2.5f, Offset(146f, y + 32f), alpha = fade(start))
            } else squarePhoto(cover, 146f, y + 32f, 62f, fade(start))
            brushMark(193f, y + 80f, (song.millis.toFloat() / peak * 276f).coerceAtLeast(5f) * opacity,
                listOf(SealRed, Orange, LeafGreen, Night, Orange)[i], opacity)
        }
    }
}

private data class FruitPosition(val x: Float, val y: Float, val labelX: Int, val labelY: Int, val labelWidth: Int)

@Composable
private fun ArtistBranch(artists: List<RankedArtist>, portraits: List<ReportArtwork.Picture?>) = Folio(duration = 1250) {
    InkText("同行者", 47, 146, 80)
    Copy("常听的声音，在枝头结成了果实。", 53, 177, 444, start = 130)
    val spots = listOf(FruitPosition(208f, 507f, 43, 469, 105), FruitPosition(394f, 382f, 242, 258, 163),
        FruitPosition(397f, 663f, 375, 513, 151), FruitPosition(139f, 754f, 54, 837, 176),
        FruitPosition(313f, 817f, 287, 889, 202))
    Sketch {
        val opacity = fade(95, 475)
        val branch = Path().apply {
            moveTo(-27f, 777f)
            cubicTo(71f, 779f, 86f, 668f, 169f, 580f)
            cubicTo(219f, 533f, 256f, 478f, 282f, 408f)
            cubicTo(318f, 324f, 400f, 286f, 542f, 236f)
            moveTo(173f, 575f)
            cubicTo(238f, 556f, 298f, 530f, 350f, 568f)
            quadraticTo(383f, 587f, 397f, 615f)
            moveTo(103f, 662f)
            cubicTo(175f, 708f, 259f, 684f, 314f, 779f)
            moveTo(285f, 403f)
            quadraticTo(352f, 303f, 396f, 328f)
            moveTo(169f, 580f)
            quadraticTo(191f, 480f, 208f, 449f)
            moveTo(103f, 662f)
            quadraticTo(143f, 680f, 139f, 709f)
        }
        drawPath(branch, Ink, alpha = opacity * .86f, style = Stroke(5f, cap = StrokeCap.Round))
        drawPath(branch, Orange, alpha = opacity * .5f, style = Stroke(1.6f))
        leaf(250f, 451f, 91f, -48f, opacity)
        leaf(341f, 339f, 66f, 160f, opacity)
        leaf(451f, 273f, 63f, -61f, opacity)
        leaf(280f, 547f, 81f, -29f, opacity)
        leaf(145f, 689f, 68f, 38f, opacity)
        leaf(286f, 747f, 74f, -123f, opacity)
    }
    if (artists.isEmpty()) Copy("还没有足够的艺人记录。", 61, 453, 414, size = 24)
    val peak = artists.firstOrNull()?.millis?.coerceAtLeast(1) ?: 1
    for ((i, artist) in artists.withIndex()) {
        val spot = spots[i]
        val start = 340 + i * 118
        val radius = 23 + 42 * sqrt(artist.millis.toFloat() / peak)
        val portrait = rememberPicture(portraits.getOrNull(i))
        Sketch { orange(spot.x, spot.y, radius, .94f, fade(start, 350), portrait) }
        Copy(artist.name, spot.labelX, spot.labelY, spot.labelWidth, size = 22, start = start + 70, color = Ink)
        Copy(duration(artist.millis), spot.labelX, spot.labelY + 30, maxOf(118, spot.labelWidth), size = 17, start = start + 90)
    }
}

@Composable
private fun Discoveries(listening: WinterListening) = Folio(duration = 1180) {
    InkText("拾得", 54, 144, 96)
    val pieces = listOf(Offset(44f, 220f), Offset(237f, 421f), Offset(61f, 625f))
    Sketch {
        for ((i, point) in pieces.withIndex()) {
            val reveal = fade(180 + i * 122, 410)
            val x = point.x + (1 - reveal) * if (i == 1) 48f else -36f
            val y = point.y + (1 - reveal) * 25f
            rotate(listOf(-6f, 8f, -4f)[i], Offset(x + 93f, y + 72f)) {
                val slip = Path().apply {
                    moveTo(x, y + 5f); lineTo(x + 236f, y); lineTo(x + 243f, y + 166f)
                    lineTo(x + 132f, y + 163f); lineTo(x + 24f, y + 172f); close()
                }
                drawPath(slip, listOf(Color(0xFFECCC98), Color(0xFFCCD2A7), Color(0xFFE8CBBA))[i], alpha = reveal * .64f)
                brushMark(x + 9, y + 161, 128f, SoftInk, reveal * .21f)
            }
        }
        leaf(375f, 252f, 91f, -36f, fade(490))
        leaf(111f, 519f, 58f, -117f, fade(620))
        leaf(423f, 750f, 98f, 56f, fade(730))
    }
    val counts = listOf(listening.songCount to "首歌", listening.artistCount to "位艺人", listening.albumCount to "张专辑")
    for ((i, entry) in counts.withIndex()) {
        val (value, label) = entry
        val x = pieces[i].x.toInt() + 22
        val y = pieces[i].y.toInt()
        InkText(value.toString(), x, y + 117, 106, start = 230 + i * 122, width = 185, slideY = 26 - i * 20)
        Copy(label, x + 4, y + 127, 200, size = 24, start = 320 + i * 122, color = Ink,
            dx = if (i == 1) 20 else -20, dy = 12)
    }
    Copy("这些声音，都是你在十二月拾到的。", 59, 892, 438, start = 720)
}

@Composable
private fun ListeningClock(hours: List<Long>) = Folio(duration = 1420) {
    InkText("朝暮之间", 40, 151, 78, center = true)
    val peak = hours.maxOrNull() ?: 0
    val best = hours.indexOf(peak)
    Sketch(if (peak > 0) "二十四小时收听分布，${hour(best)}最活跃" else "二十四小时收听分布，暂无记录") {
        val reveal = fade(140, 1080)
        val center = Offset(270f, 473f)
        drawArc(Ink, -90f, reveal * 360f, false, center - Offset(178f, 178f), Size(356f, 356f),
            alpha = .56f, style = Stroke(1.8f))
        drawArc(SoftInk, -90f, reveal * 360f, false, center - Offset(142f, 142f), Size(284f, 284f),
            alpha = .38f, style = Stroke(1.3f))
        for ((index, millis) in hours.withIndex()) {
            val progress = (reveal * 24 - index).coerceIn(0f, 1f)
            if (progress <= 0) continue
            val angle = index * 15f - 90f
            val color = if (index in 6..17) Orange else Night
            val length = if (peak == 0L) 0f else sqrt(millis.toFloat() / peak) * 61f
            drawLine(color, polar(center.x, center.y, 153f, angle), polar(center.x, center.y, 153f + length * progress, angle),
                strokeWidth = if (millis > 0) 10f else 2f, cap = StrokeCap.Round, alpha = progress * .95f)
            drawCircle(Ink, if (index % 6 == 0) 3.7f else 2f, polar(center.x, center.y, 179f, angle), progress * .78f)
        }
    }
    Copy("00", 237, 222, 66, size = 20, center = true, start = 200)
    Copy("06", 470, 460, 61, size = 20, center = true, start = 395)
    Copy("12", 237, 704, 66, size = 20, center = true, start = 605)
    Copy("18", 0, 460, 48, size = 20, center = true, start = 800)
    InkText(if (peak > 0) hour(best) else "静候", 125, 496, 53, start = 720, width = 290, center = true)
    if (peak > 0) Copy("最常响起的一个小时", 141, 518, 258, size = 19, start = 795, center = true)
    Copy(clockNote(if (peak > 0) best else null), 64, 818, 412, size = 25, start = 850, lines = 2, center = true)
}

@Composable
private fun ClosingPage() = Folio(duration = 1750) {
    InkText("冬日留声", 39, 315, 81, center = true, duration = 740)
    Copy("把十二月听过的歌，夹进这一册。", 62, 381, 416, size = 25, start = 270, center = true, duration = 620)
    Copy("以后再听见，冬天就又回来了一点。", 55, 437, 430, size = 21, start = 420, center = true, duration = 620)
    Sketch {
        val opacity = fade(930, 430)
        val y = 583f - (1 - opacity) * 47f
        rotate(-6f, Offset(270f, y + 47f)) {
            val seal = Path().apply {
                moveTo(223f, y + 1f); lineTo(316f, y + 4f); lineTo(319f, y + 91f)
                lineTo(224f, y + 95f); close()
            }
            drawPath(seal, SealRed, alpha = opacity * .91f, style = Stroke(4f))
            drawRoundRect(SealRed, Offset(230f, y + 9f), Size(80f, 77f), alpha = opacity * .13f)
        }
    }
    InkText("回响", 222, 642, 39, start = 930, width = 96, color = SealRed, center = true, duration = 430, slideY = -47)
    Copy("Echo　·　2026 年 12 月", 66, 841, 408, size = 19, start = 1200, center = true, duration = 450)
}

private fun duration(ms: Long): String = when {
    ms == 0L -> "0 分钟"
    ms < 60_000 -> "不足 1 分钟"
    ms < 3_600_000 -> "${ms / 60_000} 分钟"
    else -> "${ms / 3_600_000} 小时 ${ms / 60_000 % 60} 分"
}

private fun hour(hour: Int) = "%02d:00".format(Locale.ROOT, hour)

private fun clockNote(hour: Int?): String = when (hour) {
    null -> "日晷上还没有留下收听的刻痕。"
    in 0..5 -> "夜色最深的时候，你常把一首歌留在耳边。"
    in 6..10 -> "一天还很新，你已经让音乐先响了起来。"
    in 11..16 -> "白天走到一半，你常借一首歌歇一歇。"
    in 17..20 -> "天色暗下来时，音乐常陪你走完这一段路。"
    else -> "忙完一天，你常用音乐把夜晚慢慢收好。"
}
