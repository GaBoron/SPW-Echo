@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.reports

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val PAGE_TURN_MS = 720
private const val REWIND_TURN_MS = 300
// Skiko multiplies cameraDistance by 72 when projecting a layer in pixels.
private const val TRAVEL_CAMERA_PER_PIXEL = 2.5f / 72f
private const val HINGE_CAMERA_PER_PIXEL = 1.7f / 72f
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
                active.progress.animateTo(1f, tween(active.durationMs, easing = FastOutSlowInEasing))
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
            val shape = SaltTheme.shapes.large
            val currentBounds = { lerp(origin(), destination, travel.value) }
            val windowWidth = with(density) { maxWidth.toPx() }
            Box(
                Modifier
                    .absoluteOffset {
                        val center = currentBounds().center
                        IntOffset((center.x - destination.width / 2).roundToInt(), (center.y - destination.height / 2).roundToInt())
                    }
                    .size(width, height)
                    .graphicsLayer {
                        val bounds = currentBounds()
                        val swing = turnArc(travel.value)
                        val angle = travel.value * 360f
                        val clearance = if (fullTurn) 1f - 0.13f * abs(turnArc(angle / 180f)) else 1f
                        scaleX = bounds.width / destination.width * clearance
                        scaleY = bounds.height / destination.height * clearance
                        // One revolution around the vertical axis keeps the mirrored face on its actual back.
                        rotationY = if (fullTurn) angle else 0f
                        cameraDistance = size.width * TRAVEL_CAMERA_PER_PIXEL
                        this.shape = shape
                        shadowElevation = (12.dp * travel.value + 17.dp * swing).toPx()
                    }
                    .pointerInput(Unit) {
                        // Captures empty areas of the report while leaving its children interactive.
                        awaitPointerEventScope { while (true) awaitPointerEvent() }
                    }
                    .semantics { contentDescription = card.title }
            ) {
                ReportDeck(card, page, pageTurns, currentBounds, windowWidth) {
                    if (fullTurn) travel.value * 360f else 0f
                }
            }

            if (phase > 0.86f) {
                val ready = returning == null && phase == 1f && pageTurns.isEmpty()
                val arrowSize = minOf(40.dp, side * 0.8f)
                Row(
                    Modifier.align(Alignment.Center).graphicsLayer {
                        alpha = ((travel.value - 0.86f) / 0.14f).coerceIn(0f, 1f)
                    },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PageArrow(previous = true, enabled = ready && page > 0, arrowSize) {
                        turnTo(page - 1, PAGE_TURN_MS)
                    }
                    Spacer(Modifier.width(width + side - arrowSize))
                    PageArrow(previous = false, enabled = ready && page < card.pages.lastIndex, arrowSize) {
                        turnTo(page + 1, PAGE_TURN_MS)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportDeck(
    card: ReportCover,
    page: Int,
    turns: List<PageTurn>,
    bounds: () -> Rect,
    windowWidth: Float,
    deckAngle: () -> Float
) {
    Box(Modifier.fillMaxSize()) {
        key(page) {
            ReportFace(card, page, Modifier, deckAngle)
        }
        for (turn in turns.asReversed()) {
            key(turn) {
                val fold = Modifier.zIndex(if (turn.progress.value < 0.5f) 1f else -1f)
                    .graphicsLayer {
                        val pose = turn.progress.value
                        val rect = bounds()
                        val sideRoom = if (turn.towardLeft) rect.left else windowWidth - rect.right
                        val roomFraction = ((sideRoom - 12.dp.toPx()) / rect.width).coerceIn(0f, 0.85f)
                        val axis = if (turn.towardLeft) 0f else 1f
                        val contact = axis + turn.angleSign * minOf(0.11f, roomFraction * 0.62f) * turnArc(pose)
                        // Move the contact point across the outgoing leaf while its world-space hinge stays fixed.
                        transformOrigin = TransformOrigin(contact, 0.5f)
                        translationX = (axis - contact) * size.width
                        rotationY = turn.angleSign * pose * 180f
                        cameraDistance = size.width * HINGE_CAMERA_PER_PIXEL
                        if (pose > 0.5f) {
                            val outside = -cos(PI * pose).toFloat()
                            val fade = (outside / roomFraction.coerceAtLeast(0.015f)).coerceIn(0f, 1f)
                            alpha = 1f - fade * fade
                        }
                    }
                ReportFace(card, turn.from, fold) { turn.angleSign * turn.progress.value * 180f }
            }
        }
    }
}

@Composable
private fun ReportFace(card: ReportCover, page: Int, fold: Modifier, angle: () -> Float) {
    val shape = SaltTheme.shapes.large
    Box(
        Modifier.fillMaxSize().then(fold).clip(shape).background(SaltTheme.colors.popup)
            .border(1.dp, SaltTheme.colors.stroke, shape)
            .turnLighting(angle),
        content = card.pages[page]
    )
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
