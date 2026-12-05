package dev.gaboron.echo

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.DropdownMenu
import androidx.compose.material.DropdownMenuItem
import androidx.compose.material.LocalContentColor
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Slider
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.material.Typography
import androidx.compose.material.darkColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val board = Color(0xFF232C2A)
internal val panel = Color(0xFF141E1C)
internal val edge = Color(0xFF394642)
internal val muted = Color(0xFFABBCB4)
internal val accent = Color(0xFFD4E593)
internal val danger = Color(0xFFF1A897)
private val studioIo = Dispatchers.IO.limitedParallelism(1)

internal data class DeskState(
    val period: String = "",
    val page: String = "cover",
    val scene: String = "typical",
    val mode: String = "单页",
    val size: String = "540x960",
    val zoom: Float = 1f,
    val millis: Long = 0,
    val speed: Float = 1f,
    val settled: Boolean = true,
    val autoBuild: Boolean = true,
    val comparison: List<String> = listOf("typical", "empty"),
    val zip: String? = null,
    val against: String? = null,
    val difference: String? = null,
    val draft: StudioScenario? = null,
    val windowWidth: Float = 1280f,
    val windowHeight: Float = 850f
)

internal data class DeskSample(val report: LoadedEdition, val pages: StudioPages, val choices: List<SceneChoice>)

internal fun launchStudio(studio: StudioWorkspace, args: StudioArgs) = application {
    val file = studio.home.resolve("desk.json")
    val previous = remember {
        if (file.exists()) studioCall { json.fromJson(file.readText(), DeskState::class.java) }.getOrNull() else null
    }
    val initial = remember {
        val saved = previous ?: DeskState()
        val period = args["period"] ?: System.getProperty("echo.studio.previewPeriod") ?: saved.period
        val face = System.getProperty("echo.studio.previewFace")
        val page = when (face) {
            "body" -> System.getProperty("echo.studio.previewPage", "1")
            "static" -> "cover"
            "motion" -> "motion"
            else -> saved.page
        }
        val history = System.getProperty("echo.studio.previewEcho")
        val pictures = System.getProperty("echo.studio.previewPictures")
        val zone = System.getProperty("echo.studio.previewZone")
        val draft = if (history == null && pictures == null && zone == null) saved.draft else
            (saved.draft ?: StudioScenario()).copy(history = history, pictureDirectory = pictures, zone = zone)
        saved.copy(period = period, page = page, zip = args["zip"] ?: saved.zip, draft = draft)
    }
    val window = rememberWindowState(width = initial.windowWidth.dp, height = initial.windowHeight.dp)
    Window(::exitApplication, state = window, title = "Echo Studio") {
        StudioTheme { StudioDesk(studio, initial, file, windowSize = window.size) }
    }
}

@Composable
internal fun StudioTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colors = darkColors(primary = accent, background = board, surface = panel, onSurface = Color(0xFFF3F2E7), error = danger),
        typography = Typography(defaultFontFamily = FontFamily.SansSerif, body1 = TextStyle(fontSize = 13.sp),
            body2 = TextStyle(fontSize = 12.sp)),
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colors.onSurface, content = content)
    }
}

@Composable
internal fun StudioDesk(studio: StudioWorkspace, initial: DeskState, settingsFile: Path,
                        sample: DeskSample? = null, windowSize: DpSize? = null) {
    var desk by remember { mutableStateOf(initial) }
    var periods by remember { mutableStateOf(studio.periods()) }
    val period = desk.period.takeIf { it in periods || desk.zip != null } ?: periods.firstOrNull().orEmpty()
    var revision by remember { mutableStateOf(0) }
    var status by remember { mutableStateOf(if (sample == null) "等待构建" else "构建完成") }
    var error by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf(sample?.report) }
    var snapshot by remember { mutableStateOf<Path?>(null) }
    var prior by remember { mutableStateOf<Path?>(null) }
    var choices by remember { mutableStateOf(sample?.choices.orEmpty()) }
    var sceneRevision by remember { mutableStateOf(0) }
    var statRevision by remember { mutableStateOf(0) }
    var pages by remember { mutableStateOf(sample?.pages) }
    var playing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(desk, windowSize) {
        if (sample != null) return@LaunchedEffect
        delay(220)
        withContext(studioIo) {
            writeJson(settingsFile, desk.copy(period = period,
                windowWidth = windowSize?.width?.value?.takeIf { it >= 540 } ?: desk.windowWidth,
                windowHeight = windowSize?.height?.value?.takeIf { it >= 420 } ?: desk.windowHeight))
        }
    }
    LaunchedEffect(period, desk.autoBuild, desk.zip) {
        if (sample != null) return@LaunchedEffect
        var last = withContext(studioIo) { if (period.isBlank()) emptyList() else studio.filesChanged(period) }
        while (true) {
            delay(650)
            val latest = withContext(studioIo) { studio.periods() }
            if (periods != latest) periods = latest
            if (!desk.autoBuild || desk.zip != null || period.isBlank()) continue
            val files = withContext(studioIo) { studio.filesChanged(period) }
            if (files != last) {
                last = files
                revision++
            }
        }
    }
    LaunchedEffect(period, desk.zip, revision) {
        if (sample != null || period.isEmpty()) return@LaunchedEffect
        status = if (desk.zip == null) "正在构建 $period" else "正在加载 ZIP"
        error = null
        val opened = withContext(studioIo) {
            studioCall {
                val path = desk.zip?.let(Path::of) ?: studio.build(period)
                path to studio.open(period, path)
            }
        }
        opened.fold({ (path, loaded) ->
            if (snapshot != null && snapshot != path) prior = snapshot.takeIf { report?.edition?.id() == period }
            pages = null
            report = loaded
            snapshot = path
            status = if (desk.zip == null) "构建完成" else "已加载发行 ZIP"
        }, { failure ->
            error = failure.message ?: failure.toString()
            status = "构建或加载失败"
        })
    }
    DisposableEffect(report) {
        val current = report
        onDispose { if (sample == null) current?.close() }
    }
    LaunchedEffect(report, sceneRevision) {
        if (sample != null) return@LaunchedEffect
        val loaded = report ?: return@LaunchedEffect
        val available = withContext(studioIo) { studioCall { studio.choices(loaded) } }
        available.fold({ choices = it }, { error = it.message })
    }
    val selected = choices.firstOrNull { it.id == desk.scene } ?: choices.firstOrNull()
    val currentScene = selected?.let { scene -> desk.draft?.let { scene.copy(scenario = it) } ?: scene }
    LaunchedEffect(report, currentScene, statRevision) {
        if (sample != null) return@LaunchedEffect
        val loaded = report ?: return@LaunchedEffect
        val scene = currentScene ?: return@LaunchedEffect
        val output = withContext(studioIo) { studioCall { loaded.pages(scene) } }
        output.fold({ pages = it }, { error = it.message ?: it.toString() })
    }
    LaunchedEffect(playing, desk.speed) {
        if (!playing) return@LaunchedEffect
        var previous = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val step = ((now - previous) / 1_000_000.0 * desk.speed).toLong().coerceAtLeast(1)
            previous = now
            val next = (desk.millis + step).coerceAtMost(120_000)
            desk = desk.copy(millis = next)
            if (next == 120_000L) { playing = false; break }
        }
    }
    val loaded = report
    val calculated = pages
    val ids = if (loaded != null && calculated != null) loaded.pageIds(calculated) else listOf("cover")
    val page = desk.page.takeIf { it in ids } ?: ids.first()
    val size = studioCall { StudioSize.parse(desk.size) }.getOrDefault(StudioSize())
    fun task(label: String, work: () -> String) {
        scope.launch {
            error = null
            status = label
            withContext(studioIo) { studioCall(work) }.fold({ status = it }, {
                status = "操作失败"
                error = it.message ?: it.toString()
            })
        }
    }

    Column(Modifier.fillMaxSize().background(board)) {
        Row(Modifier.fillMaxWidth().background(panel).padding(horizontal = 20.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Echo Studio", fontFamily = FontFamily.Serif, fontSize = 27.sp, color = Color(0xFFF3F2E7))
            Text(status, color = if (error == null) muted else danger, modifier = Modifier.weight(1f))
            TextButton({ revision++ }, enabled = period.isNotBlank()) { Text("重新构建") }
            StudioPicker(if (desk.zip == null) "开发预览" else "发行 ZIP", listOf("开发预览", "打开 ZIP…")) {
                if (it == "开发预览") desk = desk.copy(zip = null)
                else chooseFile("打开报告 ZIP")?.let { path -> desk = desk.copy(zip = path.toString()) }
            }
        }
        Row(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.width(166.dp).fillMaxHeight().background(panel).padding(12.dp).verticalScroll(rememberScrollState())) {
                Text("期号", color = muted, modifier = Modifier.padding(8.dp))
                StudioPicker(period.ifEmpty { "无期号" }, periods) {
                    desk = desk.copy(period = it, zip = null, against = null, draft = null)
                }
                Spacer(Modifier.height(14.dp))
                Text("页面", color = muted, modifier = Modifier.padding(8.dp))
                for (id in ids) PageLink(pageTitle(id), id == page) { desk = desk.copy(page = id, mode = "单页") }
                if (selected?.definition != null) {
                    Spacer(Modifier.height(14.dp))
                    Text("条件文案", color = muted, modifier = Modifier.padding(8.dp))
                    for (branch in selected.definition.branches) Text(branch, modifier = Modifier.padding(8.dp))
                    TextButton({ desk = desk.copy(mode = "分支") }) { Text("打开相关页面") }
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Row(Modifier.fillMaxWidth().background(board).horizontalScroll(rememberScrollState()).padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    for (mode in listOf("单页", "总览", "场景对照", "版本对照")) {
                        TextButton({ desk = desk.copy(mode = mode) }) {
                            Text(mode, color = if (desk.mode == mode) accent else muted)
                        }
                    }
                    StudioPicker("${(desk.zoom * 100).toInt()}%", listOf("50%", "75%", "100%", "125%", "150%")) {
                        desk = desk.copy(zoom = it.removeSuffix("%").toFloat() / 100)
                    }
                }
                error?.let {
                    Text(it, Modifier.fillMaxWidth().background(panel).padding(12.dp).height(84.dp)
                        .verticalScroll(rememberScrollState()), color = danger, fontFamily = FontFamily.Monospace)
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (loaded != null && calculated != null && currentScene != null) {
                        DeskPreviews(studio, desk, loaded, calculated, currentScene, choices, size, page, prior,
                            onPage = { id, source, version ->
                                desk = desk.copy(page = id, mode = "单页",
                                    scene = source ?: desk.scene, zip = version ?: desk.zip,
                                    draft = desk.draft.takeIf { source == null || source == desk.scene })
                            },
                            onError = { error = it })
                    } else {
                        Text(status, color = muted, modifier = Modifier.align(Alignment.Center))
                    }
                }
                Row(Modifier.fillMaxWidth().background(panel).padding(horizontal = 9.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({
                        if (playing) playing = false else {
                            desk = desk.copy(settled = false)
                            playing = true
                        }
                    }) { Text(if (playing) "暂停" else "播放") }
                    TextButton({ desk = desk.copy(millis = 0, settled = false); playing = true }) { Text("重播") }
                    TextButton({ playing = false; desk = desk.copy(settled = true) }) { Text("完成态") }
                    StudioPicker("${desk.speed}×", listOf("0.25", "0.5", "1.0", "2.0", "4.0")) {
                        desk = desk.copy(speed = it.toFloat())
                    }
                    Slider(desk.millis.coerceIn(0, 12_000).toFloat(), {
                        playing = false
                        desk = desk.copy(millis = it.toLong(), settled = false)
                    }, modifier = Modifier.weight(1f), valueRange = 0f..12_000f)
                    Text("${desk.millis} ms", color = muted)
                }
            }
            if (loaded != null && currentScene != null) {
                StudioInspector(studio, desk, loaded, currentScene, choices, calculated, size, page,
                    onDesk = { desk = it },
                    onScene = {
                        desk = desk.copy(scene = it, draft = null)
                    },
                    onDraft = { desk = desk.copy(draft = it) },
                    onRecalculate = {
                        desk = desk.copy(draft = currentScene.scenario.withResult(null))
                        statRevision++
                    },
                    onSaved = { id -> sceneRevision++; desk = desk.copy(scene = id, draft = null) },
                    task = ::task,
                    onError = { error = it }
                )
            }
        }
    }
}

@Composable
internal fun StudioPicker(label: String, items: List<String>, choose: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton({ expanded = true }, enabled = items.isNotEmpty()) { Text(label) }
        DropdownMenu(expanded, { expanded = false }) {
            for (item in items) DropdownMenuItem({ expanded = false; choose(item) }) { Text(item) }
        }
    }
}

@Composable
private fun PageLink(label: String, current: Boolean, activate: () -> Unit) {
    val ink = if (current) accent else muted
    Row(Modifier.fillMaxWidth().clickable(onClick = activate).padding(vertical = 7.dp)) {
        Box(Modifier.width(3.dp).height(18.dp).background(if (current) accent else edge))
        Text(label, color = ink, modifier = Modifier.padding(start = 10.dp))
    }
}

internal fun pageTitle(id: String) = when (id) {
    "cover" -> "静态封面"
    "motion" -> "动态封面"
    else -> "正文 ${id.padStart(2, '0')}"
}

internal fun chooseFile(title: String, save: Boolean = false): Path? {
    if (java.awt.GraphicsEnvironment.isHeadless()) return null
    val dialog = java.awt.FileDialog(null as java.awt.Frame?, title, if (save) java.awt.FileDialog.SAVE else java.awt.FileDialog.LOAD)
    return try {
        dialog.isVisible = true
        dialog.file?.let { Path.of(dialog.directory, it) }
    } finally {
        dialog.dispose()
    }
}
