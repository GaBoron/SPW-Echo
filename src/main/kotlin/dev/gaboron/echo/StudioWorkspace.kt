package dev.gaboron.echo

import dev.gaboron.echo.ReportAssets
import dev.gaboron.echo.ReportEdition
import dev.gaboron.echo.ReportModule
import dev.gaboron.echo.ReportResources
import dev.gaboron.echo.previewapi.PreviewResultEditor
import dev.gaboron.echo.previewapi.ReportPreviewControls
import dev.gaboron.echo.reportapi.ReportArtworkProgram
import dev.gaboron.echo.reportapi.ReportCoverMotion
import dev.gaboron.echo.reportapi.ReportPage
import java.io.IOException
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Properties
import java.util.ServiceLoader
import java.util.zip.ZipFile
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText

internal class StudioWorkspace(
    val root: Path,
    val home: Path,
    val plugin: Path,
    val offline: Boolean,
    val python: String = System.getenv("ECHO_STUDIO_PYTHON") ?: "python"
) {
    val scenarios = ScenarioStore(home)
    private val windows = System.getProperty("os.name").startsWith("Windows")

    fun periods(): List<String> = listOf("month", "year").flatMap { kind ->
        val folder = root.resolve("editions/$kind")
        if (!folder.isDirectory()) emptyList() else Files.list(folder).use { entries ->
            entries.filter { periodPattern.matches(it.name) && it.resolve("edition.properties").isRegularFile() }
                .map { it.name }.toList()
        }
    }.distinct().sortedDescending()

    fun source(period: String): Path {
        require(periodPattern.matches(period)) { "无效期号：$period" }
        return root.resolve("editions/${if (period.length == 4) "year" else "month"}/$period")
    }

    fun filesChanged(period: String): List<Pair<Path, Long>> =
        listOf(source(period), root.resolve("programs/$period/src")).flatMap { folder ->
            if (!folder.isDirectory()) emptyList() else Files.walk(folder).use { paths ->
                paths.filter(Files::isRegularFile).sorted().map {
                    it to Files.getLastModifiedTime(it).toMillis()
                }.toList()
            }
        }

    fun build(period: String, log: (String) -> Unit = {}): Path {
        require(source(period).resolve("edition.properties").isRegularFile()) { "找不到报告期号 $period" }
        val java = Path.of(System.getProperty("java.home"), "bin", if (windows) "java.exe" else "java")
        val wrapper = plugin.resolve("gradle/wrapper/gradle-wrapper.jar")
        require(wrapper.isRegularFile()) { "找不到相邻插件工作树的 Gradle Wrapper：$wrapper" }
        val command = listOf(java.toString(), "--enable-native-access=ALL-UNNAMED", "-classpath", wrapper.toString(), "org.gradle.wrapper.GradleWrapperMain",
            "-p", root.toString(), "studioBuild", "-PpreviewPeriod=$period", "-PechoPluginDir=$plugin",
            "--project-cache-dir", home.resolve("gradle/$period").toString(), "--console=plain") +
            if (offline) listOf("--offline") else emptyList()
        runTool(command, log)
        val output = root.resolve("build/report-preview/studio/$period")
        val flags = Properties().apply { Files.newInputStream(output.resolve("studio.properties")).use(::load) }
        val inputs = buildList {
            add(output.resolve("artwork.zip"))
            if (flags.getProperty("program").toBoolean()) add(output.resolve("program.jar"))
            if (flags.getProperty("controls").toBoolean()) add(output.resolve("preview-controls.jar"))
        }
        val version = digest(inputs)
        val snapshot = home.resolve("builds/$period/$version")
        Files.createDirectories(snapshot)
        for (input in inputs) {
            val copy = snapshot.resolve(input.name)
            if (!copy.exists()) {
                try {
                    Files.copy(input, copy)
                } catch (_: java.nio.file.FileAlreadyExistsException) {
                    // Another Studio instance already saved this build.
                }
            }
        }
        return snapshot
    }

    fun open(period: String, path: Path): LoadedEdition {
        val directory = path.isDirectory()
        return LoadedEdition(
            period, if (directory) path.resolve("artwork.zip") else path,
            path.resolve("program.jar").takeIf { directory && it.isRegularFile() },
            path.resolve("preview-controls.jar").takeIf { directory && it.isRegularFile() },
            home.resolve("modules")
        )
    }

    fun choices(report: LoadedEdition): List<SceneChoice> {
        val builtIn = samples.map { (id, label) ->
            SceneChoice(id, label, StudioScenario(label = label, pictureMode = if (id == "missing") "none" else "local"))
        }
        val defined = report.controls?.scenarios().orEmpty().map { scene ->
            SceneChoice("edition-${localName(scene.id)}", scene.label,
                StudioScenario(label = scene.label, sample = scene.sample, seed = scene.seed,
                    events = scene.events, pictureMode = scene.pictureMode).validate(), scene)
        }
        val saved = scenarios.saved()
        val overridden = saved.map { it.id }.toSet()
        return (builtIn + defined).filterNot { it.id in overridden } + saved
    }

    fun runTool(command: List<String>, log: (String) -> Unit = {}) {
        val process = ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start()
        val tail = ArrayDeque<String>()
        try {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (tail.size >= 35) tail.removeFirst()
                    tail.addLast(line)
                    log(line)
                }
            }
            val status = process.waitFor()
            if (status != 0) throw IOException("命令退出 $status\n${tail.joinToString("\n")}")
        } finally {
            if (process.isAlive) process.destroy()
        }
    }
}

internal fun digest(files: List<Path>): String {
    val hash = MessageDigest.getInstance("SHA-256")
    for (file in files) {
        // A digest of digests preserves file boundaries in multi-file workspace snapshots.
        val part = if (files.size == 1) hash else MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file).use { input ->
            val bytes = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(bytes)
                if (count < 0) break
                part.update(bytes, 0, count)
            }
        }
        if (part !== hash) hash.update(part.digest())
    }
    return HexFormat.of().formatHex(hash.digest())
}

internal class LoadedEdition(
    period: String,
    val archive: Path,
    programPath: Path?,
    controlsPath: Path?,
    moduleCache: Path
) : AutoCloseable {
    val edition = ReportEdition.create(period, "", null)
    val assets: ReportAssets = ReportAssets.read(archive)
    val coverPath = if (assets.hasCoverProgram()) extract(ReportAssets.COVER_PROGRAM, moduleCache) else null
    private val reportPath = programPath ?: if (assets.hasProgram()) extract(ReportAssets.PROGRAM, moduleCache) else null
    private val modules = mutableListOf<AutoCloseable>()
    private val reportModule = reportPath?.let { ReportModule.open(it).also(modules::add) }
    private val coverModule = try {
        coverPath?.let { ReportModule.open(it, ReportCoverMotion::class.java).also(modules::add) }
    } catch (failure: Throwable) {
        close()
        throw failure
    }
    val controls: ReportPreviewControls? = try {
        controlsPath?.let { path ->
            val parent = reportModule?.loader() ?: ReportPreviewControls::class.java.classLoader
            val loader = URLClassLoader(arrayOf(path.toUri().toURL()), parent).also(modules::add)
            val found = ServiceLoader.load(ReportPreviewControls::class.java, loader).stream()
                .filter { it.type().classLoader == loader }.toList()
            require(found.size <= 1) { "预览 JAR 只能注册一个 ReportPreviewControls。" }
            found.firstOrNull()?.get()
        }
    } catch (failure: Throwable) {
        close()
        throw failure
    }
    val hasProgram: Boolean get() = reportModule != null

    fun motion() = coverModule?.provider()?.get()

    fun calculate(scene: SceneChoice, reportDamage: (String) -> Unit = {}): ByteArray? {
        val program = reportModule?.provider()?.get() ?: return null
        val input = scene.scenario.input(edition)
        val withDiagnostics = object : dev.gaboron.echo.reportapi.ReportInput by input {
            override fun readEvents(events: java.util.function.Consumer<dev.gaboron.echo.reportapi.ReportEvent>,
                                    damage: java.util.function.Consumer<dev.gaboron.echo.reportapi.ReportDamage>) {
                input.readEvents(events) {
                    reportDamage(it.toString())
                    damage.accept(it)
                }
            }
        }
        return program.calculate(withDiagnostics).let { scene.definition?.editResult?.invoke(it) ?: it }
    }

    fun pages(scene: SceneChoice, diagnostics: (String) -> Unit = {}): StudioPages {
        val result = scene.scenario.resultBytes() ?: calculate(scene, diagnostics)
        val artwork = StudioPictures(scene.scenario)
        val pages = if (result == null) emptyList() else {
            val program = requireNotNull(reportModule) { "这个期号没有统计程序。" }.provider().get()
            when (program) {
                is ReportArtworkProgram -> {
                    program.prepareArtwork(result.copyOf(), artwork)
                    program.pages(result.copyOf(), artwork)
                }
                else -> program.pages(result.copyOf())
            }
        }
        return StudioPages(result, pages, artwork.requests.toList())
    }

    fun editor(page: Int, result: ByteArray): PreviewResultEditor? {
        val controls = controls ?: return null
        controls.editor(page, result.copyOf())?.let { return it }
        val fields = controls.numbers(page, result.copyOf())
        if (fields.isEmpty()) return null
        val numbers = fields.associate { field -> field.label to field.value }
        return PreviewResultEditor("统计结果", json.toJson(numbers)) { draft ->
            val values = com.google.gson.JsonParser.parseString(draft).asJsonObject
            var updated = result
            for ((index, field) in fields.withIndex()) {
                val value = values[field.label]?.asBigDecimal ?: continue
                if (value.compareTo(field.value) != 0) {
                    updated = controls.numbers(page, updated.copyOf())[index].update(value)
                }
            }
            updated
        }
    }

    private fun extract(name: String, cache: Path): Path {
        val folder = cache.resolve(digest(listOf(archive)))
        Files.createDirectories(folder)
        val jar = folder.resolve(name)
        if (!jar.exists()) {
            val pending = Files.createTempFile(folder, "studio-", ".jar")
            ZipFile(archive.toFile()).use { zip ->
                zip.getInputStream(zip.getEntry(name)).use { input ->
                    Files.write(pending, ReportResources.readBounded(input, ReportAssets.MAX_PROGRAM))
                }
            }
            try {
                Files.move(pending, jar, StandardCopyOption.ATOMIC_MOVE)
            } catch (exists: java.nio.file.FileAlreadyExistsException) {
                if (!jar.isRegularFile()) throw exists
            }
        }
        return jar
    }

    override fun close() {
        for (module in modules.asReversed()) module.close()
    }
}

internal data class StudioPages(val result: ByteArray?, val body: List<ReportPage>, val pictures: List<PictureKey>)
