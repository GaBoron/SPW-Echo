@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.reports

import androidx.compose.animation.core.Animatable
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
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
import kotlin.math.roundToInt
import kotlin.math.sin

private const val PAGE_TURN_MS = 400

private enum class ReturnMotion { FullTurn, ToCover, AfterPageTurn }

private class PageTurn(from: Int, val target: Int) {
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
            val active = pageTurn
            returning = when {
                active != null && active.target != 0 -> ReturnMotion.AfterPageTurn
                active != null || page != 0 -> ReturnMotion.ToCover
                else -> ReturnMotion.FullTurn
            }
        }
    }
    LaunchedEffect(pageTurn) {
        val active = pageTurn ?: return@LaunchedEffect
        active.progress.animateTo(1f, tween(PAGE_TURN_MS, easing = FastOutSlowInEasing))
        page = active.target
        pageTurn = null
    }
    LaunchedEffect(returning) {
        val motion = returning
        if (motion == null) {
            travel.animateTo(1f, tween(660, easing = FastOutSlowInEasing))
            return@LaunchedEffect
        }
        val duration = when (motion) {
            ReturnMotion.FullTurn -> (560 * travel.value).roundToInt().coerceAtLeast(1)
            ReturnMotion.ToCover -> 590
            ReturnMotion.AfterPageTurn -> 870
        }
        coroutineScope {
            launch { travel.animateTo(0f, tween(duration, easing = FastOutSlowInEasing)) }
            if (motion != ReturnMotion.FullTurn) {
                // Continue the in-flight flip while the deck starts its journey back to the shelf.
                snapshotFlow { pageTurn }.first { it == null }
                if (page != 0) {
                    pageTurn = PageTurn(page, 0)
                    snapshotFlow { pageTurn }.first { it == null }
                }
            }
        }
        onClosed()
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
            val fullTurn = returning == null || returning == ReturnMotion.FullTurn
            Box(
                Modifier
                    .absoluteOffset {
                        val center = lerp(origin(), destination, travel.value).center
                        IntOffset((center.x - destination.width / 2).roundToInt(), (center.y - destination.height / 2).roundToInt())
                    }
                    .size(width, height)
                    .graphicsLayer {
                        val bounds = lerp(origin(), destination, travel.value)
                        scaleX = bounds.width / destination.width
                        scaleY = bounds.height / destination.height
                        // The same rendered face turns through 180 degrees to show its mirrored back.
                        rotationY = if (fullTurn) travel.value * 360f else 0f
                        cameraDistance = size.width * 3
                    }
                    .pointerInput(Unit) {
                        // Captures empty areas of the report while leaving its children interactive.
                        awaitPointerEventScope { while (true) awaitPointerEvent() }
                    }
                    .semantics { contentDescription = card.title }
            ) {
                ReportDeck(card, page, pageTurn)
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
private fun ReportDeck(card: ReportCover, page: Int, turn: PageTurn?) {
    val shape = SaltTheme.shapes.large
    val stack = if (turn == null) listOf(page) else listOf(turn.target, page)
    for (index in stack) {
        key(index) {
            val motion = if (turn != null && index == page) {
                Modifier.zIndex(if (turn.progress.value < 0.5f) 1f else -1f)
                    .graphicsLayer {
                        val phase = turn.progress.value
                        rotationY = turn.direction * phase * 180f
                        translationX = turn.direction * size.width * 0.22f * sin(PI * phase).toFloat()
                        cameraDistance = size.width * 3
                    }
            } else {
                Modifier
            }
            Box(
                Modifier.fillMaxSize().then(motion).clip(shape).background(SaltTheme.colors.popup)
                    .border(1.dp, SaltTheme.colors.stroke, shape),
                content = card.pages[index]
            )
        }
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
