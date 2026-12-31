package dev.gaboron.echo.annual

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import java.time.YearMonth
import kotlin.math.*

@Composable
internal fun Layout.Calendar() {
    val months = (1..12).map { YearMonth.of(2026, it) }
    number(36, 100, 340, 130, enter(0f, 0, -48))
    text(sheet.unit, 339, 192, 27)
    months.forEachIndexed { i, _ ->
        text((i + 1).toString().padStart(2, '0'), 44, 304 + 30 * i, 16, effect = enter(i * .042f, -24, 0))
    }
    art {
        val peak = sheet.bars.max().coerceAtLeast(1)
        var day = 0
        months.forEachIndexed { i, month ->
            repeat(month.lengthOfMonth()) { j ->
                val ms = sheet.bars[day++]
                val p = progress(i * .042f + j * .006f, .32f)
                val radius = if (ms > 0) 3f + 3.4f * sqrt(ms.toFloat() / peak) else 1.8f
                drawCircle(if (ms > 0) orange else ink.copy(.23f), p * radius,
                    Offset(89 + j * 13.3f, 315 + 30f * i))
            }
        }
    }
    caption(695)
}

@Composable
internal fun Layout.Columns() {
    val quarters = sheet.bars.size == 4
    val peak = sheet.bars.max().coerceAtLeast(1)
    if (quarters) {
        text(sheet.unit, 46, 123, 24)
        number(40, 154, 220, 170)
        art {
            sheet.bars.forEachIndexed { i, ms ->
                val p = progress(i * .12f, .62f)
                val center = Offset(160f + 217 * (i % 2), 411f + 164 * (i / 2))
                drawCircle(paper, 76 * p, center)
                drawCircle(if (ms == peak) orange else ink, 75 * sqrt(ms.toFloat() / peak) * p, center)
            }
        }
        sheet.bars.forEachIndexed { i, ms ->
            text("Q${i + 1}", 142 + 217 * (i % 2), 397 + 164 * (i / 2), 23,
                color = if (ms != peak && ms.toDouble() / peak > .1) paper else ink, effect = enter(i * .12f))
        }
    } else {
        number(38, 128, 234, 146)
        text(sheet.unit, 257, 213, 28)
        art {
            sheet.bars.forEachIndexed { i, ms ->
                val h = 6 + 296 * progress(i * .038f, .58f) * ms.toFloat() / peak
                drawRoundRect(if (ms == peak) orange else ink, Offset(47f + i * 38, 618 - h),
                    Size(26f, h), CornerRadius(13f))
            }
        }
        repeat(12) { i -> text("${i + 1}", 54 + 38 * i - if (i > 8) 5 else 0, 634, 17) }
    }
    caption(710)
}

@Composable
internal fun Layout.Week() {
    text(sheet.unit, 43, 123, 45)
    val peak = sheet.bars.max().coerceAtLeast(1)
    art {
        sheet.bars.forEachIndexed { i, ms ->
            val p = progress(i * .075f, .54f)
            val width = 12 + 358 * ms.toFloat() / peak * p
            drawRoundRect(if (ms == peak) orange else stone, Offset(120f, 236f + i * 60),
                Size(width, 42f), CornerRadius(21f))
        }
    }
    repeat(7) { i -> text("周${"一二三四五六日"[i]}", 46, 242 + i * 60, 22, effect = enter(i * .075f, -20, 0)) }
    caption(698)
}

@Composable
internal fun Layout.Clock() {
    val peak = sheet.bars.max().coerceAtLeast(1)
    art {
        val center = Offset(270f, 402f)
        sheet.bars.forEachIndexed { i, ms ->
            val a = (i * PI / 12).toFloat()
            val dir = Offset(sin(a), -cos(a))
            val p = progress(i * .028f, .35f)
            drawLine(if (ms == peak) orange else paper.copy(.85f), center + dir * 122f,
                center + dir * (122 + p * (10 + 70 * ms.toFloat() / peak)), 14f, StrokeCap.Round)
        }
        drawArc(orange, -90f, progress() * 360, false, Offset(164f, 296f), Size(212f, 212f), style = Stroke(2f))
    }
    text("00", 258, 158, 19)
    text("06", 479, 391, 19, 44)
    text("12", 258, 622, 19)
    text("18", 33, 391, 19)
    number(209, 324, 135, 100, enter(.16f, 0, -28))
    text(sheet.unit, 214, 451, 18, 160)
    caption(701)
}
