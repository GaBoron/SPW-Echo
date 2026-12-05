package dev.gaboron.echo

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class GalleryPage(
    val heading: String, val page: String, val bitmap: ImageBitmap,
    val scene: String? = null, val version: String? = null
)
private val galleryWorker = Dispatchers.IO.limitedParallelism(1)

@Composable
internal fun DeskPreviews(
    studio: StudioWorkspace, desk: DeskState, report: LoadedEdition, pages: StudioPages, scene: SceneChoice,
    choices: List<SceneChoice>, size: StudioSize, page: String, prior: Path?,
    onPage: (String, String?, String?) -> Unit, onError: (String) -> Unit
) {
    if (desk.mode == "单页") {
        key(report, pages, page, size, desk.settled, scene.scenario.seed) {
            LivePage(report, pages, page, size, desk, scene.scenario.seed, onError)
        }
        return
    }
    if (desk.mode == "差异") {
        val path = desk.difference
        var difference by remember(path) { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(path) {
            if (path != null) difference = withContext(galleryWorker) {
                dev.gaboron.echo.reports.loadArtwork { java.nio.file.Files.readAllBytes(Path.of(path)) }
            }
        }
        Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
            difference?.let { Image(it, "修改前、修改后与像素变化", Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        }
        return
    }
    var gallery by remember { mutableStateOf(emptyList<GalleryPage>()) }
    val before = desk.against?.let(Path::of) ?: prior
    LaunchedEffect(desk.mode, desk.comparison, before, report, pages, page, size) {
        gallery = emptyList()
        val result = withContext(galleryWorker) {
            studioCall {
                val scale = minOf(1.0, 280.0 / size.width)
                val thumbnail = StudioSize((size.width * scale).toInt().coerceAtLeast(100),
                    (size.height * scale).toInt().coerceAtLeast(100))
                fun card(edition: LoadedEdition, data: StudioPages, id: String, label: String, seed: Long) =
                    StudioRenderer(edition, data, id, thumbnail, true, seed).use { GalleryPage(label, id, it.bitmap(0)) }
                when (desk.mode) {
                    "场景对照" -> choices.filter { it.id in desk.comparison }.map { other ->
                        card(report, report.pages(other), page, other.label, other.scenario.seed).copy(scene = other.id)
                    }
                    "版本对照" -> buildList {
                        if (before != null) studio.open(report.edition.id(), before).use { old ->
                            val same = if (scene.definition?.editResult != null) {
                                scene.copy(scenario = scene.scenario.withResult(pages.result), definition = null)
                            } else scene
                            add(card(old, old.pages(same), page, "修改前", scene.scenario.seed).copy(version = before.toString()))
                        }
                        add(card(report, pages, page, "当前", scene.scenario.seed))
                    }
                    else -> {
                        val ids = if (desk.mode == "分支") scene.definition?.pages?.map(Int::toString).orEmpty()
                        else report.pageIds(pages)
                        ids.map { id -> card(report, pages, id, pageTitle(id), scene.scenario.seed) }
                    }
                }
            }
        }
        result.fold({ gallery = it }, { onError(it.message ?: it.toString()) })
    }
    if (gallery.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("加载预览…", color = muted)
        }
    } else if (desk.mode in listOf("场景对照", "版本对照")) {
        Row(Modifier.fillMaxSize().horizontalScroll(rememberScrollState()).padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            gallery.forEach { PictureCard(it, desk.zoom, onPage) }
        }
    } else {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = (maxWidth.value / (184 * desk.zoom)).toInt().coerceAtLeast(1)
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                for (row in gallery.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    row.forEach { PictureCard(it, desk.zoom * 0.71f, onPage) }
                }
            }
        }
    }
}

@Composable
private fun PictureCard(card: GalleryPage, zoom: Float, onPage: (String, String?, String?) -> Unit) {
    Column(Modifier.clickable { onPage(card.page, card.scene, card.version) }.background(panel).padding(9.dp)) {
        Image(card.bitmap, card.heading, Modifier.size((224f * zoom).dp,
            (224f * zoom * card.bitmap.height / card.bitmap.width).dp).border(1.dp, edge),
            contentScale = ContentScale.Fit)
        Text(card.heading, Modifier.padding(top = 6.dp), color = muted)
    }
}

@Composable
private fun LivePage(report: LoadedEdition, pages: StudioPages, page: String, size: StudioSize,
                     desk: DeskState, seed: Long, error: (String) -> Unit) {
    val created = remember { studioCall { StudioRenderer(report, pages, page, size, desk.settled, seed) } }
    val renderer = created.getOrNull()
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    DisposableEffect(renderer) { onDispose { renderer?.close() } }
    val millis = if (desk.settled) 0 else desk.millis
    LaunchedEffect(renderer, millis) {
        created.exceptionOrNull()?.let { error(it.message ?: it.toString()) }
        if (renderer != null) studioCall { renderer.bitmap(millis) }.fold({ bitmap = it }, {
            error(it.message ?: it.toString())
        })
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val width = minOf(maxWidth - 26.dp, (maxHeight - 26.dp) * (size.width.toFloat() / size.height)) * desk.zoom
        if (width > 0.dp) bitmap?.let {
            Image(it, pageTitle(page), Modifier.size(width, width * (size.height.toFloat() / size.width)),
                contentScale = ContentScale.Fit)
        }
    }
}
