package dev.gaboron.echo.annual

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.*
import kotlin.math.*

private fun DrawScope.sleeve(image: ImageBitmap?, x: Float, y: Float, side: Float, round: Boolean = false) {
    if (side < 1f) return
    val bounds = Rect(x, y, x + side, y + side)
    val mask = Path().apply {
        if (round) addOval(bounds) else addRoundRect(RoundRect(bounds, CornerRadius(side * .04f)))
    }
    clipPath(mask) {
        if (image == null) {
            drawRect(stone, bounds.topLeft, bounds.size)
            drawCircle(orange, side * .47f, bounds.center + Offset(side * .26f, 0f))
            drawCircle(ink, side * .17f, bounds.center)
            drawCircle(paper, side * .04f, bounds.center)
        } else {
            val n = min(image.width, image.height)
            drawImage(image, IntOffset((image.width - n) / 2, (image.height - n) / 2), IntSize(n, n),
                IntOffset(x.roundToInt(), y.roundToInt()), IntSize(side.roundToInt(), side.roundToInt()),
                filterQuality = FilterQuality.Medium)
        }
    }
}

private fun DrawScope.vinyl(center: Offset, radius: Float, angle: Float, dark: Boolean) {
    drawCircle(if (dark) orange else ink, radius, center)
    rotate(angle, center) {
        val shine = Brush.sweepGradient(listOf(Color.Transparent, Color.White.copy(.44f),
            Color.Transparent, Color.White.copy(.3f), Color.Transparent), center)
        repeat(18) { drawCircle(shine, radius * (.4f + it * .032f), center, style = Stroke(1.8f)) }
    }
    drawCircle(if (dark) ink else orange, radius * .34f, center)
    drawCircle(paper, 6f, center)
}

@Composable
internal fun Layout.Single() {
    val image = images.firstOrNull()
    val reverse = sheet.section in setOf("Finale", "Reunion")
    val disc = sheet.section in setOf("Replay", "Encore")
    val dark = fg == paper
    if (disc) {
        art {
            val p = progress(0f, .85f)
            val center = Offset(if (dark) 405f else 146f, 304 + 96 * (1 - p))
            vinyl(center, 201f, 240 * p, dark)
            sleeve(image, center.x - 105, center.y - 105, 210f, true)
        }
        val x = if (dark) 42 else 318
        number(x, 516, if (dark) 450 else 190, 82, enter(.18f, if (dark) -54 else 54, 0))
        text(sheet.unit, if (dark) 46 else 238, 628, 23, 276)
        caption(681)
    } else {
        number(40, 110, 280, 91, enter(.02f, if (reverse) 72 else -72, 0))
        text(sheet.unit, 46, 232, 24, 448)
        art {
            val p = progress(.12f)
            val x = if (reverse) 210f else 46f
            val sign = if (reverse) -1 else 1
            val y = 317 + (1 - progress(0f, .58f)) * 54
            vinyl(Offset(x + 141 + 164 * p * sign, y + 141), 138f, 190 * p * sign, dark)
            sleeve(image, x, y, 282f)
        }
        caption(648)
    }
    val peak = sheet.bars.max().coerceAtLeast(1)
    art {
        sheet.bars.forEachIndexed { i, ms ->
            val p = progress(.28f + i * .028f, .4f)
            val h = 3 + 34 * ms.toFloat() / peak * p
            drawRoundRect(if (ms == peak) orange else fg.copy(.5f), Offset(208f + 24 * i, 870 - h),
                Size(15f, h), CornerRadius(4f))
        }
    }
    text("每月收听时长", 46, 847, 17, effect = enter(.4f), bold = false)
}

@Composable
internal fun Layout.Ranking() {
    val artist = sheet.section == "Artists"
    val albums = sheet.section == "Albums"
    val seasons = sheet.section == "Seasons"
    val tracks = sheet.section == "Tracks"
    val hasImages = images.any { it != null }
    if (seasons) {
        text(sheet.headline, 44, 119, 35)
        text("${sheet.number} ${sheet.unit}   /   ${sheet.note}", 45, 187, 18, bold = false)
        sheet.rows.forEachIndexed { i, line ->
            val x = 45 + (i % 2) * 237
            val y = 267 + (i / 2) * 300
            val delay = i * .115f
            art {
                val p = progress(delay, .62f)
                rotate((1 - p) * (if (i % 2 == 0) -16 else 16), Offset(x + 94f, y + 94f)) {
                    sleeve(images.getOrNull(i), x + 94 * (1 - p), y + 94 * (1 - p), 188 * p)
                }
            }
            text(line.substringBefore("    "), x, y + 199, 17, 210, effect = enter(delay))
            text(line.substringAfter("    "), x, y + 227, 23, 210, 2, effect = enter(delay + .1f))
        }
        return
    }
    if (artist || albums) {
        art {
            val p = progress(0f, .66f)
            if (artist) {
                drawCircle(orange, 113 * p, Offset(409f, 205f))
                sleeve(images.firstOrNull(), 388 - 103 * p, 207 - 103 * p, 206 * p, true)
            } else {
                for (i in min(2, sheet.rows.lastIndex) downTo 0) {
                    val center = Offset(369f + i * 18 * p, 210f)
                    rotate((i - 1) * 13 * p, center) {
                        sleeve(images.getOrNull(i), center.x - 85, center.y - 85, 170f)
                    }
                }
            }
        }
        number(40, 109, 230, 100)
        text(sheet.unit, 46, 253, 21, 248)
    } else {
        art {
            drawRoundRect(orange, Offset(42f, 125f), Size(455 * progress(0f, .65f), 108f), CornerRadius(54f))
        }
        number(75, 133, 201, 70)
        text(sheet.unit, 274, 162, 24)
    }
    text(sheet.headline, 44, if (tracks) 268 else 340, 34)
    text(sheet.note, 46, if (tracks) 326 else 397, 19, bold = false)
    sheet.rows.forEachIndexed { i, line ->
        val y = if (tracks) 396 + 95 * i else 453 + 84 * i
        val delay = .08f + i * .11f
        val effect = enter(delay, if (albums) 0 else 55, if (albums) 52 else 0)
        val x = if (hasImages) 183 else 112
        if (hasImages) {
            art {
                val p = progress(delay, .48f)
                sleeve(images.getOrNull(i), 106f, y + 32 * (1 - p), 65 * p, artist)
            }
        }
        text("0${i + 1}", 45, y + 9, 30, 56, color = if (i == 0) orange else fg, effect = effect)
        text(line.substringAfter("    "), x, y, 24, effect = effect)
        text(line.substringBefore("    "), x, y + 37, 18, effect = effect, bold = false)
    }
}
