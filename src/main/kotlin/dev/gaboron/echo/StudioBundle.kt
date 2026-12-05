package dev.gaboron.echo

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

internal data class BundleCandidate(val period: String, val version: String, val cover: Boolean, val path: Path) {
    init {
        require(periodPattern.matches(period)) { "无效期号：$period" }
        require(version.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,31}"))) { "无效资源版本：$version" }
    }

    private val kind get() = if (cover) "cover" else "report"
    fun receipt(studio: StudioWorkspace) = studio.home.resolve("validation/$period/$version-$kind.json")
    fun arguments() = listOf(period, version) + if (cover) listOf("--cover") else emptyList()
}

internal data class BundleReview(val period: String, val version: String, val cover: Boolean, val sha256: String,
                                 val frames: Int, val approved: Boolean)

internal fun StudioWorkspace.candidate(period: String, version: String, cover: Boolean, path: Path? = null) =
    BundleCandidate(period, version, cover, path ?: home.resolve("staged/$period/$version-${if (cover) "cover" else "report"}.zip"))

internal fun StudioWorkspace.stage(candidate: BundleCandidate, log: (String) -> Unit = {}): Path {
    val output = candidate.path.toAbsolutePath().normalize()
    require(listOf("covers", "releases", "editions", "programs").none { output.startsWith(root.resolve(it)) }) {
        "候选 ZIP 应放在 Studio 工作目录或独立的导出目录。"
    }
    val assets = build(candidate.period, log)
    open(candidate.period, assets).use { report ->
        val program = assets.resolve("program.jar")
        val command = mutableListOf(python, "-B", root.resolve("package.py").toString())
        command += candidate.arguments()
        command += listOf("--output", candidate.path.toString())
        if (!candidate.cover && program.isRegularFile()) command += listOf("--program-jar", program.toString())
        report.coverPath?.let { command += listOf("--cover-jar", it.toString()) }
        runTool(command, log)
    }
    return candidate.path
}

internal fun StudioWorkspace.validate(
    candidate: BundleCandidate, selections: List<SceneChoice>, size: StudioSize, log: (String) -> Unit = {}
): BundleReview {
    require(selections.isNotEmpty() || candidate.cover) { "正式报告至少需要一个验证场景。" }
    require(Files.size(candidate.path) <= 32L * 1024 * 1024) { "资源包超过 32 MiB。" }
    val original = digest(listOf(candidate.path))
    ZipFile(candidate.path.toFile()).use { zip ->
        val names = zip.stream().map { it.name }.toList()
        require(names.distinct().size == names.size && names.all {
            it in setOf("edition.properties", "cover.webp", "motion.webp", "cover.jar", "program.jar") ||
                it.matches(Regex("pages/[A-Za-z0-9_-]+\\.webp"))
        }) { "资源包包含重复条目或非发行文件。" }
        for (jar in listOf("cover.jar", "program.jar")) {
            val entry = zip.getEntry(jar) ?: continue
            java.util.zip.ZipInputStream(zip.getInputStream(entry)).use { input ->
                generateSequence { input.nextEntry }.forEach {
                    require(!it.name.startsWith("dev/gaboron/echo/previewapi/") &&
                        !it.name.startsWith("META-INF/services/dev.gaboron.echo.previewapi.") &&
                        !it.name.startsWith("dev/gaboron/echo/studio/")) { "报告 JAR 含 Studio 专用代码。" }
                }
            }
        }
    }
    val output = home.resolve("verification/${candidate.period}/$original")
    val captures = open(candidate.period, candidate.path).use { report ->
        require(if (candidate.cover) !report.assets.hasBody() else report.hasProgram) {
            "ZIP 的封面或正式正文类型与候选包不一致。"
        }
        val scenarios = if (candidate.cover) listOf(SceneChoice("cover", "封面", StudioScenario())) else selections
        // Recalculate with the final program. A manually edited result may belong to a different program version.
        val originals = scenarios.map { it.copy(scenario = it.scenario.withResult(null), definition = null) }
        if (!candidate.cover) {
            for (selection in originals) require(report.pages(selection, log).body.isNotEmpty()) {
                "场景 ${selection.id} 没有正文。"
            }
        }
        val done = batchRender(report, originals, FrameOptions(size, null), "all", output)
        val motion = if (report.assets.hasMotion()) batchRender(
            report, originals.take(1), FrameOptions(size, 2000), "motion", output.resolve("animation")
        ) else emptyList()
        done.size + motion.size
    }
    require(original == digest(listOf(candidate.path))) { "验证期间 ZIP 已变化。" }
    return BundleReview(candidate.period, candidate.version, candidate.cover, original, captures, false).also {
        writeJson(candidate.receipt(this), it)
    }
}

private fun StudioWorkspace.review(candidate: BundleCandidate): BundleReview {
    val file = candidate.receipt(this)
    require(file.exists()) { "请先验证该候选包。" }
    val review = json.fromJson(file.readText(), BundleReview::class.java)
    require(review.period == candidate.period && review.version == candidate.version && review.cover == candidate.cover &&
        review.sha256 == digest(listOf(candidate.path))) { "ZIP 与验收记录不一致，请重新验证。" }
    return review
}

internal fun StudioWorkspace.approve(candidate: BundleCandidate): BundleReview =
    review(candidate).copy(approved = true).also { writeJson(candidate.receipt(this), it) }

internal fun StudioWorkspace.register(candidate: BundleCandidate, release: String?, key: Path?, log: (String) -> Unit = {}) {
    require(review(candidate).approved) { "候选包尚未通过人工验收。" }
    val command = mutableListOf(python, "-B", root.resolve("package.py").toString())
    command += candidate.arguments()
    if (release != null) command += release
    command += listOf("--register", candidate.path.toString(), "--approval", candidate.receipt(this).toString())
    if (key != null) command += listOf("--key", key.toString())
    runTool(command, log)
}

internal fun bundleCommand(studio: StudioWorkspace, period: String, args: StudioArgs) {
    val kind = args["kind"] ?: "report"
    require(kind in listOf("cover", "report")) { "发行类型使用 cover 或 report。" }
    val candidate = studio.candidate(period, args.required("version"), kind == "cover", args.path("zip"))
    when (args.words.getOrNull(1)) {
        "stage" -> println(studio.stage(candidate, System.err::println))
        "validate" -> studio.open(period, candidate.path).use { report ->
            println(json.toJson(studio.validate(candidate, pickScenes(studio, report, args), args.frame().size, System.err::println)))
        }
        "approve" -> {
            require(args["confirm"] == "true") { "人工验收完成后用 --confirm 标记。" }
            println(json.toJson(studio.approve(candidate)))
        }
        "register" -> {
            require(args["confirm"] == "true") { "确认登记发行时使用 --confirm。" }
            studio.register(candidate, args["release"], args.path("key"), ::println)
        }
        else -> error("bundle 支持 stage、validate、approve、register。")
    }
}
