@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.reports

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.moriafly.salt.ui.Icon
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.icons.SaltIcons
import com.moriafly.salt.ui.icons.ChevronRight
import kotlin.math.roundToInt

@Composable
internal fun ReportViewer(card: ReportCover, origin: () -> Rect, onClosed: () -> Unit) {
    val turn = remember { Animatable(0f) }
    var expanded by remember { mutableStateOf(true) }
    var page by remember { mutableIntStateOf(0) }
    val close = { expanded = false }
    LaunchedEffect(expanded) {
        val duration = if (expanded) 660 else (560 * turn.value).roundToInt().coerceAtLeast(1)
        turn.animateTo(if (expanded) 1f else 0f, tween(duration, easing = FastOutSlowInEasing))
        if (!expanded) onClosed()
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
                    .drawBehind { drawRect(Color.Black.copy(alpha = 0.67f * turn.value)) }
                    .semantics { contentDescription = "关闭报告" }
                    .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = close)
            )

            val phase = turn.value
            val back = phase > 0.25f && phase < 0.75f
            val shape = SaltTheme.shapes.large
            Box(
                Modifier
                    .absoluteOffset {
                        val center = lerp(origin(), destination, turn.value).center
                        IntOffset((center.x - destination.width / 2).roundToInt(), (center.y - destination.height / 2).roundToInt())
                    }
                    .size(width, height)
                    .graphicsLayer {
                        val bounds = lerp(origin(), destination, turn.value)
                        scaleX = bounds.width / destination.width
                        scaleY = bounds.height / destination.height
                        // The back of a rotated card uses the same plane with its facing reversed.
                        rotationY = turn.value * 360f - if (back) 180f else 0f
                        cameraDistance = size.width * 3
                    }
                    .clip(shape).background(SaltTheme.colors.popup)
                    .border(1.dp, SaltTheme.colors.stroke, shape)
                    .pointerInput(Unit) {
                        // Captures empty areas of the report while leaving its children interactive.
                        awaitPointerEventScope { while (true) awaitPointerEvent() }
                    }
                    .semantics { contentDescription = card.title }
            ) {
                if (phase <= 0.25f) {
                    card.content(this)
                } else if (!back) {
                    ReportPages(card, page)
                }
            }

            if (phase > 0.86f) {
                val ready = expanded && phase == 1f
                val arrowSize = minOf(40.dp, side * 0.8f)
                Row(
                    Modifier.align(Alignment.Center).graphicsLayer {
                        alpha = ((turn.value - 0.86f) / 0.14f).coerceIn(0f, 1f)
                    },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PageArrow(previous = true, enabled = ready && page > 0, arrowSize) { page-- }
                    Spacer(Modifier.width(width + side - arrowSize))
                    PageArrow(previous = false, enabled = ready && page < card.pages.lastIndex, arrowSize) { page++ }
                }
            }
        }
    }
}

@Composable
private fun ReportPages(card: ReportCover, page: Int) {
    AnimatedContent(
        targetState = page,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
            val direction = if (targetState > initialState) 1 else -1
            (slideInHorizontally(tween(260)) { direction * it / 4 } + fadeIn(tween(220)))
                .togetherWith(slideOutHorizontally(tween(260)) { -direction * it / 4 } + fadeOut(tween(180)))
        },
        label = "Report page"
    ) { index ->
        Box(Modifier.fillMaxSize(), content = card.pages[index])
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
