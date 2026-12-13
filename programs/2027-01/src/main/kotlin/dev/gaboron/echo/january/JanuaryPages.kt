package dev.gaboron.echo.january

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.gaboron.echo.reportapi.LocalReportPageEntrance
import dev.gaboron.echo.reportapi.ReportPage
import org.jetbrains.skia.Data
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Paint
import kotlin.math.sqrt

internal data class JanuaryFirst(val day: Int, val time: String, val title: String, val credit: String, val millis: Long)
internal data class JanuaryRepeat(val title: String, val credit: String, val firstDay: Int, val lastDay: Int)
internal data class JanuaryAlbum(val title: String, val credit: String, val days: Int, val songCount: Int, val millis: Long)
internal data class JanuaryPageData(
    val days: List<Long>, val songCount: Int, val first: JanuaryFirst?,
    val returningCount: Int, val returning: List<JanuaryRepeat>, val album: JanuaryAlbum?,
)

internal fun januaryPages(
    data: JanuaryPageData,
    albumCover: ImageBitmap? = null,
): List<ReportPage> = listOf(
    ReportPage { ListeningTime(data) },
    ReportPage { FirstPlay(data.first) },
    ReportPage { Calendar(data.days) },
    ReportPage { ReturningSongs(data.returningCount, data.returning) },
    ReportPage { Album(data.album, albumCover) },
    ReportPage { Closing() },
)

private val Paper = Color(0xFFF8F1DE)
private val Ink = Color(0xFF0A2346)
private val Blue = Color(0xFF153F88)
private val Red = Color(0xFFDF3926)
private val DarkRed = Color(0xFFC43423)

private val bodoni by lazy {
    val bytes = requireNotNull(JanuaryPageData::class.java.getResourceAsStream("/january/BodoniModa-Bold.ttf"))
        .use { it.readBytes() }
    Data.makeFromBytes(bytes).use { FontMgr.default.makeFromData(it) }
}

private fun two(value: Number) = value.toString().padStart(2, '0')

private fun durationText(millis: Long, seconds: Boolean = false): String {
    val h = millis / 3_600_000
    val m = millis / 60_000 % 60
    val s = millis / 1000 % 60
    return when {
        h > 0 -> "$h 小时 $m 分"
        m > 0 && seconds -> "$m 分 $s 秒"
        m > 0 -> "$m 分钟"
        s > 0 -> "$s 秒"
        millis > 0 -> "不足 1 秒"
        else -> "0 秒"
    }
}

private class Sheet(private val unit: Float, private val clock: () -> Float) {
    // Only the clock runs linearly. Every visible property uses the same cubic ease-out.
    fun reveal(at: Int, span: Int): Float {
        val left = 1f - ((clock() - at) / span).coerceIn(0f, 1f)
        return 1f - left * left * left
    }

    @Composable
    fun Layer(
        top: Int, height: Int, at: Int, span: Int = 330, dy: Int = 20, dx: Int = 0,
        stamp: Boolean = false, content: @Composable () -> Unit,
    ) {
        Box(Modifier.offset(y = (top * unit).dp).size((540 * unit).dp, (height * unit).dp).graphicsLayer {
            val t = reveal(at, span)
            alpha = t
            translationX = (dx * unit).dp.toPx() * (1 - t)
            translationY = (dy * unit).dp.toPx() * (1 - t)
            if (stamp) {
                scaleX = 1f + .08f * (1 - t)
                scaleY = scaleX
            }
        }) { content() }
    }

    @Composable
    fun Text(
        value: String, x: Int, top: Int, size: Int, width: Int = 456, color: Color = Ink,
        bold: Boolean = false, italic: Boolean = false, lines: Int = 1,
        align: TextAlign = TextAlign.Start, tilt: Float = 0f,
    ) {
        // Printing uses a fixed 540 × 960 layout, including when viewed as a small thumbnail.
        val em = size * unit / LocalDensity.current.fontScale
        BasicText(
            value,
            Modifier.offset((x * unit).dp, (top * unit).dp).width((width * unit).dp)
                .then(if (tilt == 0f) Modifier else Modifier.graphicsLayer { rotationZ = tilt }),
            style = TextStyle(
                color = color, fontSize = em.sp, lineHeight = (em * 1.25f).sp, fontFamily = FontFamily.Serif,
                fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
                fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal, textAlign = align,
            ),
            maxLines = lines, overflow = TextOverflow.Ellipsis,
        )
    }

    @Composable
    fun Print(description: String? = null, draw: DrawScope.() -> Unit) {
        val semantics = if (description == null) Modifier else Modifier.semantics { contentDescription = description }
        Canvas(semantics.fillMaxSize()) { scale(size.width / 540f, Offset.Zero, draw) }
    }

    @Composable
    fun Numeral(
        value: String, x: Int, baseline: Int, size: Int, width: Int, color: Color, right: Boolean = false,
    ) {
        val font = remember(size) { Font(bodoni, size.toFloat()) }
        val paint = remember(color) { Paint().apply { this.color = color.toArgb(); isAntiAlias = true } }
        DisposableEffect(font, paint) { onDispose { font.close(); paint.close() } }
        val measured = remember(font, value) { font.measureTextWidth(value).coerceAtLeast(1f) }
        val fit = (width / measured).coerceAtMost(1f)
        val left = if (right) x + width - measured * fit else x.toFloat()
        Print(value) {
            scale(fit, Offset(left, baseline.toFloat())) {
                drawContext.canvas.skiaCanvas.drawString(value, left, baseline.toFloat(), font, paint)
            }
        }
    }
}

@Composable
private fun Page(background: Color, number: Int? = null, content: @Composable Sheet.() -> Unit) {
    val animate = LocalReportPageEntrance.current
    val end = 1250
    val clock = remember(animate) { Animatable(if (animate) 0f else end.toFloat()) }
    if (animate) LaunchedEffect(clock) { clock.animateTo(end.toFloat(), tween(end, easing = LinearEasing)) }
    BoxWithConstraints(Modifier.fillMaxSize().background(background).clipToBounds()) {
        val sheet = Sheet(maxWidth.value / 540f) { clock.value }
        sheet.content()
        if (number != null) sheet.Layer(883, 57, 925, 270, dy = 8) {
            sheet.Text(number.toString(), 464, 9, 20, 38, if (background == Paper) Ink else Paper,
                italic = true, align = TextAlign.End)
        }
    }
}

@Composable
private fun ListeningTime(data: JanuaryPageData) = Page(Blue, 2) {
    val minutes = data.days.sum() / 60_000
    Layer(40, 80, 30, 280) { Text("一月，听了", 39, 16, 34, color = Paper, bold = true) }
    Layer(126, 212, 160, 390, dy = -28) {
        Numeral((minutes / 60).toString(), 35, 187, 186, 220, Paper, right = true)
        Text("小时", 265, 156, 27, 84, Paper, bold = true)
    }
    Layer(126, 130, 190, 530, dy = 0, dx = -36) { Print { bird(368f, 8f, .31f) } }
    Layer(320, 208, 400, 390, dy = -24) {
        Numeral(two(minutes % 60), 154, 186, 186, 269, Paper, right = true)
        Text("分钟", 433, 156, 27, 90, Paper, bold = true)
    }
    Print {
        clipRect(right = 540f * reveal(170, 830), bottom = 960f) {
            drawPath(Plates.ribbon, Paper, style = Stroke(2f))
            branch(-40f, 746f, .96f, Paper, Color(0xFFF96D4E))
        }
    }
    Layer(768, 120, 670, 380) {
        Text("这个月有", 42, 20, 24, 105, Paper)
        Numeral(data.days.count { it > 0 }.toString(), 148, 45, 42, 60, Paper)
        Text("天在听歌，", 210, 20, 24, 220, Paper)
        Text("一共听过", 42, 70, 24, 105, Paper)
        val songs = data.songCount.toString()
        val width = (songs.length * 28).coerceAtMost(220)
        Numeral(songs, 148, 95, 42, width, Paper)
        Text("首。", 148 + width, 70, 24, 85, Paper)
    }
}

@Composable
private fun FirstPlay(first: JanuaryFirst?) = Page(Paper, 3) {
    if (first != null) {
        val date = java.time.LocalDate.of(2027, 1, first.day)
        val weekday = "一二三四五六日"[date.dayOfWeek.value - 1]
        Layer(40, 70, 30, 230) {
            Text("1 月 ${first.day} 日", 42, 19, 31, 320, bold = true)
            Text("星期$weekday", 371, 27, 19, 120, Red, align = TextAlign.End)
        }
        Layer(100, 128, 130, 370, dy = -26) { Numeral(first.time, 35, 100, 113, 460, Red) }
    } else {
        Layer(60, 128, 30) { Text("一月", 40, 0, 84, color = Red, bold = true) }
    }
    Print {
        clipRect(right = 540f * reveal(230, 550), bottom = 960f) {
            drawLine(Blue, Offset(0f, 329f), Offset(540f, 329f), 1.5f)
            drawCircle(Red, 102f, Offset(277f, 383f))
            drawPath(Plates.farRidge, Color(0xFFAEC3D1))
            drawPath(Plates.nearRidge, Blue)
            drawPath(Plates.snow, Paper)
            bird(338f, 242f, .38f)
        }
    }
    Layer(558, 265, 660, 370) {
        Text("新年听的第一首", 42, 14, 20, color = Blue)
        if (first != null) {
            Text(first.title, 42, 58, 40, bold = true, lines = 2)
            Text(first.credit, 42, 181, 24, lines = 2)
        } else Text("没有可确认的起播记录", 42, 68, 32, bold = true)
    }
    if (first != null) Layer(846, 60, 850, 280) {
        Text("1 月 ${first.day} 日  ·  本次实听 ${durationText(first.millis, seconds = true)}", 43, 12, 18)
    }
}

@Composable
private fun Calendar(days: List<Long>) = Page(Paper, 4) {
    val peak = days.maxOrNull() ?: 0L
    val best = days.indexOf(peak)
    Layer(0, 266, 30, 420, dy = 17) {
        Text("听歌日历", 40, 59, 42, 280, bold = true)
        Text("Jan.", 355, 25, 43, 139, Red, bold = true, italic = true, align = TextAlign.End)
        Print {
            branch(314f, 189f, .54f)
            for (y in listOf(217f, 260f)) drawLine(Blue, Offset(37f, y), Offset(503f, y), 1.5f)
        }
        "一二三四五六日".forEachIndexed { i, c ->
            Text(c.toString(), 37 + i * 466 / 7, 227, 18, 66, if (i < 5) Blue else Red, align = TextAlign.Center)
        }
    }
    // Jan 1, 2027 is a Friday. Keep the five rows independent for the weekly stamp entrance.
    repeat(5) { row ->
        Layer(272 + row * 72, 76, 260 + row * 123, 290, dy = -4, stamp = true) {
            repeat(7) { col ->
                val i = row * 7 + col - 4
                if (i in days.indices) {
                    val center = 37 + (2 * col + 1) * 466 / 14
                    val tint = if (col < 5) Blue else Red
                    val time = days[i]
                    if (time > 0) Print("${i + 1} 日，${durationText(time)}") {
                        val radius = 5f + 20f * sqrt(time.toFloat() / peak)
                        drawCircle(tint.copy(alpha = .23f), radius, Offset(center.toFloat(), 38f))
                        if (i == best) drawCircle(Red, 28f, Offset(center.toFloat(), 38f), style = Stroke(2f))
                    }
                    Text((i + 1).toString(), center - 30, 24, 21, 60,
                        if (col < 5) Ink else DarkRed, bold = true, align = TextAlign.Center)
                }
            }
        }
    }
    Layer(654, 56, 770, 300) {
        Print {
            repeat(3) { drawCircle(Blue.copy(alpha = .24f), 4f + it * 3.5f, Offset(42f + it * 23f, 26f)) }
        }
        Text("圆点越大，当天听得越久", 114, 14, 17, 363, Blue)
    }
    Layer(788, 90, 940, 280) {
        val summary = if (peak <= 0L) "这个月没有听歌记录"
            else "1 月 ${best + 1} 日听得最久 · ${durationText(peak)}"
        Text(summary, 40, 19, 24, 465, bold = true, lines = 2)
    }
}

@Composable
private fun ReturningSongs(count: Int, songs: List<JanuaryRepeat>) = Page(DarkRed, 5) {
    Layer(14, 220, 50, 420, dy = -4, stamp = true) {
        Numeral(count.toString(), 36, 179, 162, 173, Paper, right = true)
        Text("首", 217, 148, 27, 55, Paper, bold = true)
        Print { bird(277f, 21f, .52f) }
    }
    Layer(249, 130, 310, 350) {
        Text("月初七天听过的歌，", 41, 13, 27, color = Paper)
        Text(if (count > 0) "到了月底，你又听了它们。" else "月底没有再听。", 41, 59, 27, color = Paper)
    }
    songs.take(3).forEachIndexed { i, song ->
        Layer(408 + i * 114, 114, 540 + i * 140, 290, dy = 0, dx = -18) {
            Print { drawLine(Paper, Offset(42f, 15f), Offset(498f, 15f), 1f) }
            Text(song.title, 42, 34, 26, color = Paper, bold = true)
            Text(song.credit, 42, 80, 18, 287, Paper)
            Text("01.${two(song.firstDay)} / 01.${two(song.lastDay)}", 335, 80, 18, 162, Paper, align = TextAlign.End)
        }
    }
    if (count == 0) Layer(415, 275, 540, 540, dx = -18, dy = 0) {
        Print { branch(-5f, 230f, 1.06f, Paper, Paper) }
    }
    Layer(830, 67, 970, 270) { Text("1 月 1 至 7 日　／　1 月 25 至 31 日", 42, 21, 17, color = Paper) }
}

@Composable
private fun Album(album: JanuaryAlbum?, cover: ImageBitmap?) = Page(Paper, 6) {
    val hasCover = album != null && cover != null
    Layer(39, 84, 30, 260) { Text("最多天听到的专辑", 43, 20, 32, bold = true) }
    Layer(128, 520, 170, 530, dy = -46) {
        Print(if (hasCover) album.title else null) {
            rotate(-4f, Offset(270f, 259f)) {
                translate(46f, 35f) {
                    drawRect(Ink.copy(alpha = .11f), Offset(5f, 6f), Size(448f, 448f))
                    drawRect(Blue, size = Size(448f, 448f))
                    if (album != null && cover != null) {
                        // A paper border frames the original; crop the longer edge without stretching it.
                        val side = minOf(cover.width, cover.height)
                        drawImage(cover, IntOffset((cover.width - side) / 2, (cover.height - side) / 2),
                            IntSize(side, side), IntOffset(11, 11), IntSize(426, 426))
                    } else {
                        clipRect(0f, 0f, 448f, 448f) {
                            drawPath(Plates.wires, Paper, style = Stroke(2f))
                            blossom(270f, 228f, 1.52f, Red)
                            blossom(104f, 300f, 1.04f, Paper)
                            blossom(400f, 85f, .77f, Paper)
                            blossom(408f, 310f, .57f, Paper)
                            drawPath(Plates.tails, Paper)
                        }
                    }
                }
            }
        }
        if (!hasCover && album != null) {
            Text(album.title, 57, 36, 39, 380, Paper, bold = true, tilt = -4f)
            Text(album.credit, 80, 426, 22, 382, Paper, bold = true, tilt = -4f)
        }
    }
    if (album == null) {
        Layer(673, 126, 520) { Text("没有可识别的专辑信息", 42, 8, 27, bold = true) }
    } else {
        if (hasCover) Layer(648, 102, 500, 340) {
            Text(album.title, 42, 5, 32, bold = true)
            Text(album.credit, 42, 56, 21)
        }
        val top = if (hasCover) 747 else 651
        Layer(top, 94, 520, 340, dy = -3, stamp = true) {
            Text("在", 40, 50, 26, 34)
            Numeral(album.days.toString(), 75, 78, 76, 95, Red, right = true)
            Text("个不同的日子里", 182, 50, 26, 310)
        }
        Layer(if (hasCover) 846 else 775, 62, 760, 300) {
            Text("听了 ${album.songCount} 首  ·  共 ${durationText(album.millis)}", 42, 18, 19)
        }
    }
}

@Composable
private fun Closing() = Page(Paper) {
    Print {
        val right = 540f * reveal(20, 250)
        for (y in listOf(85f, 662f)) clipRect(right = right, bottom = 960f) {
            repeat(45) { drawLine(Blue, Offset(it * 12f, y), Offset(it * 12f + 6f, y), 1.3f) }
        }
    }
    Layer(102, 260, 120, 410, dy = -25) {
        Numeral("31", 34, 213, 240, 241, Red)
        Text("一\n月\n\n星\n期\n日", 463, 37, 26, 36, Red, bold = true, lines = 6, align = TextAlign.Center)
    }
    Layer(210, 484, 230, 550, dy = 0, dx = -38) {
        Print {
            branch(-38f, 447f, 1.36f)
            rotate(3f, Offset(163f, 10f)) { bird(163f, 10f, .83f) }
        }
    }
    Layer(680, 116, 660, 330) { Text("二月见。", 42, 16, 38, color = Blue, bold = true) }
    Layer(846, 110, 860, 330, dy = -4, stamp = true) {
        Text("Echo", 43, 28, 40, 236, Blue, bold = true, italic = true)
        Print {
            rotate(-7f, Offset(447f, 53f)) {
                drawRect(Red, Offset(401f, 36f), Size(92f, 34f), style = Stroke(1.6f))
            }
        }
        Text("一月入藏", 401, 41, 18, 92, Red, bold = true, align = TextAlign.Center, tilt = -7f)
    }
}

private fun DrawScope.blossom(x: Float, y: Float, ratio: Float, color: Color) {
    translate(x, y) {
        scale(ratio, Offset.Zero) {
            repeat(6) { rotate(60f * it, Offset.Zero) { drawPath(Plates.petal, color) } }
            drawCircle(Blue, 12f, Offset.Zero)
        }
    }
}

private fun DrawScope.branch(x: Float, y: Float, ratio: Float, foliage: Color = Blue, berries: Color = Red) {
    translate(x, y) {
        rotate(15f, Offset.Zero) {
            scale(ratio, Offset.Zero) {
                drawPath(Plates.stems, foliage, style = Stroke(4.5f))
                drawPath(Plates.leaves, foliage)
                drawCircle(berries, 14f, Offset(88f, -157f))
                drawCircle(berries, 10f, Offset(113f, -176f))
                drawCircle(berries, 13f, Offset(212f, -220f))
                drawCircle(berries, 10f, Offset(237f, -212f))
                drawCircle(berries, 13f, Offset(293f, -146f))
                drawCircle(berries, 9f, Offset(314f, -161f))
                drawCircle(berries, 11f, Offset(268f, -87f))
                drawCircle(berries, 10f, Offset(165f, -51f))
            }
        }
    }
}

private fun DrawScope.bird(x: Float, y: Float, ratio: Float) {
    translate(x, y) {
        scale(ratio, Offset.Zero) {
            drawPath(Plates.outline, Paper)
            drawPath(Plates.outline, Paper, style = Stroke(14f, join = StrokeJoin.Round))
            Plates.plumage.forEach { (color, path) -> drawPath(path, color) }
            drawCircle(Paper, 5f, Offset(367f, 160f))
            drawCircle(Ink, 2.4f, Offset(368f, 159f))
        }
    }
}

private object Plates {
    // Original two-colour calendar plates. Parse each outline just once, not once per animation frame.
    private fun plate(svg: String): Path = PathParser().parsePathString(svg).toPath()

    val ribbon = plate("M-8 640C67 568 135 549 198 584 261 619 380 588 555 491")
    val farRidge = plate("M-12 394 72 348 107 380 154 357 275 438 311 408 345 428 424 361 480 391 558 359V521H-12Z")
    val nearRidge = plate("M-1 440 125 394 210 455 319 421 375 454 545 376V522H-1Z")
    val snow = plate("M0 493 104 461 170 436 298 483 443 433 545 482V497L398 483 326 508 151 468 0 508Z")
    val wires = plate("M-12 378 455 154M-10 337 454 113M-10 296 454 72")
    val petal = plate("M0 0C-30 -29 -33 -55 -10 -79L0 -73 10 -79C33 -55 30 -29 0 0Z")
    val tails = plate("M257 238C262 313 240 357 190 372 231 335 253 291 257 238M270 231C319 316 354 343 375 311 344 310 309 283 270 231")

    val stems = plate("M0 0C77 -67 154 -108 231 -125L306 -135M75 -53 86 -145M177 -108 239 -80 274 -87M138 -91 178 -181 219 -221")
    val leaves = plate(
        "M83 -121C47 -130 30 -148 33 -176 58 -173 74 -155 83 -121M78 -56C93 -99 114 -126 141 -139 138 -112 117 -84 78 -56" +
            "M110 -78C70 -69 45 -77 36 -101 59 -104 84 -96 110 -78M180 -176C147 -188 135 -209 144 -239 168 -227 180 -206 180 -176" +
            "M218 -121C241 -124 257 -140 268 -170 237 -163 220 -146 218 -121M211 -94C236 -67 263 -55 290 -58 277 -81 250 -93 211 -94" +
            "M184 -103C177 -73 183 -50 204 -34 213 -57 206 -80 184 -103M266 -130C295 -117 318 -113 333 -120 324 -137 302 -140 266 -130" +
            "M170 -154C200 -153 222 -166 235 -192 206 -193 184 -181 170 -154",
    )

    val outline = plate("M5 337 132 237C162 204 181 182 190 170L105 18C185 27 249 75 297 162 322 136 353 137 390 164L434 176 388 188C361 211 320 222 266 221L174 304 158 328 172 273Z")
    val plumage = listOf(
        Blue to plate("M6 337 152 203 213 154 248 199 181 276 157 327 174 271Z"),
        Blue to plate("M178 210C195 189 186 159 151 118L70 13C139 36 196 67 242 106 287 141 303 167 291 186L229 203Z"),
        Ink to plate("M218 195C231 126 204 66 137 13L230 44C275 66 302 102 310 151L308 182Z"),
        Paper to plate("M215 185C222 137 188 93 115 54 146 89 172 131 194 180L196 196Z"),
        Paper to plate("M239 122C268 129 288 148 300 177L261 178Z"),
        Ink to plate("M82 290C130 223 184 184 244 171 261 163 280 158 299 157 329 124 360 126 391 164L437 175 389 184C376 192 363 198 348 201 299 226 248 233 193 221Z"),
        Paper to plate("M160 243 224 196C253 196 284 190 317 178 324 192 338 197 357 194 338 213 305 227 260 236 242 240 223 242 204 242Z"),
        Blue to plate("M163 218C137 205 112 202 87 209L1 233 118 244 192 226C235 203 272 186 303 175 242 174 195 188 163 218Z"),
        Paper to plate("M120 234 69 233 102 217 158 214Z"),
        Blue to plate("M176 267 3 320 142 238Z"),
        Paper to plate("M134 257 56 297 142 252Z"),
    )
}
