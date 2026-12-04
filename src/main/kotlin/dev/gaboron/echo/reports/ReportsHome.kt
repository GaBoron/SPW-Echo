@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.reports

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.contentDescription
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
import dev.gaboron.echo.ListeningReport
import dev.gaboron.echo.ReportService
import dev.gaboron.echo.reports.editions.month.y2026m12.December2026
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.function.Supplier

internal data class ReportCover(
    val id: String,
    val title: String,
    val content: @Composable BoxScope.() -> Unit,
    val pages: List<@Composable BoxScope.() -> Unit> = listOf(content)
)

internal const val REPORT_CARD_RATIO = 9f / 16f

@Composable
internal fun rememberReportCollection(service: ReportService): State<ReportService.Collection> =
    produceState(service.collection(), service) {
        while (isActive) {
            value = service.collection()
            delay(500)
        }
    }

@Composable
internal fun ReportsHome(
    captureStatus: Supplier<CaptureStatus>,
    service: ReportService,
    visible: Boolean,
    padding: PaddingValues
) {
    val status by produceState(captureStatus.get(), captureStatus) {
        while (isActive) {
            value = captureStatus.get()
            delay(750)
        }
    }
    val collection by rememberReportCollection(service)
    val unread = collection.unread()
    LaunchedEffect(visible, unread, service) {
        if (visible) service.acknowledge(unread)
    }
    var opened by remember { mutableStateOf<OpenedReport?>(null) }
    LaunchedEffect(visible) {
        if (!visible) opened = null
    }
    val (yearly, monthly) = collection.reports().partition { it.yearly() }
    val card: (ListeningReport) -> ReportCover = { report ->
        val cover: @Composable BoxScope.() -> Unit = {
            when (report.id()) {
                December2026.period -> December2026.Cover()
                else -> Text(
                    reportTitle(report),
                    Modifier.align(Alignment.Center).padding(12.dp),
                    style = SaltTheme.textStyles.largeTitle,
                    textAlign = TextAlign.Center
                )
            }
        }
        ReportCover(report.id(), reportTitle(report), cover, listOf(cover, { ReportSummary(report) }))
    }
    val monthlyCovers = monthly.map(card)
    ReportsOverview(
        status, monthlyCovers, yearly.map(card), Modifier.padding(padding),
        openedId = opened?.card?.id,
        onOpen = { cover, origin -> if (visible && opened == null) opened = OpenedReport(cover, origin) }
    )
    if (visible) {
        opened?.let { current ->
            ReportViewer(current.card, current.origin) { opened = null }
        }
    }
}

private class OpenedReport(val card: ReportCover, val origin: () -> Rect)

private fun reportTitle(report: ListeningReport): String =
    if (report.yearly()) "${report.start().year} 年" else "${report.start().year} 年 ${report.start().monthValue} 月"

@Composable
private fun ReportSummary(report: ListeningReport) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(reportTitle(report), style = SaltTheme.textStyles.largeTitle)
        val seconds = report.listeningMs() / 1_000
        Text("收听时长 ${seconds / 3_600} 小时 ${seconds / 60 % 60} 分 ${seconds % 60} 秒")
        Text("活跃 ${report.activeDays()} 天 · 收听 ${report.tracksHeard()} 首")
        if (report.damagedFrames() > 0) Text("部分周记录损坏，报告使用可读取的数据。")
    }
}

@Composable
internal fun ReportsOverview(
    status: CaptureStatus,
    monthly: List<ReportCover>,
    yearly: List<ReportCover>,
    modifier: Modifier = Modifier,
    openedId: String?,
    onOpen: (ReportCover, () -> Rect) -> Unit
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
                ReportSection("月度报告", monthly, openedId, onOpen)
                ItemDivider()
                ReportSection("年度报告", yearly, openedId, onOpen)
            }
        }
        CaptureFooter(status)
    }
}

@Composable
private fun ReportSection(
    title: String,
    reports: List<ReportCover>,
    openedId: String?,
    onOpen: (ReportCover, () -> Rect) -> Unit
) {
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
            ReportShelf(reports, openedId, onOpen)
        }
    }
}

@Composable
private fun ReportShelf(reports: List<ReportCover>, openedId: String?, onOpen: (ReportCover, () -> Rect) -> Unit) {
    val gap = 16.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = ((maxWidth + gap) / (148.dp + gap)).toInt().coerceIn(1, 4)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            for (group in reports.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (report in group) {
                        key(report.id) {
                            ShelfCard(report, openedId == report.id, Modifier.weight(1f), onOpen)
                        }
                    }
                    repeat(columns - group.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun ShelfCard(
    report: ReportCover,
    opened: Boolean,
    modifier: Modifier,
    onOpen: (ReportCover, () -> Rect) -> Unit
) {
    val shape = SaltTheme.shapes.large
    var bounds by remember { mutableStateOf(Rect.Zero) }
    Box(
        modifier.aspectRatio(REPORT_CARD_RATIO)
            .onGloballyPositioned { bounds = it.boundsInWindow(clipBounds = false) }
            .alpha(if (opened) 0f else 1f)
            .clip(shape).background(SaltTheme.colors.popup)
            .border(1.dp, SaltTheme.colors.stroke, shape).semantics { contentDescription = report.title }
            .clickable(role = Role.Button, enabled = !opened) {
                if (!bounds.isEmpty) onOpen(report) { bounds }
            },
        content = report.content
    )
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
