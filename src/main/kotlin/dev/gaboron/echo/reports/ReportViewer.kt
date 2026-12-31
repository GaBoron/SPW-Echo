@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.reports

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.zIndex
import com.moriafly.salt.ui.Icon
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.icons.SaltIcons
import com.moriafly.salt.ui.icons.ChevronRight
import dev.gaboron.echo.reportapi.LocalReportPageEntrance
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val PAGE_TURN_MS = 760
private const val REWIND_TURN_MS = 300
// Skiko multiplies cameraDistance by 72 when projecting a layer in pixels.
private const val TRAVEL_CAMERA_PER_PIXEL = 2.5f / 72f
private const val HINGE_CAMERA_WIDTHS = 2.15f
private val rewindTravelEasing = CubicBezierEasing(0.35f, 0.12f, 0.65f, 0.88f)

private enum class ReturnMotion { Cover, Pages }

private class PageTurn(val from: Int, target: Int, val durationMs: Int) {
    val towardLeft = target > from
    val angleSign = if (towardLeft) 1f else -1f
    val progress = Animatable(0f)
}

@Composable
internal fun ReportViewer(card: ReportCover, origin: () -> Rect, onClosed: () -> Unit) {
    val travel = remember { Animatable(0f) }
    var page by remember { mutableIntStateOf(0) }
    val pageTurns = remember { mutableStateListOf<PageTurn>() }
    fun turnTo(target: Int, durationMs: Int) {
        pageTurns.add(PageTurn(page, target, durationMs))
        page = target
    }
    var returning by remember { mutableStateOf<ReturnMotion?>(null) }
    val close: () -> Unit = {
        if (returning == null) {
            returning = if (page == 0 && pageTurns.isEmpty()) ReturnMotion.Cover else ReturnMotion.Pages
        }
    }
    for (active in pageTurns) {
        key(active) {
            LaunchedEffect(active) {
                active.progress.animateTo(1f, tween(active.durationMs, easing = LinearEasing))
                pageTurns.remove(active)
            }
        }
    }
    LaunchedEffect(returning) {
        when (returning) {
            null -> travel.animateTo(1f, tween(770, easing = FastOutSlowInEasing))
            ReturnMotion.Cover -> {
                val duration = (675 * travel.value).roundToInt().coerceAtLeast(1)
                travel.animateTo(0f, tween(duration, easing = FastOutSlowInEasing))
                onClosed()
            }
            ReturnMotion.Pages -> {
                val depth = page
                val cadence = (630 / depth.coerceAtLeast(1)).coerceIn(112, 155)
                val firstDelay = if (pageTurns.isEmpty()) 0 else 100
                val duration = maxOf(
                    firstDelay + (depth - 1).coerceAtLeast(0) * cadence + REWIND_TURN_MS + 75,
                    pageTurns.maxOfOrNull { it.durationMs } ?: 0
                )
                coroutineScope {
                    launch { travel.animateTo(0f, tween(duration, easing = rewindTravelEasing)) }
                    // Stagger the leaves on the animation clock so every turn starts before the last one lands.
                    val startedAt = withFrameNanos { it }
                    repeat(depth) { index ->
                        val due = startedAt + (firstDelay + index * cadence) * 1_000_000L
                        var frameTime = startedAt
                        while (frameTime < due) frameTime = withFrameNanos { it }
                        turnTo(page - 1, REWIND_TURN_MS)
                    }
                    snapshotFlow { pageTurns.isEmpty() }.first { it }
                }
                onClosed()
            }
        }
    }

    Popup(
        popupPositionProvider = WindowOrigin,
        onDismissRequest = close,
        properties = PopupProperties(
            focusable = true,
            dismissOnClickOutside = false,
            clippingEnabled = false,
            usePlatformInsets = false
        )
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val side = minOf(56.dp, maxWidth * 0.18f)
            val width = minOf(maxWidth - side * 2, maxHeight * (0.9f * REPORT_CARD_RATIO))
            val height = width / REPORT_CARD_RATIO
            if (width <= 0.dp) return@BoxWithConstraints
            val destination = with(density) {
                val left = ((maxWidth - width) / 2).toPx()
                val top = ((maxHeight - height) / 2).toPx()
                Rect(left, top, left + width.toPx(), top + height.toPx())
            }

            Box(
                Modifier.matchParentSize()
                    .drawBehind { drawRect(Color.Black.copy(alpha = 0.67f * travel.value)) }
                    .semantics { contentDescription = "关闭报告" }
                    .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = close)
            )

            val phase = travel.value
            val fullTurn = returning != ReturnMotion.Pages
            val bounds = lerp(origin(), destination, phase)
            val angle = if (fullTurn) phase * 360f else 0f
            val clearance = 1f - 0.13f * abs(turnArc(angle / 180f))
            val scale = bounds.width / destination.width * clearance
            val shape = SaltTheme.shapes.large.atCardScale(scale)
            val viewport = with(density) { Size(maxWidth.toPx(), maxHeight.toPx()) }
            Box(
                Modifier
                    .zIndex(2f)
                    .absoluteOffset {
                        val center = bounds.center
                        IntOffset((center.x - destination.width / 2).roundToInt(), (center.y - destination.height / 2).roundToInt())
                    }
                    .size(width, height)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = bounds.height / destination.height * clearance
                        // One revolution around the vertical axis keeps the mirrored face on its actual back.
                        rotationY = angle
                        cameraDistance = size.width * TRAVEL_CAMERA_PER_PIXEL
                        this.shape = shape
                        shadowElevation = (12.dp * phase + 17.dp * turnArc(phase)).toPx()
                    }
                    .pointerInput(Unit) {
                        // Captures empty areas of the report while leaving its children interactive.
                        awaitPointerEventScope { while (true) awaitPointerEvent() }
                    }
                    .semantics { contentDescription = card.title }
            ) {
                val playCover = card.dynamic && returning == null && phase == 1f && pageTurns.isEmpty()
                ReportDeck(card, page, pageTurns, destination.size, bounds, viewport, shape,
                    playCover, returning == null) { angle }
            }

            if (phase > 0.86f) {
                val ready = returning == null && phase == 1f && pageTurns.isEmpty()
                val arrowSize = minOf(40.dp, side * 0.8f)
                Row(
                    Modifier.align(Alignment.Center).zIndex(1f).graphicsLayer {
                        alpha = ((travel.value - 0.86f) / 0.14f).coerceIn(0f, 1f)
                    },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PageArrow(previous = true, enabled = ready && page > 0, arrowSize) {
                        turnTo(page - 1, PAGE_TURN_MS)
                    }
                    Spacer(Modifier.width(width + side - arrowSize))
                    PageArrow(previous = false, enabled = ready && page < card.pages.size, arrowSize) {
                        turnTo(page + 1, PAGE_TURN_MS)
                    }
                }
            }
        }
    }
}

// Resolve the theme's dp corners before the parent layer scales the entire deck.
private fun Shape.atCardScale(scale: Float): Shape {
    if (scale == 1f || scale <= 0f) return this
    return object : Shape {
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
            this@atCardScale.createOutline(
                size, layoutDirection, Density(density.density / scale, density.fontScale)
            )
    }
}

@Composable
private fun ReportDeck(
    card: ReportCover,
    page: Int,
    turns: List<PageTurn>,
    cardSize: Size,
    rect: Rect,
    viewport: Size,
    shape: Shape,
    playCover: Boolean,
    enterBody: Boolean,
    deckAngle: () -> Float
) {
    val edgePadding = with(LocalDensity.current) { 12.dp.toPx() }
    Box(Modifier.fillMaxSize()) {
        key(page) {
            ReportFace(card, page, Modifier, shape, playCover, enterBody, deckAngle)
        }
        for (turn in turns.asReversed()) {
            key(turn) {
                val margin = if (turn.towardLeft) rect.left else viewport.width - rect.right
                val sideRoom = (margin - rect.width * 0.22f - edgePadding).coerceAtLeast(0f)
                val endRoom = (minOf(rect.top, viewport.height - rect.bottom) - edgePadding).coerceAtLeast(0f)
                val rollLimit = minOf(atan2(sideRoom, rect.height), asin((2 * endRoom / rect.width).coerceIn(0f, 1f)))
                val pose = turn.pose(cardSize, (rollLimit * 180.0 / PI).toFloat())
                val camera = pose.cameraDistance(cardSize, rect, viewport, edgePadding / 2)
                val fold = Modifier.zIndex(if (pose.behind) -1f else 1f)
                    .then(if (pose.behind) Modifier.behindHinge(turn.towardLeft) else Modifier)
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(pose.contact.x, pose.contact.y)
                        translationX = (pose.axis - pose.contact.x) * size.width
                        translationY = (0.5f - pose.contact.y) * size.height
                        rotationY = pose.yaw
                        cameraDistance = camera
                    }
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(0.5f, 1f)
                        rotationZ = pose.roll
                    }
                ReportFace(card, turn.from, fold, shape, playCover = false, enterBody = false) { pose.yaw }
            }
        }
    }
}

private fun Modifier.behindHinge(towardLeft: Boolean): Modifier = drawWithContent {
    // The stationary page occludes its side of the hinge, including the reverse's projected corners.
    val left = if (towardLeft) -size.width else size.width
    val right = if (towardLeft) 0f else size.width * 2f
    clipRect(left = left, top = -size.height, right = right, bottom = size.height * 2f) {
        this@drawWithContent.drawContent()
    }
}

private data class PagePose(
    val axis: Float,
    val contact: Offset,
    val roll: Float,
    val yaw: Float,
    val behind: Boolean
)

private fun PageTurn.pose(size: Size, rollLimit: Float): PagePose {
    val manual = durationMs == PAGE_TURN_MS
    val scrub = if (manual) 0.24f else 0.15f
    val phase = progress.value
    val axis = if (towardLeft) 0f else 1f
    val fullRoll = -angleSign * minOf(if (manual) 13f else 6f, rollLimit)
    val rub = FastOutSlowInEasing.transform((phase / scrub).coerceIn(0f, 1f))
    val fold = FastOutSlowInEasing.transform(((phase - scrub) / (1f - scrub)).coerceIn(0f, 1f))
    val roll = fullRoll * rub * (1f - fold)
    val hinge = Offset(axis * size.width, size.height / 2)
    val bottom = Offset(size.width / 2, size.height)
    // At the handoff, preserve the rubbed pose. During the fold, slide the contact from
    // the point already on the hinge to the opposite edge so the leaf settles under the deck.
    val start = rotateAbout(hinge, bottom, -fullRoll)
    val end = Offset((1f - axis) * size.width, hinge.y)
    val contact = if (fold == 0f) hinge else rotateAbout(lerp(start, end, fold), bottom, roll)
    val yaw = -angleSign * (8f * rub + 172f * fold)
    return PagePose(
        axis, Offset(contact.x / size.width, contact.y / size.height),
        roll, yaw, abs(yaw) >= 90f
    )
}

private fun PagePose.cameraDistance(size: Size, rect: Rect, viewport: Size, padding: Float): Float {
    var distance = size.width * HINGE_CAMERA_WIDTHS
    val radians = yaw * PI / 180.0
    val signedDepth = -sin(radians).toFloat()
    val horizontal = cos(radians).toFloat()
    val contactPoint = Offset(contact.x * size.width, contact.y * size.height)
    val bottom = Offset(size.width / 2, size.height)
    val axisX = rect.left + axis * rect.width
    val axisY = rect.center.y
    for (corner in listOf(Offset.Zero, Offset(size.width, 0f), Offset(0f, size.height), Offset(size.width, size.height))) {
        val relative = rotateAbout(corner, bottom, roll) - contactPoint
        val depth = relative.x * signedDepth
        if (depth <= 0f) continue
        val x = relative.x * horizontal * rect.width / size.width
        val y = relative.y * rect.height / size.height
        val roomX = (if (x < 0f) axisX else viewport.width - axisX) - padding
        val roomY = (if (y < 0f) axisY else viewport.height - axisY) - padding
        val reach = maxOf(abs(x) / roomX.coerceAtLeast(1f), abs(y) / roomY.coerceAtLeast(1f))
        // Bound the near corner's magnification by moving the camera back on the same fixed axis.
        distance = maxOf(distance, depth / (1f - reach.coerceAtMost(0.985f)))
    }
    return distance / 72f
}

private fun rotateAbout(point: Offset, pivot: Offset, degrees: Float): Offset {
    val radians = degrees * PI / 180.0
    val x = point.x - pivot.x
    val y = point.y - pivot.y
    return pivot + Offset((x * cos(radians) - y * sin(radians)).toFloat(), (x * sin(radians) + y * cos(radians)).toFloat())
}

@Composable
private fun ReportFace(
    card: ReportCover,
    page: Int,
    fold: Modifier,
    shape: Shape,
    playCover: Boolean,
    enterBody: Boolean,
    angle: () -> Float
) {
    Box(
        Modifier.fillMaxSize().then(fold).clip(shape).background(SaltTheme.colors.popup)
            .border(1.dp, SaltTheme.colors.stroke, shape)
            .turnLighting(angle)
    ) {
        if (page == 0) {
            card.cover(this, playCover)
        } else {
            val opacity = remember { Animatable(if (enterBody) 0f else 1f) }
            LaunchedEffect(enterBody) {
                if (enterBody) opacity.animateTo(1f, tween(220))
                else opacity.snapTo(1f)
            }
            Box(Modifier.fillMaxSize().graphicsLayer {
                alpha = opacity.value
                translationY = 6.dp.toPx() * (1f - opacity.value)
            }) {
                CompositionLocalProvider(LocalReportPageEntrance provides enterBody) {
                    card.pages[page - 1](this)
                }
            }
        }
    }
}

private fun turnArc(phase: Float): Float = sin(PI * phase).toFloat()

private fun Modifier.turnLighting(angle: () -> Float): Modifier = drawWithContent {
    drawContent()
    val normal = turnArc(angle() / 180f)
    val strength = abs(normal)
    if (strength > 0.005f) {
        val light = Color.White.copy(alpha = 0.24f * strength)
        val shade = Color.Black.copy(alpha = 0.38f * strength)
        val left = if (normal > 0) light else shade
        val right = if (normal > 0) shade else light
        drawRect(Brush.horizontalGradient(0f to left, 0.52f to Color.Transparent, 1f to right))
    }
}

@Composable
private fun PageArrow(previous: Boolean, enabled: Boolean, size: Dp, onClick: () -> Unit) {
    val label = if (previous) "上一页" else "下一页"
    Box(
        Modifier.size(size).clip(CircleShape)
            .background(Color.White.copy(alpha = if (enabled) 0.17f else 0.08f))
            .semantics { contentDescription = label }
            .clickable(role = Role.Button, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = SaltIcons.ChevronRight,
            contentDescription = null,
            modifier = Modifier.size(size * 0.6f).rotate(if (previous) 180f else 0f),
            tint = Color.White.copy(alpha = if (enabled) 1f else 0.38f)
        )
    }
}

private object WindowOrigin : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset = IntOffset.Zero
}
