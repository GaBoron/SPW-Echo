package dev.gaboron.echo

import dev.gaboron.echo.previewapi.PreviewData
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CancellationException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    System.setOut(PrintStream(System.out, true, Charsets.UTF_8))
    System.setErr(PrintStream(System.err, true, Charsets.UTF_8))
    studioCall {
        val flags = args.filter { it in setOf("--offline", "--variants") }.toSet()
        val positional = args.filterNot { it in flags }
        val options = positional.dropWhile { !it.startsWith("--") }.chunked(2).associate { pair ->
            require(pair.size == 2 && pair[0].startsWith("--") && !pair[1].startsWith("--")) { "缺少选项值：$pair" }
            pair[0].removePrefix("--") to pair[1]
        }
        val words = positional.takeWhile { !it.startsWith("--") }
        if (words.firstOrNull() == "help") {
            println("""
                Echo Studio
                  PERIOD [--page cover|motion|N] [--offline]  打开指定期号
                  build PERIOD                             增量构建
                  stats PERIOD --out RESULT [--history FILE]
                  render PERIOD --out DIR [--page cover|motion|N|all] [--variants]
                               [--time MS] [--size 540x960] [--zip FILE]
                  verify PERIOD --zip FILE --out RECEIPT [--history FILE]
            """.trimIndent())
            return
        }
        val root = (options["root"] ?: System.getProperty("echo.studio.root"))?.let { Path.of(it).toAbsolutePath().normalize() }
            ?: findReports()
        require(root != null && root.resolve("editions").isDirectory()) { "请在报告工作树运行，或用 --root 指定路径。" }
        val plugin = (options["plugin"] ?: System.getProperty("echo.studio.plugin"))?.let { Path.of(it).toAbsolutePath() }
            ?: root.resolveSibling("SPW Echo")
        val studio = StudioWorkspace(root, plugin, "--offline" in flags)
        val browserPeriod = if (words.isEmpty()) System.getProperty("echo.studio.previewPeriod")
            else words.singleOrNull()?.takeIf(periodPattern::matches)
        if (browserPeriod != null) {
            studio.requireEdition(browserPeriod)
            openBrowser(studio, browserPeriod, options["page"] ?: System.getProperty("echo.studio.previewPage"))
            return
        }
        require(words.isNotEmpty()) { "启动 Studio 时请指定期号（YYYY 或 YYYY-MM）。" }
        require(words.size == 2 && periodPattern.matches(words[1])) { "命令需要 YYYY 或 YYYY-MM 期号。" }
        val (command, period) = words
        if (command == "build") {
            println(studio.build(period, System.err::println))
            return
        }
        require(command in setOf("stats", "render", "verify")) { "未知命令 $command。" }
        val out = Path.of(requireNotNull(options["out"]) { "缺少 --out。" }).toAbsolutePath()
        val archive = options["zip"]?.let { Path.of(it).toAbsolutePath() } ?: run {
            require(command != "verify") { "verify 需要 --zip。" }
            studio.build(period, System.err::println)
        }
        val size = options["size"]?.let(StudioSize::parse) ?: StudioSize()
        val history = options["history"]?.let { Path.of(it).toAbsolutePath() }
        studio.open(period, archive, preview = command != "verify").use { report ->
            when (command) {
                "stats" -> {
                    val result = report.stats(report.typical(), history) ?: error("这期没有统计程序。")
                    writeOutput(out, result)
                    println(out)
                }
                "render" -> renderReport(report, out, options["page"] ?: "all", size,
                    options["time"]?.toLong(), "--variants" in flags)
                "verify" -> verifyBundle(studio, report, out, size, history)
            }
        }
    }.exceptionOrNull()?.let {
        System.err.println(it.message ?: it.toString())
        exitProcess(1)
    }
}

internal inline fun <T> studioCall(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (failure: Throwable) {
    if (failure is CancellationException || failure !is Exception && failure !is LinkageError &&
        failure !is java.util.ServiceConfigurationError && failure !is AssertionError) throw failure
    Result.failure(failure)
}

private fun findReports(): Path? {
    val launcher = Path.of(StudioWorkspace::class.java.protectionDomain.codeSource.location.toURI())
    return sequenceOf(Path.of(".").toAbsolutePath().normalize(), launcher)
        .flatMap { path -> generateSequence(path) { it.parent } }.firstOrNull {
            it.resolve("settings.gradle.kts").isRegularFile() && it.resolve("editions").isDirectory()
        }
}

private fun renderReport(report: LoadedEdition, out: Path, requested: String, size: StudioSize, time: Long?, variants: Boolean) {
    val data = report.typical()
    val stats = data.result ?: report.stats(data)
    val pages = report.pages(data, stats)
    val available = report.pageIds(pages)
    val selection = if (requested == "all") available else listOf(requested)
    require(selection.all { it in available }) { "页面不存在。可用页面：${available.joinToString()}。" }
    val options = if (variants) report.variants(data, stats).map { it to lazy { report.pages(it.data) } } else emptyList()
    for (page in selection) {
        val frame = time ?: if (page == "motion") 2500L else null
        writeOutput(out.resolve("$page.png"), renderPng(report, pages, page, size, frame))
        for ((index, option) in options.filter { page.toIntOrNull() in it.first.pages }.withIndex()) {
            val (variant, body) = option
            writeOutput(out.resolve("$page-${index + 1}.png"), renderPng(report, body.value, page, size, frame))
            println("$page-${index + 1}.png\t${variant.title}")
        }
    }
    println(out)
}

private fun verifyBundle(studio: StudioWorkspace, report: LoadedEdition, out: Path, size: StudioSize, history: Path?) {
    require(!report.assets.hasBody() || report.hasProgram) { "正式报告 ZIP 缺少 program.jar。" }
    require(Files.size(report.archive) <= 32L * 1024 * 1024) { "资源包超过 32 MiB。" }
    val digest = sha256(report.archive)
    ZipFile(report.archive.toFile()).use { zip ->
        val names = zip.stream().map { it.name }.toList()
        require(names.distinct().size == names.size && names.all {
            it in setOf("edition.properties", "cover.webp", "motion.webp", "cover.jar", "program.jar") ||
                it.matches(Regex("pages/[A-Za-z0-9_-]+[.]webp"))
        }) { "发布 ZIP 包含重复条目或预览专用文件。" }
        for (name in listOf("cover.jar", "program.jar")) {
            val jar = zip.getEntry(name) ?: continue
            ZipInputStream(zip.getInputStream(jar)).use { entries ->
                generateSequence { entries.nextEntry }.forEach {
                    require(!it.name.startsWith("dev/gaboron/echo/previewapi/") &&
                        !it.name.startsWith("META-INF/services/dev.gaboron.echo.previewapi.") &&
                        !it.name.startsWith("dev/gaboron/echo/studio/")) { "发行 JAR 包含 Studio 专用代码。" }
                }
            }
        }
    }
    val period = report.edition.id()
    val local = studio.root.resolve("build/report-preview/studio/$period/preview.zip")
    fun render(data: PreviewData): Int {
        // Run the final program against ordinary source events. Ignore development result overrides.
        val pages = report.pages(data, report.stats(data, history))
        require(!report.hasProgram || pages.isNotEmpty()) { "正式统计程序没有生成正文。" }
        val ids = report.pageIds(pages)
        for (page in ids) renderPng(report, pages, page, size, if (page == "motion") 2500 else null)
        return ids.size
    }
    val count = if (local.isRegularFile()) studio.open(period, local).use { render(it.typical()) } else render(PreviewData())
    require(sha256(report.archive) == digest) { "验证期间 ZIP 发生变化。" }
    val receipt = "period=$period\ncover=${!report.assets.hasBody()}\nsha256=$digest\n"
    writeOutput(out, receipt.toByteArray())
    println("已验证 $count 个页面。$out")
}

private fun writeOutput(path: Path, bytes: ByteArray) {
    Files.createDirectories(path.parent)
    Files.write(path, bytes)
}
