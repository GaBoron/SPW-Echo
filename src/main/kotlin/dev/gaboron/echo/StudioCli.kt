package dev.gaboron.echo

import com.google.gson.JsonParser
import dev.gaboron.echo.reportapi.ReportEvent
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeBytes

internal fun runCli(studio: StudioWorkspace, args: StudioArgs) {
    if (args.command == "help") {
        println("""
            Echo Studio
              list [editions|pages|scenes] [--period ID] [--zip PATH]
              scene new|read|update|copy|events|import|export|reset ID [--period ID]
              stats --period ID --scene ID [--out FILE] [--result-json FILE]
              render --period ID [--page cover|motion|N|all] [--scene ID[,ID]|all] --out DIR
              compare --period ID --against ZIP_OR_BUILD --out DIR [same render options]
              desk-shot --period ID [--page N] [--scene ID] --out FILE
              baseline mark|check --period ID --id NAME [same render options]
              bundle stage|validate|approve|register --period ID
            Preview options: --size 540x960 --time MS --zip PATH --scene-file PATH --offline
        """.trimIndent())
        return
    }
    val target = args.words.getOrNull(1)
    if (args.command == "list" && (target == null || target == "editions")) {
        println(json.toJson(studio.periods()))
        return
    }
    if (args.command == "scene") {
        sceneCommand(studio, args)
        return
    }
    val period = args["period"] ?: studio.periods().firstOrNull() ?: error("没有可用期号。")
    if (args.command == "bundle") {
        bundleCommand(studio, period, args)
        return
    }
    val source = args.path("zip") ?: studio.build(period, System.err::println)
    studio.open(period, source).use { report ->
        val choices = pickScenes(studio, report, args)
        val first = choices.firstOrNull()
        fun primary() = requireNotNull(first) { "选择至少一个场景。" }
        when (args.command) {
            "list" -> when (target) {
                "pages" -> println(json.toJson(report.pageIds(report.pages(primary(), System.err::println))))
                "scenes" -> println(json.toJson(studio.choices(report).map { scene ->
                    mapOf("id" to scene.id, "label" to scene.label, "pages" to scene.definition?.pages,
                        "branches" to scene.definition?.branches)
                }))
                else -> error("list 支持 editions、pages 和 scenes。")
            }
            "stats" -> {
                val scene = primary()
                val result = report.calculate(scene, System.err::println) ?: error("这个期号没有统计程序。")
                val editor = report.editor((args["page"]?.toIntOrNull() ?: 1) - 1, result)
                val edit = args.path("result-json")
                val output = if (edit == null) result else requireNotNull(editor) {
                    "该报告需要在预览代码中定义统计结果编辑器。"
                }.apply(edit.readText())
                args.path("out")?.let { file ->
                    Files.createDirectories(file.parent)
                    file.writeBytes(output)
                }
                args["save"]?.let { studio.scenarios.save(it, scene.scenario.withResult(output)) }
                val data = report.editor((args["page"]?.toIntOrNull() ?: 1) - 1, output)?.json?.let(JsonParser::parseString)
                println(json.toJson(mapOf("bytes" to output.size, "result" to data, "out" to args["out"])))
            }
            "render" -> println(json.toJson(batchRender(report, choices, args.frame(), args.pageSelection(), Path.of(args.required("out")))))
            "desk-shot" -> {
                val output = Path.of(args.required("out")).toAbsolutePath()
                captureDesk(studio, report, primary(), args["page"] ?: "cover", output)
                println(output)
            }
            "compare" -> studio.open(period, Path.of(args.required("against")).toAbsolutePath()).use { before ->
                val out = Path.of(args.required("out"))
                val config = args.frame()
                val pages = args.pageSelection()
                val old = batchRender(before, choices.map { it.copy(definition = null) }, config, pages, out.resolve("before"))
                val new = batchRender(report, choices, config, pages, out.resolve("after"))
                println(json.toJson(compareFiles(old, new, out.resolve("diff"))))
            }
            "baseline" -> {
                val folder = studio.home.resolve("baselines/${localName(args.required("id"))}")
                val config = args.frame()
                val pages = args.pageSelection()
                when (target) {
                    "mark" -> println(json.toJson(batchRender(report, choices, config, pages, folder)))
                    "check" -> {
                        require(folder.exists()) { "基准不存在：$folder" }
                        val out = args.path("out") ?: studio.home.resolve("baseline-check")
                        val new = batchRender(report, choices, config, pages, out.resolve("after"))
                        val old = buildList {
                            Files.walk(folder).use { files ->
                                files.filter { it.fileName.toString().endsWith(".png") }.sorted().forEach { file ->
                                    val key = folder.relativize(file).iterator().asSequence().joinToString("/")
                                    add(Capture(key, file.toString()))
                                }
                            }
                        }
                        val differences = compareFiles(old, new, out.resolve("diff"))
                        println(json.toJson(differences))
                    }
                    else -> error("baseline 需要 mark 或 check。")
                }
            }
            else -> error("未知命令 ${args.command}，运行 help 查看用法。")
        }
    }
}

internal data class FrameOptions(val size: StudioSize, val time: Long?)
internal fun StudioArgs.frame() = FrameOptions(
    StudioSize.parse(get("size") ?: "540x960"),
    get("time")?.toLong()
)
internal fun StudioArgs.pageSelection() = get("page") ?: "all"

internal fun pickScenes(studio: StudioWorkspace, report: LoadedEdition, args: StudioArgs): List<SceneChoice> {
    args.path("scene-file")?.let { return listOf(SceneChoice("import", it.fileName.toString(), studio.scenarios.readFile(it))) }
    val choices = studio.choices(report)
    val requested = args["scene"] ?: "typical"
    return if (requested == "all") choices else requested.split(',').map { id ->
        choices.firstOrNull { it.id == id } ?: error("找不到数据场景 $id。")
    }
}

private fun sceneCommand(studio: StudioWorkspace, args: StudioArgs) {
    val action = args.words.getOrNull(1)
    val id = localName(args.words.getOrNull(2) ?: error("缺少场景名称。"))
    val store = studio.scenarios
    val value = when (action) {
        "new" -> StudioScenario(label = id, sample = args["sample"] ?: "typical")
        "read", "export" -> store.read(id)
        "import" -> store.readFile(Path.of(args.required("file")))
        "copy" -> {
            val from = args.required("from")
            val source = studioCall { store.read(from) }.getOrElse { failure ->
                if (failure !is java.nio.file.NoSuchFileException) throw failure
                val period = args["period"] ?: studio.periods().firstOrNull() ?: error("没有可用期号。")
                studio.open(period, args.path("zip") ?: studio.build(period, System.err::println)).use { report ->
                    val selected = studio.choices(report).firstOrNull { it.id == from } ?: error("找不到数据场景 $from。")
                    if (selected.definition?.editResult != null) selected.scenario.withResult(report.calculate(selected))
                    else selected.scenario
                }
            }
            source.copy(label = args["label"] ?: id)
        }
        "update", "events" -> {
            val scene = store.read(id)
            if (action == "events") {
                val period = args.required("period")
                val raw = scene.input(dev.gaboron.echo.ReportEdition.create(period, "", null)).readAll {
                    System.err.println(it)
                }
                val message = json.toJson(raw)
                val file = args.path("out")
                if (file == null) println(message) else writeJson(file, raw)
                return
            }
            scene
        }
        "reset" -> store.read(id).copy(events = null, result = null, pictures = emptyMap())
        else -> error("未知场景命令。")
    }
    val eventFile = args.path("events")
    val raw: List<ReportEvent>? = eventFile?.let { requireNotNull(json.fromJson<List<ReportEvent>>(it.readText(), eventsType)) }
    val imageKey = args["picture-key"]
    val image = if (imageKey == null) emptyMap() else mapOf(imageKey to (args.path("picture")?.let(::pictureBytes) ?: ""))
    val history = args.path("history")?.toString()
    val edited = value.copy(
        label = args["label"] ?: value.label,
        sample = args["sample"] ?: value.sample,
        seed = args["seed"]?.toLong() ?: value.seed,
        history = history ?: value.history,
        mapFrom = args["map-from"] ?: value.mapFrom,
        zone = args["zone"] ?: value.zone,
        events = if (history == null) raw ?: value.events else null,
        result = if (raw != null || history != null || args["sample"] != null || args["seed"] != null)
            null else value.result,
        pictureDirectory = args.path("pictures")?.toString() ?: value.pictureDirectory,
        pictureMode = args["picture-mode"] ?: value.pictureMode,
        pictures = value.pictures + image
    ).let { scene -> args.path("result")?.let { scene.withResult(Files.readAllBytes(it)) } ?: scene }
    if (action !in listOf("read", "export")) store.save(id, edited)
    args.path("out")?.let { writeJson(it, edited) }
    println(json.toJson(edited))
}

internal data class Capture(val key: String, val path: String)

internal fun batchRender(report: LoadedEdition, choices: List<SceneChoice>, frame: FrameOptions,
                         pages: String, output: Path): List<Capture> = buildList {
    for (choice in choices) {
        val generated = report.pages(choice, System.err::println)
        val actual = report.pageIds(generated)
        val wanted = when (pages) {
            "all" -> actual
            "branch" -> choice.definition?.pages?.map(Int::toString) ?: actual
            else -> pages.split(',')
        }
        for (page in wanted) {
            require(page in actual) { "场景 ${choice.id} 没有页面 $page。" }
            val key = "${localName(choice.id)}/$page.png"
            val file = output.toAbsolutePath().resolve(key)
            Files.createDirectories(file.parent)
            file.writeBytes(renderPng(report, generated, page, frame.size, frame.time, choice.scenario.seed))
            add(Capture(key, file.toString()))
        }
    }
}

internal fun compareFiles(old: List<Capture>, new: List<Capture>, out: Path): List<Map<String, Any>> {
    val earlier = old.associateBy { it.key }
    val later = new.associateBy { it.key }
    return (earlier.keys + later.keys).sorted().mapNotNull { key ->
        val a = earlier[key]
        val b = later[key]
        if (a == null || b == null) return@mapNotNull mapOf("page" to key, "status" to if (a == null) "added" else "removed")
        val before = Path.of(a.path)
        val after = Path.of(b.path)
        if (Files.mismatch(before, after) == -1L) return@mapNotNull null
        val diff = out.resolve(key)
        val pixels = compareImages(before, after, diff)
        if (pixels.changed == 0) null else mapOf("page" to key, "changed" to pixels.changed,
            "percent" to pixels.percent, "image" to diff.toString())
    }
}
