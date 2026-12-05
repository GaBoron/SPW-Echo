package dev.gaboron.echo

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.gaboron.echo.reportapi.ReportPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val canvas = Color(0xFF111923)
private val inset = Color(0xFF1B2734)
private val rim = Color(0xFF324253)
private val ink = Color(0xFFE9EEF4)
private val muted = Color(0xFFA4B2C1)
private val focus = Color(0xFFB7D8FA)
private val worker = Dispatchers.IO.limitedParallelism(1)
private val thumb = StudioSize(216, 384)
private val poster = StudioSize()

internal data class BrowserCard(val page: String, val title: String, val image: ImageBitmap)
internal data class BrowserVariant(val title: String, val pages: List<ReportPage>, val image: ImageBitmap)

internal class BrowserBook(val report: LoadedEdition) : AutoCloseable {
    val period = report.edition.id()
    private val data = report.typical()
    private val result = data.result ?: report.stats(data)
    val pages = report.pages(data, result)
    val cards = report.pageIds(pages).filterNot { it == "motion" }.map { page ->
        val title = page.toIntOrNull()?.let { report.titles.getOrNull(it - 1) ?: "第 $it 页" } ?: "封面"
        BrowserCard(page, title, image(pages, page, if (page == "cover") poster else thumb))
    }

    fun variants(page: String): List<BrowserVariant> = report.variants(data, result)
        .filter { page.toIntOrNull() in it.pages }
        .map { variant ->
            val body = report.pages(variant.data)
            BrowserVariant(variant.title, body, image(body, page, thumb))
        }

    fun image(pages: List<ReportPage>, page: String, size: StudioSize = poster) =
        StudioRenderer(report, pages, page, size, true).use { it.bitmap(0) }

    override fun close() = report.close()
}

internal fun openBrowser(workspace: StudioWorkspace, firstPeriod: String?, firstPage: String?) = application {
    Window(::exitApplication, state = rememberWindowState(width = 1290.dp, height = 890.dp), title = "Echo Studio") {
        BrowserTheme {
            var periods by remember { mutableStateOf(workspace.periods()) }
            var period by remember { mutableStateOf(firstPeriod ?: periods.firstOrNull().orEmpty()) }
            var page by remember { mutableStateOf(firstPage) }
            var active by remember { mutableStateOf<BrowserBook?>(null) }
            var loading by remember { mutableStateOf(false) }
            var failure by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(period) {
                if (period.isEmpty()) {
                    while (period.isEmpty()) {
                        delay(800)
                        periods = withContext(worker) { workspace.periods() }
                        periods.firstOrNull()?.let { period = it }
                    }
                    return@LaunchedEffect
                }
                var last: List<Triple<java.nio.file.Path, Long, Long>>? = null
                while (true) {
                    val stamps = withContext(worker) { workspace.stamps(period) }
                    if (stamps != last) {
                        last = stamps
                        loading = true
                        failure = null
                        withContext(worker) { studioCall {
                            val report = workspace.open(period, workspace.build(period))
                            try {
                                BrowserBook(report)
                            } catch (problem: Throwable) {
                                report.close()
                                throw problem
                            }
                        } }.fold({ active = it }, { failure = it.message ?: it.toString() })
                        loading = false
                    }
                    delay(650)
                    periods = withContext(worker) { workspace.periods() }
                }
            }
            DisposableEffect(active) {
                val opened = active
                onDispose { opened?.close() }
            }
            val book = active?.takeIf { it.period == period }
            val current = book?.cards?.firstOrNull { it.page == page }
            var variants by remember(book, current) { mutableStateOf(emptyList<BrowserVariant>()) }
            LaunchedEffect(book, current) {
                if (book != null && current?.page?.toIntOrNull() != null) {
                    withContext(worker) { studioCall { book.variants(current.page) } }
                        .fold({ variants = it }, { failure = it.message })
                }
            }
            BrowserView(book, current, variants, periods, period, loading, failure,
                onPeriod = { period = it; page = null }, onPage = { page = it })
        }
    }
}

@Composable
internal fun BrowserTheme(content: @Composable () -> Unit) {
    MaterialTheme(colors = darkColors(primary = focus, background = canvas, surface = inset,
        onSurface = ink, onBackground = ink, error = Color(0xFFF0ACA7))) {
        CompositionLocalProvider(LocalContentColor provides ink, content = content)
    }
}

@Composable
internal fun BrowserView(
    book: BrowserBook?, current: BrowserCard?, variants: List<BrowserVariant>, periods: List<String>,
    period: String, loading: Boolean, error: String?, onPeriod: (String) -> Unit, onPage: (String?) -> Unit
) {
    Column(Modifier.fillMaxSize().background(canvas)) {
        Row(Modifier.fillMaxWidth().height(66.dp).padding(horizontal = 42.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Echo Studio", fontFamily = FontFamily.Serif, fontSize = 26.sp, letterSpacing = (-0.4).sp)
            Spacer(Modifier.weight(1f))
            if (loading) Text("正在更新预览", color = muted, fontSize = 12.sp, modifier = Modifier.padding(end = 18.dp))
            PeriodPicker(period, periods, onPeriod)
        }
        Divider(color = rim)
        if (error != null) {
            Text(error, color = MaterialTheme.colors.error,
                modifier = Modifier.fillMaxWidth().heightIn(max = 120.dp).background(inset)
                    .verticalScroll(rememberScrollState()).padding(16.dp))
        }
        if (book == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (loading) "正在渲染…" else "没有可展示的报告", color = muted)
            }
        } else if (current == null) {
            key(book.period) { Overview(book) { onPage(it) } }
        } else {
            key(book.period, current.page) { Detail(book, current, variants, onPage) }
        }
    }
}

@Composable
private fun PeriodPicker(period: String, periods: List<String>, select: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        val label = period.split('-').let { parts ->
            when (parts.size) {
                2 -> "${parts[0]} 年 ${parts[1].toIntOrNull() ?: parts[1]} 月"
                else -> if (period.isBlank()) "期号" else "$period 年"
            }
        }
        OutlinedButton(
            onClick = { expanded = true },
            shape = RoundedCornerShape(5.dp),
            enabled = periods.isNotEmpty(),
            border = androidx.compose.foundation.BorderStroke(1.dp, rim),
            colors = ButtonDefaults.outlinedButtonColors(backgroundColor = inset, contentColor = ink)
        ) { Text(label); Text("⌄", modifier = Modifier.padding(start = 14.dp), color = muted) }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            for (item in periods) DropdownMenuItem({ select(item); expanded = false }) { Text(item) }
        }
    }
}

@Composable
private fun Overview(book: BrowserBook, open: (String) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth < 960.dp
        val columns = if (maxWidth < 620.dp) 2 else 4
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 42.dp, vertical = 26.dp)) {
            Text(book.report.assets.title().ifBlank { book.period }, fontFamily = FontFamily.Serif,
                fontSize = 50.sp, letterSpacing = (-1.5).sp)
            Spacer(Modifier.height(23.dp))
            val cover = book.cards.first()
            val pages = book.cards.drop(1)
            if (compact) {
                CoverCard(cover, Modifier.align(Alignment.CenterHorizontally).width(252.dp), open)
                if (pages.isNotEmpty()) Spacer(Modifier.height(24.dp))
                PageGrid(pages, columns, open)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                    CoverCard(cover, Modifier.width(286.dp), open)
                    Column(Modifier.widthIn(max = 734.dp).weight(1f)) { PageGrid(pages, 4, open) }
                }
            }
        }
    }
}

@Composable
private fun CoverCard(card: BrowserCard, modifier: Modifier, open: (String) -> Unit) {
    Column(modifier) {
        Artwork(card.image, card.title, Modifier.fillMaxWidth().clickable { open(card.page) })
        Text(card.title, Modifier.padding(top = 10.dp), color = muted, fontSize = 13.sp)
    }
}

@Composable
private fun PageGrid(pages: List<BrowserCard>, columns: Int, open: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        for (row in pages.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            for (card in row) {
                Column(Modifier.weight(1f).clickable { open(card.page) }) {
                    Artwork(card.image, card.title, Modifier.widthIn(max = 166.dp).fillMaxWidth())
                    Row(Modifier.padding(top = 7.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(card.page.padStart(2, '0'), color = muted, fontSize = 12.sp)
                        Text(card.title, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun Detail(book: BrowserBook, card: BrowserCard, variants: List<BrowserVariant>, open: (String?) -> Unit) {
    var picked by remember(book, card) { mutableStateOf<BrowserVariant?>(null) }
    val index = book.cards.indexOf(card)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth < 830.dp
        val stageHeight = (maxHeight - 132.dp).coerceIn(470.dp, 720.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 42.dp, vertical = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { open(null) }) { Text("‹  总览") }
                Spacer(Modifier.width(12.dp))
                Text(card.title, modifier = Modifier.weight(1f), fontSize = 26.sp, fontWeight = FontWeight.Medium)
                TextButton(enabled = index > 0, onClick = { open(book.cards[index - 1].page) }) { Text("‹  上一页") }
                TextButton(enabled = index + 1 < book.cards.size, onClick = { open(book.cards[index + 1].page) }) { Text("下一页  ›") }
            }
            Spacer(Modifier.height(10.dp))
            if (compact || variants.isEmpty()) {
                PageStage(book, card, picked, Modifier.fillMaxWidth().height(stageHeight))
                if (variants.isNotEmpty()) {
                    Spacer(Modifier.height(24.dp))
                    Variants(variants, picked) { picked = it }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    PageStage(book, card, picked, Modifier.weight(1.1f).height(stageHeight))
                    Column(Modifier.weight(1f)) { Variants(variants, picked) { picked = it } }
                }
            }
        }
    }
}

@Composable
private fun Variants(variants: List<BrowserVariant>, picked: BrowserVariant?, select: (BrowserVariant?) -> Unit) {
    Text("页面变体", fontSize = 20.sp, fontWeight = FontWeight.Medium)
    if (picked != null) TextButton(onClick = { select(null) }) { Text("回到典型效果") }
    Spacer(Modifier.height(10.dp))
    Column(verticalArrangement = Arrangement.spacedBy(15.dp)) {
        for (row in variants.chunked(3)) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            for (item in row) Column(Modifier.weight(1f).clickable { select(item.takeIf { picked != item }) }) {
                Artwork(item.image, item.title, Modifier.widthIn(max = 160.dp).fillMaxWidth(), item == picked)
                Text(item.title, Modifier.padding(top = 7.dp), color = if (item == picked) focus else muted, fontSize = 12.sp)
            }
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun Artwork(image: ImageBitmap, title: String, modifier: Modifier, selected: Boolean = false) {
    val shape = RoundedCornerShape(5.dp)
    Image(image, title, modifier.aspectRatio(9f / 16).clip(shape).border(1.dp, if (selected) focus else rim, shape),
        contentScale = ContentScale.FillBounds)
}

@Composable
private fun PageStage(book: BrowserBook, card: BrowserCard, variant: BrowserVariant?, modifier: Modifier) {
    key(book, card, variant) {
        val pages = variant?.pages ?: book.pages
        val canPlay = card.page != "cover" || book.report.assets.hasMotion()
        var bitmap by remember { mutableStateOf(variant?.image ?: card.image) }
        var playing by remember { mutableStateOf(false) }
        var elapsed by remember { mutableStateOf(0L) }
        var error by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(Unit) {
            withContext(worker) { studioCall { book.image(pages, card.page) } }
                .fold({ if (!playing && elapsed == 0L) bitmap = it }, { error = it.message })
        }
        LaunchedEffect(playing) {
            if (!playing) return@LaunchedEffect
            val target = if (card.page == "cover") "motion" else card.page
            studioCall {
                StudioRenderer(book.report, pages, target, poster, false).use { scene ->
                    val start = withFrameNanos { it } - elapsed * 1_000_000
                    while (elapsed < 120_000L) {
                        val millis = withFrameNanos { (it - start) / 1_000_000 }.coerceAtMost(120_000)
                        bitmap = scene.bitmap(millis)
                        elapsed = millis
                    }
                }
                elapsed = 0
                playing = false
            }.onFailure {
                error = it.message
                playing = false
            }
        }
        Column(modifier.background(inset, RoundedCornerShape(6.dp)).padding(15.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val width = minOf(maxWidth, maxHeight * 9f / 16f)
                if (width > 0.dp) Artwork(bitmap, variant?.title ?: card.title, Modifier.width(width))
            }
            error?.let { Text(it, color = MaterialTheme.colors.error) }
            if (canPlay) TextButton({ playing = !playing }) {
                Text(if (playing) "暂停" else if (elapsed > 0) "继续播放" else "播放动画")
            }
        }
    }
}
