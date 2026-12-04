@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.reports

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.ItemDivider
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import dev.gaboron.echo.CaptureStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.function.Supplier

internal data class ReportCover(val title: String, val artwork: Painter, val open: () -> Unit)

@Composable
internal fun ReportsHome(captureStatus: Supplier<CaptureStatus>, padding: PaddingValues) {
    val status by produceState(captureStatus.get(), captureStatus) {
        while (isActive) {
            value = captureStatus.get()
            delay(750)
        }
    }
    // Generated reports will be supplied by the report workflow. Playback logs are not reports.
    ReportsOverview(status, emptyList(), emptyList(), Modifier.padding(padding))
}

@Composable
internal fun ReportsOverview(
    status: CaptureStatus,
    monthly: List<ReportCover>,
    yearly: List<ReportCover>,
    modifier: Modifier = Modifier
) {
    Column(modifier.fillMaxSize()) {
        Box(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                Modifier.widthIn(max = 1120.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                ReportSection("月度报告", monthly)
                ItemDivider()
                ReportSection("年度报告", yearly)
            }
        }
        CaptureFooter(status)
    }
}

@Composable
private fun ReportSection(title: String, reports: List<ReportCover>) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(
            title,
            Modifier.semantics { heading() },
            style = SaltTheme.textStyles.largeTitle,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (reports.isEmpty()) {
            Box(
                Modifier.fillMaxWidth().heightIn(min = 116.dp).padding(horizontal = 8.dp, vertical = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "此周期还没有生成统计，先听歌吧......",
                    color = SaltTheme.colors.subText,
                    style = SaltTheme.textStyles.main,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            ReportShelf(reports)
        }
    }
}

@Composable
private fun ReportShelf(reports: List<ReportCover>) {
    val gap = 16.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = ((maxWidth + gap) / (148.dp + gap)).toInt().coerceIn(1, 4)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            for (group in reports.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (report in group) {
                        val shape = SaltTheme.shapes.large
                        Image(
                            painter = report.artwork,
                            contentDescription = report.title,
                            modifier = Modifier.weight(1f).aspectRatio(0.78f)
                                .clip(shape).border(1.dp, SaltTheme.colors.stroke, shape)
                                .clickable(role = Role.Button, onClick = report.open),
                            contentScale = ContentScale.Crop
                        )
                    }
                    repeat(columns - group.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun CaptureFooter(status: CaptureStatus) {
    val label = when (status) {
        CaptureStatus.STARTING -> "正在启动统计"
        CaptureStatus.RECORDING -> "正常统计中"
        CaptureStatus.PAUSED -> "统计已暂停"
        CaptureStatus.FAILED -> "统计异常"
        CaptureStatus.STOPPED -> "统计已停止"
    }
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterEnd
    ) {
        Text(
            label,
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = if (status == CaptureStatus.FAILED) SaltTheme.colors.error else SaltTheme.colors.subText,
            style = SaltTheme.textStyles.sub
        )
    }
}
