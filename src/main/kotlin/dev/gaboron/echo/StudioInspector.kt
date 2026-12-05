package dev.gaboron.echo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.AlertDialog
import androidx.compose.material.Button
import androidx.compose.material.Checkbox
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.gaboron.echo.reportapi.ReportEvent
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val inspectorWorker = Dispatchers.IO.limitedParallelism(1)

@Composable
internal fun StudioInspector(
    studio: StudioWorkspace, desk: DeskState, report: LoadedEdition, selection: SceneChoice, choices: List<SceneChoice>,
    pages: StudioPages?, size: StudioSize, page: String, onDesk: (DeskState) -> Unit,
    onScene: (String) -> Unit, onDraft: (StudioScenario?) -> Unit, onRecalculate: () -> Unit, onSaved: (String) -> Unit,
    task: (String, () -> String) -> Unit, onError: (String) -> Unit
) {
    val tabs = listOf("数据", "图片", "验收", "发行")
    var tab by remember { mutableStateOf(tabs.first()) }
    var id by remember(selection.id) { mutableStateOf(if (selection.saved) selection.id else "${selection.id}-copy") }
    val scope = rememberCoroutineScope()
    val scenario = selection.scenario
    fun <T> edit(work: () -> T, done: (T) -> Unit) {
        scope.launch {
            withContext(inspectorWorker) { studioCall(work) }.fold(done) { onError(it.message ?: it.toString()) }
        }
    }
    Column(Modifier.width(328.dp).fillMaxHeight().background(panel).padding(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(1.dp)) {
            for (name in tabs) TextButton({ tab = name }) { Text(name, color = if (name == tab) accent else muted) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            when (tab) {
                "数据" -> {
                    StudioPicker(selection.label, choices.map { "${it.label}  (${it.id})" }) { label ->
                        onScene(choices.first { label.endsWith("(${it.id})") }.id)
                    }
                    if (scenario.history != null) Text(
                        if (scenario.mapFrom == null) "真实记录 · 只读" else "映射记录 · ${scenario.mapFrom} → ${report.edition.start()}",
                        color = muted
                    )
                    StudioField("场景名称", id) { id = it }
                    Row {
                        Button({
                            val materialized = if (selection.definition?.editResult != null && scenario.result == null)
                                scenario.withResult(pages?.result) else scenario
                            edit({ studio.scenarios.save(id, materialized.copy(label = id)); id }, onSaved)
                        }) { Text("保存场景") }
                        TextButton({ onDraft(null) }) { Text("重置") }
                        TextButton(onRecalculate) { Text("重新统计") }
                    }
                    Row {
                        TextButton({
                            chooseFile("导入场景")?.let { file -> edit({ studio.scenarios.readFile(file) }) { onDraft(it) } }
                        }) { Text("导入") }
                        TextButton({
                            chooseFile("导出场景", save = true)?.let { file -> edit({ writeJson(file, scenario) }) {} }
                        }) { Text("导出") }
                        TextButton({ onDraft(StudioScenario(label = "新场景")); id = "new-scene" }) { Text("新建") }
                    }
                    StudioPicker("模拟记录 · ${samples[scenario.sample] ?: scenario.sample}", samples.keys.toList()) { sample ->
                        onDraft(scenario.copy(sample = sample, history = null, mapFrom = null, events = null, result = null))
                    }
                    var seed by remember(scenario.seed) { mutableStateOf(scenario.seed.toString()) }
                    StudioField("随机种子", seed) { seed = it }
                    TextButton({
                        studioCall { seed.toLong() }.fold({ onDraft(scenario.copy(seed = it, result = null)) },
                            { onError("随机种子需要整数。") })
                    }) { Text("应用种子") }
                    TextButton({
                        chooseFile("读取本地 .echo 记录")?.let { file ->
                            val target = file.toAbsolutePath()
                            onDraft(scenario.copy(history = target.toString(), events = null, result = null, mapFrom = null))
                        }
                    }) { Text("选择本地记录") }
                    var historyPath by remember(scenario.history) { mutableStateOf(scenario.history.orEmpty()) }
                    var mapFrom by remember(scenario.mapFrom) { mutableStateOf(scenario.mapFrom.orEmpty()) }
                    StudioField("记录目录或 .echo 文件", historyPath) { historyPath = it }
                    StudioField("时间映射起始日 YYYY-MM-DD", mapFrom) { mapFrom = it }
                    TextButton({
                        if (historyPath.isNotBlank()) edit({
                            scenario.copy(history = historyPath, mapFrom = mapFrom.ifBlank { null }, events = null, result = null).validate()
                        }) { onDraft(it) }
                    }) { Text("读取记录") }
                    EventEditor(report, scenario, onDraft, onError)
                    ResultEditor(report, pages, page, scenario, onDraft, onError)
                }
                "图片" -> {
                    StudioPicker("图片 · ${scenario.pictureMode}", listOf("local", "all", "partial", "none")) {
                        onDraft(scenario.copy(pictureMode = it))
                    }
                    var directory by remember(scenario.pictureDirectory) { mutableStateOf(scenario.pictureDirectory.orEmpty()) }
                    StudioField("本地素材目录", directory) { directory = it }
                    TextButton({ onDraft(scenario.copy(pictureDirectory = directory.ifBlank { null })) }) { Text("加载素材") }
                    for (item in pages?.pictures.orEmpty()) key(item.key) {
                        Text(item.name, color = muted)
                        Row {
                            TextButton({
                                chooseFile("选择图片")?.let { file ->
                                    edit({ pictureBytes(file) }) { payload ->
                                        onDraft(scenario.copy(pictures = scenario.pictures + (item.key to payload)))
                                    }
                                }
                            }) { Text(if (scenario.pictures[item.key].isNullOrEmpty()) "选择" else "更换") }
                            TextButton({ onDraft(scenario.copy(pictures = scenario.pictures + (item.key to ""))) }) { Text("移除") }
                            TextButton({ onDraft(scenario.copy(pictures = scenario.pictures - item.key)) }) { Text("恢复默认") }
                        }
                    }
                }
                "验收" -> {
                    ReviewInspector(studio, desk, report, selection, choices, pages, size, page, onDesk, task)
                }
                "发行" -> {
                    BundleInspector(studio, report.edition.id(), selection, size, onDesk, desk, task)
                }
            }
        }
    }
}

@Composable
private fun EventEditor(report: LoadedEdition, scenario: StudioScenario,
                        onDraft: (StudioScenario) -> Unit, error: (String) -> Unit) {
    var source by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Text("原始事件", color = accent, style = MaterialTheme.typography.subtitle2)
    Row {
        TextButton({
            scope.launch {
                withContext(inspectorWorker) {
                    studioCall { json.toJson(scenario.input(report.edition).readAll()) }
                }.fold({ source = it }, { error(it.message.orEmpty()) })
            }
        }) { Text("读取事件") }
        TextButton({
            chooseFile("导入事件 JSON")?.let { path ->
                studioCall { path.readText() }.fold({ source = it }, { error(it.message.orEmpty()) })
            }
        }) { Text("导入事件") }
    }
    if (source != null) {
        StudioField("事件 JSON", source.orEmpty(), code = true) { source = it }
        TextButton({
            scope.launch {
                val text = source.orEmpty()
                withContext(inspectorWorker) {
                    studioCall { requireNotNull(json.fromJson<List<ReportEvent>>(text, eventsType)) }
                }.fold({ events ->
                    onDraft(scenario.copy(events = events, history = null, mapFrom = null, result = null))
                }, { error(it.message.orEmpty()) })
            }
        }) { Text("应用并统计") }
    }
}

@Composable
private fun ResultEditor(report: LoadedEdition, pages: StudioPages?, page: String, scenario: StudioScenario,
                         onDraft: (StudioScenario) -> Unit, error: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val input = pages?.result
    val editor = remember(report, page, input) {
        input?.let { studioCall { report.editor((page.toIntOrNull() ?: 1) - 1, it) } }
    }
    val custom = remember(report, page, input) {
        input?.let { studioCall { report.controls?.customEditor((page.toIntOrNull() ?: 1) - 1, it.copyOf()) } }
    }
    LaunchedEffect(editor) { editor?.exceptionOrNull()?.let { error(it.message.orEmpty()) } }
    LaunchedEffect(custom) { custom?.exceptionOrNull()?.let { error(it.message.orEmpty()) } }
    Text("统计结果", color = accent, style = MaterialTheme.typography.subtitle2)
    custom?.getOrNull()?.Content { onDraft(scenario.withResult(it)) }
    editor?.getOrNull()?.takeIf { custom?.getOrNull() == null }?.let { selected ->
        var text by remember(selected) { mutableStateOf(selected.json) }
        StudioField(selected.label, text, code = true) { text = it }
        TextButton({
            scope.launch {
                withContext(inspectorWorker) { studioCall { selected.apply(text) } }.fold({
                    onDraft(scenario.withResult(it))
                }, { error(it.message.orEmpty()) })
            }
        }) { Text("应用结果") }
    }
    Row {
        TextButton({
            chooseFile("导入统计结果")?.let { file ->
                studioCall { Files.readAllBytes(file) }.fold({ onDraft(scenario.withResult(it)) }, { error(it.message.orEmpty()) })
            }
        }) { Text("导入结果") }
        TextButton({
            chooseFile("导出统计结果", save = true)?.let { file ->
                studioCall { file.writeBytes(input!!) }.onFailure { error(it.message.orEmpty()) }
            }
        }, enabled = input != null) { Text("导出结果") }
    }
}

@Composable
internal fun StudioField(label: String, value: String, code: Boolean = false, change: (String) -> Unit) {
    OutlinedTextField(value, change, modifier = Modifier.fillMaxWidth().then(
        if (code) Modifier.heightIn(min = 120.dp, max = 250.dp) else Modifier
    ), label = { Text(label) }, singleLine = !code, textStyle = TextStyle(
        fontFamily = if (code) FontFamily.Monospace else FontFamily.SansSerif, fontSize = 12.sp
    ))
}

@Composable
private fun ReviewInspector(
    studio: StudioWorkspace, desk: DeskState, report: LoadedEdition, selection: SceneChoice,
    choices: List<SceneChoice>, pages: StudioPages?, size: StudioSize, page: String,
    onDesk: (DeskState) -> Unit, task: (String, () -> String) -> Unit
) {
    var dimensions by remember(desk.size) { mutableStateOf(desk.size) }
    StudioField("导出尺寸", dimensions) { dimensions = it }
    TextButton({
        task("设置尺寸") {
            val next = StudioSize.parse(dimensions).toString()
            javax.swing.SwingUtilities.invokeLater { onDesk(desk.copy(size = next)) }
            "尺寸 $next"
        }
    }) { Text("应用尺寸") }
    StudioPicker("动画时间", listOf("0", "300", "800", "1500", "3000", "8000")) {
        onDesk(desk.copy(millis = it.toLong(), settled = false))
    }
    var frameTime by remember(desk.millis) { mutableStateOf(desk.millis.toString()) }
    StudioField("指定毫秒", frameTime) { frameTime = it }
    TextButton({
        frameTime.toLongOrNull()?.takeIf { it in 0..120_000 }?.let { onDesk(desk.copy(millis = it, settled = false)) }
    }) { Text("跳至时间点") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(desk.autoBuild, { onDesk(desk.copy(autoBuild = it)) })
        Text("源码变更时重新构建")
    }
    Text("场景对照", color = accent)
    for (option in choices) Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(option.id in desk.comparison, { checked ->
            val next = if (checked) desk.comparison + option.id else desk.comparison - option.id
            onDesk(desk.copy(comparison = next, mode = "场景对照"))
        })
        Text(option.label)
    }
    TextButton({
        chooseFile("选择旧版报告 ZIP")?.let { onDesk(desk.copy(against = it.toString(), mode = "版本对照")) }
    }) { Text("选择对照版本") }
    Row {
        TextButton({
            chooseFile("导出 PNG 截图", save = true)?.let { path ->
                task("导出截图") {
                    val data = requireNotNull(pages)
                    path.writeBytes(renderPng(report, data, page, size, desk.millis.takeUnless { desk.settled }, selection.scenario.seed))
                    path.toString()
                }
            }
        }, enabled = pages != null) { Text("导出截图") }
        TextButton({
            task("批量导出") {
                val folder = studio.home.resolve("captures/${report.edition.id()}")
                val picked = choices.filter { it.id in desk.comparison }.ifEmpty { listOf(selection) }
                batchRender(report, picked, FrameOptions(size, desk.millis.takeUnless { desk.settled }), "all", folder)
                folder.toString()
            }
        }) { Text("批量导出") }
    }
    val baseline = studio.home.resolve("baselines/${report.edition.id()}/${size}/${if (desk.settled) "settled" else desk.millis}")
    Row {
        TextButton({
            task("保留验收基准") {
                batchRender(report, listOf(selection), FrameOptions(size, desk.millis.takeUnless { desk.settled }), "all", baseline)
                "已保存人工验收截图"
            }
        }) { Text("标记已验收") }
        TextButton({
            task("检查截图变化") {
                val folder = studio.home.resolve("baseline-check/${report.edition.id()}")
                val now = batchRender(report, listOf(selection), FrameOptions(size, desk.millis.takeUnless { desk.settled }), "all", folder.resolve("after"))
                val before = now.map { Capture(it.key, baseline.resolve(it.key).toString()) }.filter { Path.of(it.path).exists() }
                require(before.isNotEmpty()) { "请先在相同场景、尺寸和时间点标记验收。" }
                val changes = compareFiles(before, now, folder.resolve("diff"))
                writeJson(folder.resolve("changes.json"), changes)
                val difference = changes.firstOrNull { it["image"] != null }?.get("image")?.toString()
                if (difference != null) javax.swing.SwingUtilities.invokeLater { onDesk(desk.copy(mode = "差异", difference = difference)) }
                "有 ${changes.size} 页变化 · $folder"
            }
        }) { Text("查看变化") }
    }
}

@Composable
private fun BundleInspector(studio: StudioWorkspace, period: String, scene: SceneChoice, size: StudioSize,
                            onDesk: (DeskState) -> Unit, desk: DeskState, task: (String, () -> String) -> Unit) {
    var version by remember(period) { mutableStateOf("v1") }
    var cover by remember { mutableStateOf(true) }
    var release by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf<String?>(null) }
    var attached by remember(period) { mutableStateOf<Path?>(null) }
    fun candidate() = studio.candidate(period, version, cover, attached)
    StudioField("资源版本", version) { version = it }
    StudioPicker(if (cover) "预发行封面" else "完整报告", listOf("预发行封面", "完整报告")) {
        cover = it == "预发行封面"
    }
    if (!cover) StudioField("发行时间（可留空）", release) { release = it }
    Row {
        Button({ task("构建候选 ZIP") { studio.stage(candidate()).toString() } }) { Text("生成候选包") }
        TextButton({
            val selected = studioCall { candidate().path }.getOrNull()
            if (selected != null) onDesk(desk.copy(zip = selected.toString()))
        }) { Text("预览 ZIP") }
    }
    TextButton({ chooseFile("选择已构建的候选 ZIP")?.let { attached = it } }) { Text("选择现有 ZIP") }
    if (attached != null) Text(attached.toString(), color = muted)
    TextButton({
        task("验证 ZIP") { "已验证 ${studio.validate(candidate(), listOf(scene), size).frames} 帧" }
    }) { Text("验证内容") }
    Row {
        TextButton({ confirmation = "approve" }) { Text("确认验收") }
        TextButton({ confirmation = "register" }) { Text("更新发行索引") }
    }
    val pending = confirmation
    if (pending != null) AlertDialog(
        onDismissRequest = { confirmation = null },
        title = { Text(if (pending == "approve") "验收候选包" else "登记发行") },
        text = { Text(if (pending == "approve") "将验收结果绑定到当前候选 ZIP。" else "登记 $period 的 $version，并签名更新本地发行索引。") },
        confirmButton = {
            Button({
                confirmation = null
                if (pending == "approve") task("确认验收") { studio.approve(candidate()); "已验收" }
                else task("更新发行索引") { studio.register(candidate(), release.ifBlank { null }, null); "本地索引已签名" }
            }) { Text("确认") }
        },
        dismissButton = { TextButton({ confirmation = null }) { Text("取消") } }
    )
}
