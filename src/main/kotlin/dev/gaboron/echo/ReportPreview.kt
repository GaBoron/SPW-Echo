package dev.gaboron.echo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.Button
import androidx.compose.material.DropdownMenu
import androidx.compose.material.DropdownMenuItem
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedButton
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.material.darkColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.moriafly.salt.ui.SaltConfigs
import com.moriafly.salt.ui.SaltTheme
import dev.gaboron.echo.previewapi.PreviewNumber
import dev.gaboron.echo.previewapi.ReportPreviewControls
import dev.gaboron.echo.reportapi.ReportArtworkProgram
import dev.gaboron.echo.reportapi.ReportCoverMotion
import dev.gaboron.echo.reportapi.ReportPage
import dev.gaboron.echo.reports.ReportCoverImage
import dev.gaboron.echo.reports.programPage
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.ServiceConfigurationError
import java.util.ServiceLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class Face(val label: String) {
    Static("静态封面"), Motion("动态封面"), Body("正文")
}

private val programDispatcher = Dispatchers.IO.limitedParallelism(1)

fun main() {
    val period = System.getProperty("echo.preview.period")
    val edition = ReportEdition.create(period, "", null)
    val artwork = Path.of(System.getProperty("echo.preview.artwork"))
    val coverPath = System.getProperty("echo.preview.cover")?.let { Path.of(it) }
    val pictures = previewPictures(System.getProperty("echo.preview.pictures")?.let { Path.of(it) })
    val faceName = System.getProperty("echo.preview.face", "static")
    val initialFace = requireNotNull(Face.entries.find { it.name.equals(faceName, ignoreCase = true) }) {
        "Use static, motion or body for -PpreviewFace."
    }
    val firstPage = (System.getProperty("echo.preview.page")?.toIntOrNull() ?: 1).coerceAtLeast(1) - 1
    val history = System.getProperty("echo.preview.history")?.let { Path.of(it) }
    val cases = System.getProperty("echo.preview.cases")?.let { Path.of(it) }
    val sources = previewSources(history, cases)
    val zone = System.getProperty("echo.preview.zone")
    val program = Path.of(System.getProperty("echo.preview.program"))
    val controlsPath = System.getProperty("echo.preview.controls")?.let { Path.of(it) }
    val example = java.lang.Boolean.getBoolean("echo.preview.example")
    val module = previewResult { ReportModule.open(program) }
    val cover = previewResult { coverPath?.let { ReportModule.open(it, ReportCoverMotion::class.java) } }
    cover.getOrNull().use {
        module.getOrNull().use { report ->
            val controlsLoader = report?.let { loaded ->
                controlsPath?.let { URLClassLoader(arrayOf(it.toUri().toURL()), loaded.loader()) }
            }
            controlsLoader.use {
                val controls = previewResult { loadControls(controlsPath, controlsLoader) }
                PreviewApplication(
                    period = period,
                    initialFace = initialFace,
                    firstPage = firstPage,
                    sources = sources,
                    programLabel = if (example) "示例正文" else program.fileName.toString(),
                    readArtwork = { ReportAssets.read(artwork) },
                    readMotion = { cover.getOrThrow()?.provider()?.get() },
                    calculate = { source ->
                        val input = previewInput(edition, source, zone)
                        module.getOrThrow().provider().get().calculate(input)
                    },
                    readPages = { result ->
                        val provider = module.getOrThrow().provider().get()
                        if (provider is ReportArtworkProgram) provider.pages(result, pictures) else provider.pages(result)
                    },
                    readNumbers = { page, result -> controls.getOrThrow()?.numbers(page, result).orEmpty() },
                    hasControls = controls.isFailure || controls.getOrNull() != null
                )
            }
        }
    }
}

private fun loadControls(path: Path?, loader: URLClassLoader?): ReportPreviewControls? {
    if (path == null || loader == null) return null
    require(Files.isRegularFile(path)) { "找不到预览参数 JAR：$path" }
    val providers = ServiceLoader.load(ReportPreviewControls::class.java, loader).stream()
        .filter { it.type().classLoader == loader }.toList()
    require(providers.size <= 1) { "预览参数 JAR 最多注册一个 ReportPreviewControls" }
    return providers.singleOrNull()?.get()
}

private fun PreviewApplication(
    period: String,
    initialFace: Face,
    firstPage: Int,
    sources: List<PreviewSource>,
    programLabel: String,
    readArtwork: () -> ReportAssets,
    readMotion: () -> ReportCoverMotion?,
    calculate: (PreviewSource) -> ByteArray,
    readPages: (ByteArray) -> List<ReportPage>,
    readNumbers: (Int, ByteArray) -> List<PreviewNumber>,
    hasControls: Boolean
) = application(exitProcessOnExit = false) {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Echo 报告预览  $period",
        state = rememberWindowState(width = 760.dp, height = 850.dp)
    ) {
        MaterialTheme(colors = darkColors(
            primary = Color(0xFFADC2EC), background = Color(0xFF181D27),
            surface = Color(0xFF252D3B), onSurface = Color(0xFFE5EBF5)
        )) {
            PreviewWindow(initialFace, firstPage, sources, programLabel, readArtwork, readMotion, calculate, readPages, readNumbers,
                hasControls)
        }
    }
}

@Composable
private fun PreviewWindow(
    initialFace: Face,
    firstPage: Int,
    sources: List<PreviewSource>,
    programLabel: String,
    readArtwork: () -> ReportAssets,
    readMotion: () -> ReportCoverMotion?,
    calculate: (PreviewSource) -> ByteArray,
    readPages: (ByteArray) -> List<ReportPage>,
    readNumbers: (Int, ByteArray) -> List<PreviewNumber>,
    hasControls: Boolean
) {
    var face by remember { mutableStateOf(initialFace) }
    var selectedPage by remember { mutableIntStateOf(firstPage) }
    var source by remember { mutableStateOf(sources.first()) }
    var calculation by remember { mutableIntStateOf(0) }
    var assets by remember { mutableStateOf<Result<ReportAssets>?>(null) }
    var coverMotion by remember { mutableStateOf<Result<ReportCoverMotion?>?>(null) }
    var calculated by remember(source, calculation) { mutableStateOf<Result<ByteArray>?>(null) }
    var edited by remember(source) { mutableStateOf<ByteArray?>(null) }
    val result = edited ?: calculated?.getOrNull()
    var pages by remember(result) { mutableStateOf<Result<List<ReportPage>>?>(null) }
    LaunchedEffect(Unit) {
        assets = withContext(Dispatchers.IO) { previewResult(readArtwork) }
    }
    LaunchedEffect(face) {
        if (face == Face.Motion && coverMotion == null) {
            coverMotion = withContext(Dispatchers.IO) { previewResult(readMotion) }
        }
    }
    LaunchedEffect(source, calculation) {
        val selection = source
        calculated = withContext(programDispatcher) { previewResult { calculate(selection) } }
    }
    LaunchedEffect(result) {
        if (result != null) pages = withContext(programDispatcher) { previewResult { readPages(result.copyOf()) } }
    }
    val availablePages = pages?.getOrNull().orEmpty()
    val page = if (availablePages.isEmpty()) selectedPage else selectedPage.coerceAtMost(availablePages.lastIndex)
    var numbers by remember(result, page) { mutableStateOf<Result<List<PreviewNumber>>?>(null) }
    LaunchedEffect(result, page, pages != null, face) {
        if (hasControls && face == Face.Body && result != null && pages != null) {
            numbers = withContext(programDispatcher) { previewResult { readNumbers(page, result.copyOf()) } }
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colors.background) {
        Column {
            Surface(color = MaterialTheme.colors.surface) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        for (option in Face.entries) {
                            if (face == option) Button(onClick = { face = option }) { Text(option.label) }
                            else TextButton(onClick = { face = option }) { Text(option.label) }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        SourcePicker(sources, source) { source = it }
                        Text(if (edited == null) programLabel else "$programLabel / 已修改统计结果",
                            style = MaterialTheme.typography.body2)
                    }
                }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val panelWidth = minOf(maxWidth * 0.42f, 232.dp)
                Row(Modifier.fillMaxSize()) {
                    PreviewCard(Modifier.weight(1f).padding(20.dp)) {
                        if (face == Face.Body) {
                            val current = availablePages.getOrNull(page)
                            when {
                                result == null && calculated?.isFailure == true -> {
                                    PreviewNotice("统计失败\n${calculated?.exceptionOrNull()?.message}")
                                }
                                result == null -> PreviewNotice("正在统计…")
                                pages == null -> PreviewNotice("正在生成正文…")
                                pages?.isFailure == true -> PreviewNotice("正文加载失败\n${pages?.exceptionOrNull()?.message}")
                                current == null -> PreviewNotice("本次统计没有返回正文页面")
                                else -> key(current) { programPage(current).invoke(this) }
                            }
                        } else {
                            val artwork = assets?.getOrNull()
                            when {
                                assets == null -> PreviewNotice("正在加载封面…")
                                artwork == null -> PreviewNotice("封面加载失败\n${assets?.exceptionOrNull()?.message}")
                                face == Face.Motion && !artwork.hasMotion() -> PreviewNotice("该期没有动态封面")
                                face == Face.Motion && coverMotion?.isFailure == true ->
                                    PreviewNotice("动态封面加载失败\n${coverMotion?.exceptionOrNull()?.message}")
                                else -> remember(artwork, coverMotion) {
                                    ReportCoverImage(artwork) { coverMotion?.getOrNull() }
                                }.Draw(face == Face.Motion)
                            }
                        }
                    }
                    if (face == Face.Body && hasControls) {
                        key(result, page) {
                            PreviewNumberPanel(
                                numbers,
                                onUpdate = { field, value ->
                                    withContext(programDispatcher) { previewResult { field.update(value) } }
                                },
                                onResult = { edited = it },
                                modifier = Modifier.width(panelWidth)
                            )
                        }
                    }
                }
            }
            if (face == Face.Body) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { selectedPage = page - 1 }, enabled = availablePages.isNotEmpty() && page > 0) {
                        Text("上一页")
                    }
                    Text(if (availablePages.isEmpty()) "0 / 0" else "${page + 1} / ${availablePages.size}")
                    TextButton(onClick = { selectedPage = page + 1 }, enabled = page < availablePages.lastIndex) { Text("下一页") }
                }
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.Center) {
                    if (edited != null) TextButton(onClick = { edited = null }) { Text("恢复计算值") }
                    TextButton(onClick = {
                        edited = null
                        calculation++
                    }, enabled = calculated != null) { Text("重新统计") }
                }
            }
        }
    }
}

@Composable
private fun PreviewCard(modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    SaltTheme(configs = SaltConfigs.default().copy(isDarkTheme = isSystemInDarkTheme())) {
        BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val width = minOf(maxWidth, maxHeight * 9f / 16f)
            val shape = SaltTheme.shapes.large
            Box(
                Modifier.size(width, width * 16f / 9f).clip(shape)
                    .background(SaltTheme.colors.popup).border(1.dp, SaltTheme.colors.stroke, shape),
                contentAlignment = Alignment.Center,
                content = content
            )
        }
    }
}

@Composable
private fun SourcePicker(sources: List<PreviewSource>, selected: PreviewSource, onSelect: (PreviewSource) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }) { Text("数据：${selected.label}") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (source in sources) {
                DropdownMenuItem(onClick = {
                    expanded = false
                    onSelect(source)
                }) { Text(source.label) }
            }
        }
    }
}

@Composable
private fun PreviewNotice(message: String) {
    com.moriafly.salt.ui.Text(message, Modifier.padding(16.dp), textAlign = TextAlign.Center)
}

private inline fun <T> previewResult(read: () -> T): Result<T> = try {
    Result.success(read())
} catch (failure: Throwable) {
    if (failure is CancellationException || failure !is Exception && failure !is LinkageError &&
        failure !is ServiceConfigurationError && failure !is AssertionError
    ) throw failure
    failure.printStackTrace()
    Result.failure(failure)
}
