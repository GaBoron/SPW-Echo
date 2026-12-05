@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.reports

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import dev.gaboron.echo.CoverTier
import dev.gaboron.echo.ReportService
import java.util.concurrent.TimeUnit

internal data class ReportUnlock(
    val footer: String,
    val nextLevel: NextLevel?,
    val settled: Boolean
) {
    data class NextLevel(val fraction: Float, val remaining: String)

    val description: String
        get() = listOfNotNull(nextLevel?.let { "下一级，${it.remaining}" }, footer, "等待正式发行".takeIf { settled })
            .joinToString("。")
}

internal fun ReportService.LockedEdition.unlock(): ReportUnlock {
    val tier = attained()
    val cover = when (tier) {
        CoverTier.NONE -> "未达标"
        CoverTier.STATIC -> "普通封面"
        CoverTier.DYNAMIC -> "动态封面"
    }
    val cycle = if (yearly()) "次年" else "次月"
    val next = if (needsProgress()) {
        val ordinary = TimeUnit.HOURS.toMillis(staticHours().toLong())
        val start = if (tier == CoverTier.STATIC) ordinary else 0L
        val end = if (tier == CoverTier.STATIC) TimeUnit.HOURS.toMillis(dynamicHours().toLong()) else ordinary
        val elapsed = listeningMs().coerceIn(start, end)
        val remaining = (end - elapsed + 59_999) / 60_000
        val hours = remaining / 60
        val minutes = remaining % 60
        val duration = when {
            hours == 0L -> "${minutes}分钟"
            minutes == 0L -> "${hours}小时"
            else -> "${hours}小时${minutes}分"
        }
        ReportUnlock.NextLevel((elapsed - start).toFloat() / (end - start), "还需$duration")
    } else null
    return ReportUnlock("${cycle}解锁：$cover", next, settled())
}

@Composable
internal fun BoxScope.ReportUnlockOverlay(unlock: ReportUnlock) {
    BoxWithConstraints(
        Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.38f)).clearAndSetSemantics {}
    ) {
        val density = LocalDensity.current
        unlock.nextLevel?.let { next ->
            val diameter = (maxWidth * 0.64f).coerceAtMost(144.dp)
            val fontSize = with(density) { (diameter * 0.092f).toSp().value.coerceIn(8f, 14f).sp }
            Box(
                Modifier.align(Alignment.Center).size(diameter)
                    .background(Color.Black.copy(alpha = 0.64f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Canvas(Modifier.matchParentSize()) {
                    val width = (size.minDimension * 0.032f).coerceAtLeast(1f)
                    val stroke = Stroke(width, cap = StrokeCap.Round)
                    val inset = width * 0.65f
                    val origin = Offset(inset, inset)
                    val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
                    drawArc(Color.White.copy(alpha = 0.30f), -90f, 360f, false, origin, arcSize, style = stroke)
                    if (next.fraction > 0f) {
                        drawArc(Color.White, -90f, 360f * next.fraction, false, origin, arcSize, style = stroke)
                    }
                }
                Column(Modifier.padding(horizontal = diameter * 0.10f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("下一级", color = Color.White.copy(alpha = 0.86f), style = SaltTheme.textStyles.sub,
                        fontSize = fontSize, lineHeight = fontSize * 1.3f, textAlign = TextAlign.Center)
                    Text(next.remaining, color = Color.White, style = SaltTheme.textStyles.main, fontWeight = FontWeight.SemiBold,
                        fontSize = fontSize, lineHeight = fontSize * 1.3f, textAlign = TextAlign.Center)
                }
            }
        }
        val footerSize = with(density) { (maxWidth * 0.061f).toSp().value.coerceIn(9f, 14f).sp }
        Text(
            unlock.footer,
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.76f))))
                .padding(start = 6.dp, end = 6.dp, top = 26.dp, bottom = 12.dp),
            color = Color.White,
            style = SaltTheme.textStyles.sub,
            fontSize = footerSize,
            lineHeight = footerSize * 1.3f,
            textAlign = TextAlign.Center,
            fontWeight = FontWeight.SemiBold
        )
    }
}
