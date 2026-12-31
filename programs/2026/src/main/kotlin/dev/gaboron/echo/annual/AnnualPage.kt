package dev.gaboron.echo.annual

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.gaboron.echo.reportapi.LocalReportPageEntrance
import kotlin.math.min

internal val ink = Color(0xFF1D1B19)
internal val orange = Color(0xFFFF922D)
internal val paper = Color(0xFFFCFAF7)
internal val stone = Color(0xFFF0ECE6)

@Composable
internal fun AnnualPage(index: Int, sheet: Sheet, images: List<ImageBitmap?>) {
    val animate = LocalReportPageEntrance.current
    val motion = remember(animate, sheet) { Animatable(if (animate) 0f else 1f) }
    val duration = when (sheet.section) {
        "Days", "Hours", "Seasons", "2026" -> 1550
        "Artists", "Tracks", "Albums" -> 1330
        else -> 1100
    }
    LaunchedEffect(motion) {
        if (animate) motion.animateTo(1f, tween(duration, easing = LinearEasing))
    }
    val background = when (sheet.section) {
        "Hours", "Artists", "Finale", "Replay" -> ink
        "Peak", "2026" -> orange
        "Months", "Albums", "Reunion", "Quarters" -> stone
        else -> paper
    }
    val page = remember(sheet, motion, images) {
        Layout(sheet, images, if (background == ink) paper else ink) { motion.value }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(background)) {
        val scale = min(constraints.maxWidth / 540f, constraints.maxHeight / 960f)
        CompositionLocalProvider(LocalDensity provides Density(scale, 1f)) {
            with(page) {
                when {
                    sheet.rows.isNotEmpty() -> Ranking()
                    sheet.section == "Hours" -> Clock()
                    sheet.section == "Days" -> Calendar()
                    sheet.section == "Week" -> Week()
                    sheet.section == "Months" || sheet.section == "Quarters" -> Columns()
                    sheet.bars.isNotEmpty() -> Single()
                    else -> Poster()
                }
                text(sheet.section, 44, 45, 26)
                text((index + 1).toString().padStart(2, '0'), 452, 48, 21, 55)
                if (sheet.section != "2026") text("2026   /   Annual", 45, 892, 18)
            }
        }
    }
}

internal class Layout(
    val sheet: Sheet, val images: List<ImageBitmap?>, val fg: Color, private val time: () -> Float
) {
    fun progress(delay: Float = 0f, span: Float = 1f - delay) =
        FastOutSlowInEasing.transform(((time() - delay) / span).coerceIn(0f, 1f))

    fun enter(delay: Float, x: Int = 0, y: Int = 24) = Modifier.graphicsLayer {
        alpha = progress(delay, min(.52f, 1 - delay))
        translationX = x * density * (1 - alpha)
        translationY = y * density * (1 - alpha)
    }

    @Composable
    fun text(value: String, x: Int, y: Int, size: Int, width: Int = 496 - x, lines: Int = 1,
             color: Color = fg, effect: Modifier = Modifier, bold: Boolean = true) {
        BasicText(value.replace('\n', ' '), Modifier.offset(x.dp, y.dp).width(width.dp).then(effect),
            style = TextStyle(color = color, fontSize = size.sp, lineHeight = (size * 1.24f).sp,
                fontWeight = when {
                    !bold -> FontWeight.Normal
                    size >= 70 -> FontWeight.Black
                    else -> FontWeight.Bold
                }), maxLines = lines, overflow = TextOverflow.Ellipsis)
    }

    @Composable
    fun number(x: Int, y: Int, width: Int, limit: Int, effect: Modifier = enter(0f)) {
        val size = min(limit, (width / (.66f * sheet.number.length)).toInt())
        text(sheet.number, x, y, size, width, effect = effect)
    }

    @Composable
    fun caption(y: Int) {
        text(sheet.headline, 44, y, 34, lines = 2, effect = enter(.28f))
        text(sheet.note, 45, y + 98, 21, lines = 2, effect = enter(.43f), bold = false)
    }

    @Composable
    fun art(block: DrawScope.() -> Unit) {
        Canvas(Modifier.fillMaxSize()) {
            scale(size.width / 540, size.height / 960, Offset.Zero, block)
        }
    }
}

@Composable
internal fun Layout.Poster() {
    when (sheet.section) {
        "Annual" -> {
            art {
                val p = progress(0f, .8f)
                val center = Offset(268f, 364 + 135 * (1 - p))
                drawCircle(Brush.verticalGradient(listOf(Color(0xFFFFBB72), orange), 160f, 580f), 205f, center)
                clipRect(right = 268f) {
                    drawRoundRect(stone, Offset(16f, 100f), Size(306f, 755f), CornerRadius(56f))
                    drawCircle(Brush.radialGradient(listOf(orange, Color.Transparent), center, 246f), 246f, center)
                }
            }
            number(36, 236, 474, 193, enter(.12f, -82, 0))
            text(sheet.unit, 47, 493, 32)
            caption(635)
        }
        "Peak" -> {
            art {
                val p = progress()
                clipRect(top = 99f) {
                    repeat(15) { i ->
                        val r = (i + 1) * 23f
                        drawArc(ink, -90f, 360 * p, false, Offset(397 - r, 325 - r),
                            Size(2 * r, 2 * r), style = Stroke(1.4f))
                    }
                }
                drawCircle(paper, 220 * progress(.08f), Offset(251f, 373f))
            }
            text(sheet.unit, 143, 264, 29, effect = enter(.24f))
            number(96, 335, 350, 122, enter(.33f))
            caption(678)
        }
        else -> {
            art {
                repeat(10) { i ->
                    val p = progress(i * .04f)
                    drawCircle(if (i % 2 == 0) ink else orange, (340 - 31 * i) * p, Offset(270f, 924f))
                }
            }
            number(36, 116, 473, 148, enter(.02f, 0, -60))
            text(sheet.unit, 46, 308, 28)
            caption(402)
        }
    }
}
