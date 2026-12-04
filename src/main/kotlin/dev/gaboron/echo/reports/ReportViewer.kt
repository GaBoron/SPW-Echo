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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import kotlin.math.roundToInt
import kotlin.math.sin

private const val PAGE_TURN_MS = 510
// Skiko multiplies cameraDistance by 72 when projecting a layer in pixels.
private const val CAMERA_DISTANCE_PER_PIXEL = 1.45f / 72f
private val rewindTravelEasing = CubicBezierEasing(0.35f, 0.12f, 0.65f, 0.88f)

private enum class ReturnMotion { Cover, Pages }

private class PageTurn(from: Int, val target: Int, val durationMs: Int = PAGE_TURN_MS) {
    val direction = if (target > from) -1f else 1f
    val progress = Animatable(0f)
}

@Composable
internal fun ReportViewer(card: ReportCover, origin: () -> Rect, onClosed: () -> Unit) {
    val travel = remember { Animatable(0f) }
    var page by remember { mutableIntStateOf(0) }
    var pageTurn by remember { mutableStateOf<PageTurn?>(null) }
    var returning by remember { mutableStateOf<ReturnMotion?>(null) }
    val close: () -> Unit = {
        if (returning == null) {
            returning = if (page == 0 && pageTurn == null) ReturnMotion.Cover else ReturnMotion.Pages
        }
    }
    LaunchedEffect(pageTurn) {
        val active = pageTurn ?: return@LaunchedEffect
        active.progress.animateTo(1f, tween(active.durationMs, easing = FastOutSlowInEasing))
        page = active.target
        pageTurn = null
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
                val active = pageTurn
                val depth = active?.target ?: page
                val rewindDuration = (1_200 / depth.coerceAtLeast(1)).coerceIn(240, 420)
                val duration = (active?.durationMs ?: 0) + depth * rewindDuration + 100
                coroutineScope {
                    launch { travel.animateTo(0f, tween(duration, easing = rewindTravelEasing)) }
                    // Preserve an in-flight flip and then reveal every preceding face during the return.
                    snapshotFlow { pageTurn }.first { it == null }
                    while (page > 0) {
                        pageTurn = PageTurn(page, page - 1, rewindDuration)
                        snapshotFlow { pageTurn }.first { it == null }
                    }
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
            Box(
                Modifier
                    .absoluteOffset {
                        val center = lerp(origin(), destination, travel.value).center
                        IntOffset((center.x - destination.width / 2).roundToInt(), (center.y - destination.height / 2).roundToInt())
                    }
                    .size(width, height)
                    .graphicsLayer {
                        val bounds = lerp(origin(), destination, travel.value)
                        val swing = turnArc(travel.value)
                        val angle = travel.value * 360f
                        val clearance = if (fullTurn) turnClearance(angle, swing) else 1f
                        scaleX = bounds.width / destination.width * clearance
                        scaleY = bounds.height / destination.height * clearance
                        if (fullTurn) {
                            // Keeping one face through the entire turn also mirrors the artwork on the back.
                            rotationY = angle
                            rotationX = -12f * swing
                            rotationZ = -5f * turnArc(travel.value * 2)
                        }
                        cameraDistance = size.width * CAMERA_DISTANCE_PER_PIXEL
                        this.shape = shape
                        shadowElevation = (12.dp * travel.value + 17.dp * swing).toPx()
                    }
                    .pointerInput(Unit) {
                        // Captures empty areas of the report while leaving its children interactive.
                        awaitPointerEventScope { while (true) awaitPointerEvent() }
                    }
                    .semantics { contentDescription = card.title }
            ) {
                ReportDeck(card, page, pageTurn) { if (fullTurn) travel.value * 360f else 0f }
            }

            if (phase > 0.86f) {
                val ready = returning == null && phase == 1f && pageTurn == null
                val arrowSize = minOf(40.dp, side * 0.8f)
                Row(
                    Modifier.align(Alignment.Center).graphicsLayer {
                        alpha = ((travel.value - 0.86f) / 0.14f).coerceIn(0f, 1f)
                    },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PageArrow(previous = true, enabled = ready && page > 0, arrowSize) {
                        pageTurn = PageTurn(page, page - 1)
                    }
                    Spacer(Modifier.width(width + side - arrowSize))
                    PageArrow(previous = false, enabled = ready && page < card.pages.lastIndex, arrowSize) {
                        pageTurn = PageTurn(page, page + 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportDeck(card: ReportCover, page: Int, turn: PageTurn?, deckAngle: () -> Float) {
    val shape = SaltTheme.shapes.large
    val stack = if (turn == null) listOf(page) else listOf(turn.target, page)
    for (index in stack) {
        key(index) {
            val flipping = turn?.takeIf { index == page }
            val motion = if (flipping != null) {
                Modifier.zIndex(if (flipping.progress.value < 0.5f) 1f else -1f)
                    .graphicsLayer {
                        val phase = flipping.progress.value
                        val swing = turnArc(phase)
                        val angle = flipping.direction * phase * 180f
                        val clearance = turnClearance(angle, swing)
                        scaleX = clearance
                        scaleY = clearance
                        rotationY = angle
                        rotationX = -15f * swing
                        rotationZ = flipping.direction * 7f * swing
                        translationX = flipping.direction * size.width * 0.24f * swing
                        translationY = -size.height * 0.045f * swing
                        cameraDistance = size.width * CAMERA_DISTANCE_PER_PIXEL
                        this.shape = shape
                        shadowElevation = (26.dp * swing).toPx()
                    }
            } else {
                Modifier
            }
            Box(
                Modifier.fillMaxSize().then(motion).clip(shape).background(SaltTheme.colors.popup)
                    .border(1.dp, SaltTheme.colors.stroke, shape)
                    .turnLighting {
                        if (flipping == null) deckAngle() else flipping.direction * flipping.progress.value * 180f
                    },
                content = card.pages[index]
            )
        }
    }
}

private fun turnArc(phase: Float): Float = sin(PI * phase).toFloat()

private fun turnClearance(angle: Float, swing: Float): Float {
    val depth = abs(turnArc(angle / 180f))
    return 1f - 0.34f * depth - 0.09f * swing
}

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
