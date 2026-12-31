package dev.gaboron.echo.annual

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.gaboron.echo.reportapi.LocalReportPageEntrance
import kotlin.math.sqrt

private val ink = Color(0xFF1D1B19)
private val orange = Color(0xFFFF8C21)
private val pale = Color(0xFFFFB56D)

@Composable
internal fun AnnualPage(index: Int, sheet: Sheet) {
    val animate = LocalReportPageEntrance.current
    val motion = remember(animate) { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(motion) { if (animate) motion.animateTo(1f, tween(960)) }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFFFCFAFA))) {
        val u = minOf(maxWidth.value / 540, maxHeight.value / 960)
        val record = sheet.rows.isNotEmpty() || sheet.bars.size == 12 && sheet.section != "Months"
        Canvas(Modifier.fillMaxSize()) {
            val s = size.width / 540

            val chart = sheet.bars.isNotEmpty()
            val x = when {
                record -> 353f
                chart -> 194f
                else -> 272f
            } * s
            val y = (300 + 62 * (1 - motion.value)) * s
            val radius = (135 + 34 * motion.value) * s
            drawRoundRect(Color(0xFFF1EEEA), Offset(16 * s, 16 * s), Size(x - 16 * s, 928 * s), CornerRadius(50 * s))
            clipRect(right = x) {
                drawCircle(Brush.radialGradient(
                    0f to orange, .52f to pale, 1f to Color(0x00FF9021),
                    center = Offset(x, y), radius = radius * 1.32f
                ), radius * 1.32f, Offset(x, y))
            }
            clipRect(left = x + s) {
                drawCircle(Brush.verticalGradient(listOf(pale, orange), y - radius, y + radius),
                    radius, Offset(x, y))
            }
            if (record) {
                clipRect(left = x + s) {
                    repeat(14) { i ->
                        drawCircle(ink.copy(alpha = .28f), radius * (.34f + .045f * i),
                            Offset(x, y), style = androidx.compose.ui.graphics.drawscope.Stroke(s))
                    }
                    drawCircle(ink, radius * .27f, Offset(x, y))
                    drawCircle(Color.White, radius * .045f, Offset(x, y))
                }
            } else if (chart) {
                val n = if (sheet.bars.size == 365) 52 else sheet.bars.size
                for (i in 0..n) {
                    val angle = Math.PI * i / n
                    val vector = Offset(kotlin.math.sin(angle).toFloat(), kotlin.math.cos(angle).toFloat())
                    val center = Offset(x, y)
                    drawLine(ink, center + vector * (radius + 9 * s),
                        center + vector * (radius + (if (i % 3 == 0) 28 else 18)*s), 2 * s)
                }
            }
        }
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
            @Composable
            fun label(text: String, x: Int, y: Int, size: Int, weight: FontWeight, lines: Int = 1,
                      width: Int = 480 - x, extra: Modifier = Modifier) {
                BasicText(text.replace('\n', ' '),
                    Modifier.offset((x * u).dp, (y * u).dp).width((width * u).dp).then(extra),
                    style = TextStyle(color = ink, fontSize = (size * u).sp, lineHeight = (size*1.28f * u).sp,
                        fontWeight = weight),
                    maxLines = lines, overflow = TextOverflow.Ellipsis)
            }
            label(sheet.section, 52, 52, 28, FontWeight.Bold)
            label((index + 1).toString().padStart(2, '0'), 450, 55, 21, FontWeight.Bold, width = 60)
            val recordWidth = if (record) 305f else 475f
            val large = (recordWidth / sheet.number.length / .65f).toInt().coerceAtMost(168)
            label(sheet.number, 46, 295 - (large * .65f).toInt(), large, FontWeight.Black,
                width = 486, extra = Modifier.graphicsLayer {
                    translationX = (motion.value - 1) * 42 * u * density
                    alpha = motion.value
                })
            label(sheet.unit, 54, 444, 26, FontWeight.Bold)
            val list = sheet.rows.isNotEmpty()
            val detail = Modifier.graphicsLayer {
                alpha = (motion.value * 1.5f - .5f).coerceIn(0f, 1f)
                translationY = (1 - alpha) * 24 * u * density
            }
            label(sheet.headline, 52, if (list) 516 else 530, if (list) 32 else 35,
                FontWeight.Bold, if (list) 1 else 2, extra = detail)
            label(sheet.note, 53, if (list) 570 else 643, 21, FontWeight.Normal, 2, extra = detail)
            sheet.rows.forEachIndexed { i, row ->
                label("0${i + 1}", 53, 646 + 46*i, 18, FontWeight.Bold, width = 42, extra = detail)
                label(row, 98, 642 + 46*i, 23, FontWeight.Medium, width = 393, extra = detail)
            }
            if (sheet.bars.isNotEmpty()) {
                if (record) label("每月收听时长", 54, 703, 16, FontWeight.Medium, extra = detail)
                Canvas(Modifier.offset((54 * u).dp, (730 * u).dp).size((432 * u).dp, (116 * u).dp)) {
                    val peak = sheet.bars.max().coerceAtLeast(1)
                    val calendar = sheet.bars.size > 24
                    val step = size.width / if (calendar) 53 else sheet.bars.size
                    sheet.bars.forEachIndexed { i, ms ->
                        val progress = (motion.value * 1.5f - .5f * i / sheet.bars.size).coerceIn(0f, 1f)
                        val ratio = progress * ms.toFloat() / peak
                        if (calendar) {
                            val center = Offset((i / 7 + .5f) * step, size.height*.25f + (i % 7 + .5f) * step)
                            drawCircle(if (ms > 0) orange else ink.copy(.22f),
                                step * (.16f + .31f * sqrt(ratio)), center)
                        } else {
                            val h = maxOf(size.height * ratio, size.height * .025f)
                            drawRoundRect(if (ms == peak) orange else if (ms == 0L) ink.copy(.18f) else ink,
                                Offset((i + .14f) * step, size.height - h), Size(step * .72f, h),
                                CornerRadius(step * .12f))
                        }
                    }
                }
            }
            val axis = when (sheet.bars.size) {
                4 -> listOf("Q1", "Q2", "Q3", "Q4")
                7 -> "一二三四五六日".map { it.toString() }
                12 -> (1..12).map { it.toString() }
                24 -> (0..23).map { if (it % 4 == 0) "${it}h" else "" }
                365 -> (1..12).map { it.toString() }
                else -> emptyList()
            }
            axis.forEachIndexed { i, value ->
                if (value.isNotEmpty()) label(value, 54 + ((i + .5) * 432 / axis.size).toInt() - 5 * value.length,
                    850, 16, FontWeight.Medium, width = 36)
            }
            label("2026   /   Annual", 54, 888, 19, FontWeight.Bold)
        }
    }
}
