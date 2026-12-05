@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.reports

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.background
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutBoundsHolder
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layoutBounds
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.ItemDivider
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import dev.gaboron.echo.CaptureStatus
import dev.gaboron.echo.CoverTier
import dev.gaboron.echo.ListeningReport
import dev.gaboron.echo.ReportAssets
import dev.gaboron.echo.ReportRelease
import dev.gaboron.echo.ReportService
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.future.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.function.Supplier
import kotlin.coroutines.resume

internal data class ReportCover(
    val id: String,
    val title: String,
    val cover: CoverFace,
    val pages: List<ReportPage> = emptyList(),
    val unlock: ReportUnlock? = null,
    val dynamic: Boolean = false,
    val pendingAssets: ReportRelease? = null,
    val savedSummary: ReportPage? = null,
    val preview: ReportService.PreviewEdition? = null
)

internal const val REPORT_CARD_RATIO = 9f / 16f

@Composable
internal fun rememberReportCollection(service: ReportService): MutableState<ReportService.Collection> {
    val collection = remember(service) { mutableStateOf(service.collection()) }
    LaunchedEffect(service) {
        while (isActive) {
            collection.value = service.collection()
            delay(500)
        }
    }
    return collection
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
    var collection by rememberReportCollection(service)
    val unread = collection.unread()
    LaunchedEffect(visible, unread, service) {
        if (visible) service.acknowledge(unread)
    }
    val previewMode = service.unlockedPreview()
    val trackingProgress = visible && !previewMode && collection.locked().any { it.needsProgress() }
    LaunchedEffect(trackingProgress, service) {
        while (trackingProgress && isActive) {
            service.refreshProgress()
            delay(15_000)
        }
    }
    var opened by remember { mutableStateOf<OpenedReport?>(null) }
    LaunchedEffect(visible) {
        if (!visible) opened = null
    }
    val designs = remember(service) { mutableStateMapOf<ReportRelease, ReportEditionDesign>() }
    fun registerDesign(release: ReportRelease, assets: ReportAssets) {
        designs.getOrPut(release) {
            ReportEditionDesign(assets) { service.requestCoverMotion(release).handle { motion, _ -> motion }.await() }
        }
    }
    val updateProgress = remember(service, visible) { MutableStateFlow(if (visible) 0 else null) }
    val updatePercent by updateProgress.collectAsState()
    var updateFailed by remember(service, visible) { mutableStateOf(false) }
    var updateApplied by remember(service, visible) { mutableStateOf(false) }
    LaunchedEffect(service, visible) {
        if (!visible) return@LaunchedEffect
        try {
            val result = service.refreshResources { updateProgress.value = it }.await()
            updateProgress.value = 95
            result.assets().forEach(::registerDesign)
            collection = service.collection()
            updateFailed = !result.complete()
            updateApplied = true
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            updateFailed = true
            updateProgress.value = null
        }
    }
    if (updateApplied) {
        SideEffect {
            updateProgress.value = null
            updateApplied = false
        }
    }
    val loadedDesigns = designs.toMap()
    val loadDesign: suspend (ReportRelease) -> Boolean = remember(service) {
        { release ->
            val artwork = suspendCancellableCoroutine<ReportAssets?> { continuation ->
                service.requestAssets(release).whenComplete { assets, _ -> continuation.resume(assets) }
            }
            if (artwork != null) registerDesign(release, artwork)
            artwork != null
        }
    }
    val (yearlyCovers, monthlyCovers) = remember(collection, loadedDesigns, previewMode) {
        val (yearly, monthly) = collection.reports().partition { it.yearly() }
        fun collected(report: ListeningReport): ReportCover {
            val release = report.release() ?: collection.releases()[report.id()]
            return reportCard(report, release, loadedDesigns[release], previewMode)
        }
        if (previewMode) {
            val (previewYears, previewMonths) = collection.previews().partition { it.yearly() }
            fun preview(edition: ReportService.PreviewEdition) = previewCard(edition, loadedDesigns[edition.release()])
            (previewYears.map(::preview) + yearly.map(::collected)) to (previewMonths.map(::preview) + monthly.map(::collected))
        } else {
            val (lockedYears, lockedMonths) = collection.locked().partition { it.yearly() }
            (lockedYears.map { lockedCard(it, loadedDesigns[it.cover()]) } + yearly.map(::collected)) to
                (lockedMonths.map { lockedCard(it, loadedDesigns[it.cover()]) } + monthly.map(::collected))
        }
    }
    ReportsOverview(
        status, monthlyCovers, yearlyCovers, Modifier.padding(padding),
        updatePercent = updatePercent,
        updateFailed = updateFailed,
        previewMode = previewMode,
        openedId = opened?.card?.id,
        playCoverMotion = visible && opened == null,
        loadDesign = loadDesign,
        onOpen = { cover, origin -> if (visible && opened == null) opened = OpenedReport(cover, origin) }
    )
    if (visible) {
        opened?.let { current ->
            OpenReport(current.card, current.origin, service) { opened = null }
        }
    }
}

private class OpenedReport(val card: ReportCover, val origin: () -> Rect)

@Composable
private fun OpenReport(card: ReportCover, origin: () -> Rect, service: ReportService, onClosed: () -> Unit) {
    val body by produceState(card.pages, card.id, card.preview, service) {
        if (card.preview != null) {
            val preview = service.requestPreview(card.preview).handle { body, _ -> body }.await()
            value = if (preview == null) {
                listOf({ ReportBodyUnavailable() })
            } else {
                val summary: ReportPage = { ReportSummary(preview.statistics()) }
                preview.pages().map(::programPage).ifEmpty {
                    ReportEditionDesign(preview.assets()) { null }.pages(preview.statistics())
                        .ifEmpty { listOf(summary) }
                }
            }
        } else if (card.savedSummary != null) {
            val pages = suspendCancellableCoroutine { continuation ->
                service.requestPages(card.id).whenComplete { pages, _ -> continuation.resume(pages) }
            }
            value = pages?.map(::programPage)?.ifEmpty { null } ?: listOf(card.savedSummary)
        }
    }
    ReportViewer(card.copy(pages = body), origin, onClosed)
}

private fun lockedCard(edition: ReportService.LockedEdition, design: ReportEditionDesign?): ReportCover {
    val start = edition.start()
    val period = if (edition.yearly()) "${start.year}年" else "${start.year}年${start.monthValue}月"
    return ReportCover(edition.id(), period, design?.cover ?: titleCover(period),
        unlock = edition.unlock(), pendingAssets = edition.cover().takeIf { design == null })
}

private fun previewCard(edition: ReportService.PreviewEdition, design: ReportEditionDesign?): ReportCover {
    val start = edition.start()
    val title = if (edition.yearly()) "${start.year}年" else "${start.year}年${start.monthValue}月"
    val release = edition.release()
    val preview = edition.takeIf { release != null && !release.coverOnly() }
    val pages: List<ReportPage> = if (preview != null) emptyList() else listOf({
        Text("本期暂无正文", Modifier.align(Alignment.Center), style = SaltTheme.textStyles.main)
    })
    return ReportCover(edition.id(), title, design?.cover ?: titleCover(title), pages,
        dynamic = true, pendingAssets = release.takeIf { design == null }, preview = preview)
}

private fun reportCard(report: ListeningReport, release: ReportRelease?, design: ReportEditionDesign?,
                       previewMode: Boolean): ReportCover {
    val title = reportTitle(report)
    val compiled = report.programResult() != null
    val summary: ReportPage = { ReportSummary(report) }
    val pages: List<ReportPage> = when {
        compiled -> emptyList()
        else -> design?.pages(report).orEmpty().ifEmpty { listOf(summary) }
    }
    return ReportCover(report.id(), title, design?.cover ?: titleCover(title), pages,
        dynamic = previewMode || report.coverTier() == CoverTier.DYNAMIC,
        pendingAssets = release.takeIf { design == null },
        savedSummary = summary.takeIf { compiled })
}

private fun titleCover(title: String): CoverFace = {
    Text(
        title,
        Modifier.align(Alignment.Center).padding(12.dp),
        style = SaltTheme.textStyles.largeTitle,
        textAlign = TextAlign.Center
    )
}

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
    updatePercent: Int?,
    updateFailed: Boolean,
    previewMode: Boolean,
    openedId: String?,
    playCoverMotion: Boolean,
    loadDesign: suspend (ReportRelease) -> Boolean,
    onOpen: (ReportCover, () -> Rect) -> Unit
) {
    val viewport = remember { LayoutBoundsHolder() }
    Column(modifier.fillMaxSize()) {
        Box(
            Modifier.weight(1f).fillMaxWidth().layoutBounds(viewport).verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                Modifier.widthIn(max = 1120.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                ReportSection("月度报告", monthly, openedId, viewport, playCoverMotion, loadDesign, onOpen)
                ItemDivider()
                ReportSection("年度报告", yearly, openedId, viewport, playCoverMotion, loadDesign, onOpen)
            }
        }
        CaptureFooter(status, updatePercent, updateFailed, previewMode)
    }
}

@Composable
private fun ReportSection(
    title: String,
    reports: List<ReportCover>,
    openedId: String?,
    viewport: LayoutBoundsHolder,
    playCoverMotion: Boolean,
    loadDesign: suspend (ReportRelease) -> Boolean,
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
            ReportShelf(reports, openedId, viewport, playCoverMotion, loadDesign, onOpen)
        }
    }
}

@Composable
private fun ReportShelf(
    reports: List<ReportCover>,
    openedId: String?,
    viewport: LayoutBoundsHolder,
    playCoverMotion: Boolean,
    loadDesign: suspend (ReportRelease) -> Boolean,
    onOpen: (ReportCover, () -> Rect) -> Unit
) {
    val gap = 16.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = ((maxWidth + gap) / (148.dp + gap)).toInt().coerceIn(1, 4)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            for (group in reports.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (report in group) {
                        key(report.id) {
                            ShelfCard(report, openedId == report.id, viewport, playCoverMotion, loadDesign,
                                Modifier.weight(1f), onOpen)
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
    viewport: LayoutBoundsHolder,
    playCoverMotion: Boolean,
    loadDesign: suspend (ReportRelease) -> Boolean,
    modifier: Modifier,
    onOpen: (ReportCover, () -> Rect) -> Unit
) {
    val shape = SaltTheme.shapes.large
    var bounds by remember { mutableStateOf(Rect.Zero) }
    var inViewport by remember { mutableStateOf(false) }
    val observed = Modifier.onVisibilityChanged(minDurationMs = 0L, minFractionVisible = 0.01f, viewportBounds = viewport) {
        inViewport = it
    }
    val load = inViewport && playCoverMotion
    LaunchedEffect(load, report.pendingAssets) {
        val release = report.pendingAssets ?: return@LaunchedEffect
        while (load && isActive && !loadDesign(release)) delay(120_000)
    }
    val turn = remember { Animatable(0f) }
    var warning by remember { mutableIntStateOf(0) }
    val unlock = report.unlock
    LaunchedEffect(warning) {
        if (warning == 0) return@LaunchedEffect
        turn.animateTo(0f, animationSpec = keyframes {
            durationMillis = 400
            -4f at 55
            3.5f at 135
            -2.5f at 220
            1.3f at 300
        })
    }
    Box(
        modifier.aspectRatio(REPORT_CARD_RATIO)
            .then(observed)
            .onGloballyPositioned { bounds = it.boundsInWindow(clipBounds = false) }
            .alpha(if (opened) 0f else 1f)
            .graphicsLayer { rotationZ = if (unlock == null) 0f else turn.value }
            .clip(shape).background(SaltTheme.colors.popup)
            .border(1.dp, SaltTheme.colors.stroke, shape)
            .semantics {
                contentDescription = report.title
                if (unlock != null) {
                    stateDescription = unlock.description
                    unlock.nextLevel?.let { progressBarRangeInfo = ProgressBarRangeInfo(it.fraction, 0f..1f) }
                }
            }
            .clickable(role = Role.Button, enabled = !opened) {
                if (unlock != null) warning++
                else if (!bounds.isEmpty) onOpen(report) { bounds }
            }
    ) {
        report.cover(this, unlock == null && report.dynamic && playCoverMotion && inViewport && !opened)
        if (unlock != null) ReportUnlockOverlay(unlock)
    }
}

@Composable
private fun CaptureFooter(status: CaptureStatus, updatePercent: Int?, updateFailed: Boolean, previewMode: Boolean) {
    val label = when (status) {
        CaptureStatus.STARTING -> "正在启动统计"
        CaptureStatus.RECORDING -> "正常统计中"
        CaptureStatus.PAUSED -> "统计已暂停"
        CaptureStatus.FAILED -> "统计异常"
        CaptureStatus.STOPPED -> "统计已停止"
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.End
    ) {
        Text(
            if (previewMode) "全解锁预览 · $label" else label,
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = if (status == CaptureStatus.FAILED) SaltTheme.colors.error else SaltTheme.colors.subText,
            style = SaltTheme.textStyles.sub
        )
        if (updatePercent != null) {
            Text(
                "正在更新资源...${updatePercent}%",
                Modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo(updatePercent.toFloat(), 0f..100f) },
                color = SaltTheme.colors.subText,
                style = SaltTheme.textStyles.sub
            )
        } else if (updateFailed) {
            Text(
                "资源更新未完成，重新打开页面重试",
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = SaltTheme.colors.error,
                style = SaltTheme.textStyles.sub,
                textAlign = TextAlign.End
            )
        }
    }
}
