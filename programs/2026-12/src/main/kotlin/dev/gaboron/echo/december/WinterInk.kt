package dev.gaboron.echo.december

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

internal val Paper = Color(0xFFFAF4E5)
internal val Ink = Color(0xFF302B24)
internal val SoftInk = Color(0xFF64594A)
internal val Orange = Color(0xFFEAB35E)
internal val LeafGreen = Color(0xFF97AC50)
internal val SealRed = Color(0xFFAD5943)
internal val Night = Color(0xFF748375)

internal fun DrawScope.leaf(x: Float, y: Float, length: Float, angle: Float, opacity: Float = 1f) {
    if (opacity <= 0f) return
    val path = Path().apply {
        moveTo(x - length * .54f, y + length * .04f)
        cubicTo(x - length * .22f, y - length * .28f, x + length * .12f, y - length * .24f, x + length * .5f, y - length * .08f)
        cubicTo(x + length * .21f, y + length * .02f, x + length * .03f, y + length * .36f, x - length * .54f, y + length * .04f)
        close()
    }
    rotate(angle, Offset(x, y)) {
        drawPath(path, LeafGreen, alpha = opacity * .88f)
        drawPath(path, Ink, alpha = opacity * .82f, style = Stroke(length * .022f))
        drawLine(SoftInk, Offset(x - length * .58f, y + length * .065f), Offset(x + length * .36f, y - length * .045f),
            strokeWidth = length * .016f, alpha = opacity * .8f)
    }
}

internal fun DrawScope.orange(x: Float, y: Float, radius: Float, tint: Float, opacity: Float = 1f,
                              portrait: ImageBitmap? = null) {
    if (opacity <= 0f) return
    val body = Path().apply {
        moveTo(x - radius * .18f, y - radius * .87f)
        cubicTo(x - radius * .69f, y - radius * 1.04f, x - radius * 1.08f, y - radius * .49f, x - radius, y + radius * .14f)
        cubicTo(x - radius * .99f, y + radius * .68f, x - radius * .39f, y + radius * .95f, x + radius * .17f, y + radius * .9f)
        cubicTo(x + radius * .76f, y + radius * .86f, x + radius * 1.04f, y + radius * .57f, x + radius, y + radius * .03f)
        cubicTo(x + radius * .95f, y - radius * .52f, x + radius * .52f, y - radius * .98f, x - radius * .18f, y - radius * .87f)
        close()
    }
    if (tint > 0) {
        drawPath(body, Brush.linearGradient(listOf(Orange, Color(0xFFCB803B)), Offset(x - radius, y - radius),
            Offset(x + radius * .72f, y + radius)), alpha = opacity * tint)
        for (n in 0 until 15) {
            val point = polar(x, y, radius * (.23f + n % 4 * .16f), n * 137.5f)
            drawCircle(SealRed, radius * (.014f + n % 3 * .005f), point, opacity * tint * .38f)
        }
    }
    if (portrait != null) {
        clipPath(body) {
            squarePhoto(portrait, x, y, radius * 2.1f, opacity)
            drawPath(body, Orange, alpha = .19f * opacity)
        }
    }
    drawPath(body, Ink, alpha = opacity * if (tint > 0) .83f else .47f, style = Stroke(radius * .045f))
    val stem = Path().apply {
        moveTo(x - radius * .07f, y - radius * .67f)
        quadraticTo(x - radius * .06f, y - radius * .96f, x + radius * .12f, y - radius * 1.12f)
    }
    drawPath(stem, Ink, alpha = opacity * .75f, style = Stroke(radius * .056f, cap = StrokeCap.Round))
    if (tint > 0) leaf(x - radius * .22f, y - radius * 1.02f, radius * .59f, 13f, opacity)
}

internal fun DrawScope.record(x: Float, y: Float, radius: Float, opacity: Float, turn: Float, cover: ImageBitmap?) {
    if (opacity <= 0f) return
    val center = Offset(x, y)
    rotate(turn, center) {
        drawCircle(Brush.radialGradient(listOf(Color(0xFF594A3E), Ink, Color(0xFF231F1C)), center, radius), radius, center,
            alpha = opacity)
        for (n in 0..14) {
            val ring = radius * (.46f + n * .036f)
            drawArc(Paper, n * 27f, 300f + n % 3 * 12f, false, center - Offset(ring, ring), Size(ring * 2, ring * 2),
                alpha = opacity * (.1f + n % 3 * .03f), style = Stroke(1.2f))
        }
        val label = radius * .42f
        drawCircle(Orange, label, center, opacity)
        if (cover != null) {
            val aperture = Path().apply { addOval(androidx.compose.ui.geometry.Rect(center, label - 2f)) }
            clipPath(aperture) { squarePhoto(cover, x, y, label * 2, opacity) }
        } else {
            leaf(x + radius * .02f, y + radius * .17f, radius * .21f, -24f, opacity)
        }
        drawCircle(SealRed, label, center, opacity * .65f, style = Stroke(2f))
        drawCircle(Paper, radius * .035f, center, opacity)
        drawArc(Paper, 210f, 46f, false, center - Offset(radius * .83f, radius * .83f), Size(radius * 1.66f, radius * 1.66f),
            alpha = opacity * .43f, style = Stroke(3f, cap = StrokeCap.Round))
        drawCircle(Ink, radius * 1.018f, center + Offset(1f, 2f), opacity * .77f, style = Stroke(2f))
    }
}

internal fun DrawScope.squarePhoto(photo: ImageBitmap, x: Float, y: Float, edge: Float, opacity: Float) {
    val span = minOf(photo.width, photo.height)
    val target = edge.roundToInt().coerceAtLeast(1)
    drawImage(photo, srcOffset = IntOffset((photo.width - span) / 2, (photo.height - span) / 2),
        srcSize = IntSize(span, span), dstOffset = IntOffset((x - edge * .5f).roundToInt(), (y - edge * .5f).roundToInt()),
        dstSize = IntSize(target, target), alpha = opacity)
}

internal fun DrawScope.brushMark(x: Float, y: Float, width: Float, color: Color, opacity: Float) {
    if (width <= 0 || opacity <= 0) return
    val stroke = Path().apply {
        moveTo(x, y + 5f)
        cubicTo(x + width * .23f, y - 4f, x + width * .71f, y - 2f, x + width, y + 1f)
        lineTo(x + width * .91f, y + 7f)
        cubicTo(x + width * .57f, y + 6f, x + width * .37f, y + 12f, x + 2, y + 9f)
        close()
    }
    drawPath(stroke, color, alpha = opacity * .88f)
    drawLine(color, Offset(x + 6f, y + 11f), Offset(x + width * .82f, y + 7f), strokeWidth = 1.3f, alpha = opacity * .5f)
}

internal fun polar(x: Float, y: Float, distance: Float, degrees: Float): Offset {
    val radians = degrees * PI / 180.0
    return Offset(x + (distance * cos(radians)).toFloat(), y + (distance * sin(radians)).toFloat())
}
