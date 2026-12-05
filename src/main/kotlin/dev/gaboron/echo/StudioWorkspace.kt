package dev.gaboron.echo

import dev.gaboron.echo.previewapi.PreviewData
import dev.gaboron.echo.previewapi.ReportPreview
import dev.gaboron.echo.reportapi.ReportArtworkProgram
import dev.gaboron.echo.reportapi.ReportCoverMotion
import dev.gaboron.echo.reportapi.ReportDamage
import dev.gaboron.echo.reportapi.ReportEvent
import dev.gaboron.echo.reportapi.ReportInput
import dev.gaboron.echo.reportapi.ReportPage
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.ZoneId
import java.util.HexFormat
import java.util.ServiceLoader
import java.util.function.Consumer
import java.util.zip.ZipFile
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

internal val periodPattern = Regex("[0-9]{4}(-(0[1-9]|1[0-2]))?")

internal class StudioWorkspace(val root: Path, private val plugin: Path, private val offline: Boolean) {
    private val cache = root.resolve("build/studio-workspace")

    fun periods(): List<String> = listOf("month", "year").flatMap { kind ->
        val folder = root.resolve("editions/$kind")
        if (!folder.isDirectory()) emptyList() else Files.list(folder).use { paths ->
            paths.filter { periodPattern.matches(it.name) && it.resolve("edition.properties").isRegularFile() }
                .map { it.name }.toList()
        }
    }.sortedDescending()

    fun stamps(period: String): List<Triple<Path, Long, Long>> =
        listOf(source(period), root.resolve("programs/$period/src")).flatMap { folder ->
            if (!folder.isDirectory()) emptyList() else Files.walk(folder).use { paths ->
                paths.filter(Files::isRegularFile).sorted().map {
                    Triple(it, Files.getLastModifiedTime(it).toMillis(), Files.size(it))
                }.toList()
            }
        }

    private fun source(period: String): Path {
        require(periodPattern.matches(period)) { "无效期号 $period。" }
        return root.resolve("editions/${if (period.length == 4) "year" else "month"}/$period")
    }

    fun build(period: String, log: (String) -> Unit = {}): Path {
        require(source(period).resolve("edition.properties").isRegularFile()) { "找不到期号 $period。" }
        val bin = if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java"
        val wrapper = plugin.resolve("gradle/wrapper/gradle-wrapper.jar")
        require(wrapper.isRegularFile()) { "找不到 Gradle Wrapper：$wrapper" }
        val java = Path.of(System.getProperty("java.home"), "bin", bin)
        val args = listOf(java.toString(), "--enable-native-access=ALL-UNNAMED", "-cp", wrapper.toString(),
            "org.gradle.wrapper.GradleWrapperMain", "-p", root.toString(), "studioBuild",
            "-PpreviewPeriod=$period", "-PechoPluginDir=$plugin", "--project-cache-dir",
            cache.resolve("gradle").toString(), "--console=plain") + if (offline) listOf("--offline") else emptyList()
        val child = ProcessBuilder(args).directory(root.toFile()).redirectErrorStream(true).start()
        try {
            val lines = ArrayDeque<String>()
            child.inputStream.bufferedReader().useLines {
                it.forEach { line ->
                    if (lines.size == 30) lines.removeFirst()
                    lines.addLast(line)
                    log(line)
                }
            }
            check(child.waitFor() == 0) { lines.joinToString("\n") }
        } finally {
            if (child.isAlive) child.destroy()
        }
        val archive = root.resolve("build/report-preview/studio/$period/preview.zip")
        val snapshot = cache.resolve("builds/$period/${sha256(archive)}.zip")
        writeOnce(snapshot) { Files.readAllBytes(archive) }
        return snapshot
    }

    fun open(period: String, archive: Path, preview: Boolean = true) =
        LoadedEdition(period, archive, cache.resolve("modules/${sha256(archive)}"), preview)
}

internal class LoadedEdition(period: String, val archive: Path, cache: Path, loadPreview: Boolean) : AutoCloseable {
    val edition = ReportEdition.create(period, "", null)
    val assets = ReportAssets.read(archive)
    private val modules = mutableListOf<AutoCloseable>()
    private val program: ReportModule<dev.gaboron.echo.reportapi.ReportProgram>?
    private val motion: ReportModule<ReportCoverMotion>?
    private val preview: ReportPreview?

    init {
        try {
            program = extract(ReportAssets.PROGRAM, cache)?.let { ReportModule.open(it).also(modules::add) }
            motion = extract(ReportAssets.COVER_PROGRAM, cache)?.let {
                ReportModule.open(it, ReportCoverMotion::class.java).also(modules::add)
            }
            preview = if (loadPreview) extract("preview.jar", cache)?.let { jar ->
                val parent = program?.loader() ?: ReportPreview::class.java.classLoader
                val loader = URLClassLoader(arrayOf(jar.toUri().toURL()), parent).also(modules::add)
                val entries = ServiceLoader.load(ReportPreview::class.java, loader).stream()
                    .filter { it.type().classLoader == loader }.toList()
                require(entries.size == 1) { "preview.jar 应注册一个 ReportPreview 服务。" }
                entries.single().get()
            } else null
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    val hasProgram get() = program != null
    val titles get() = preview?.titles().orEmpty()
    private val period = input(emptyList())

    fun motion(): ReportCoverMotion? = motion?.provider()?.get()
    fun typical(): PreviewData = preview?.typical(period) ?: PreviewData()

    fun stats(data: PreviewData, history: Path? = null): ByteArray? =
        program?.provider()?.get()?.calculate(history?.let { localHistory(edition, it, null) } ?: input(data.events))

    fun pages(data: PreviewData, result: ByteArray? = data.result ?: stats(data)): List<ReportPage> {
        if (result == null) return emptyList()
        val author = requireNotNull(program).provider().get()
        return if (author is ReportArtworkProgram) {
            author.prepareArtwork(result.copyOf(), data.artwork)
            author.pages(result.copyOf(), data.artwork)
        } else author.pages(result.copyOf())
    }

    fun variants(data: PreviewData, result: ByteArray?) =
        if (result == null) emptyList() else preview?.variants(period, data, result.copyOf()).orEmpty()

    private fun input(events: List<ReportEvent>) = object : ReportInput {
        override fun id() = edition.id()
        override fun start() = edition.start()
        override fun end() = edition.end()
        override fun calendarZone(): ZoneId = ZoneId.systemDefault()
        override fun readEvents(read: Consumer<ReportEvent>, damage: Consumer<ReportDamage>) = events.forEach(read::accept)
    }

    private fun extract(name: String, cache: Path): Path? = ZipFile(archive.toFile()).use { zip ->
        val entry = zip.getEntry(name) ?: return null
        cache.resolve(name).also { file ->
            writeOnce(file) { zip.getInputStream(entry).use { ReportResources.readBounded(it, ReportAssets.MAX_PROGRAM) } }
        }
    }

    override fun close() = modules.asReversed().forEach(AutoCloseable::close)
}

internal fun sha256(path: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(path).use { input ->
        val bytes = ByteArray(65536)
        var count = input.read(bytes)
        while (count != -1) {
            digest.update(bytes, 0, count)
            count = input.read(bytes)
        }
    }
    return HexFormat.of().formatHex(digest.digest())
}

private fun writeOnce(file: Path, bytes: () -> ByteArray) {
    if (file.isRegularFile()) return
    Files.createDirectories(file.parent)
    val pending = Files.createTempFile(file.parent, ".studio-", ".pending")
    Files.write(pending, bytes())
    Files.move(pending, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
        java.nio.file.StandardCopyOption.REPLACE_EXISTING)
}
