package dev.gaboron.echo

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CancellationException
import kotlin.io.path.isDirectory
import kotlin.system.exitProcess

internal fun studioResult(block: () -> Unit): Result<Unit> = studioCall(block)

internal inline fun <T> studioCall(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (failure: Throwable) {
    if (failure is CancellationException || failure !is Exception && failure !is LinkageError &&
        failure !is java.util.ServiceConfigurationError && failure !is AssertionError) throw failure
    Result.failure(failure)
}

fun main(args: Array<String>) {
    System.setOut(java.io.PrintStream(System.out, true, Charsets.UTF_8))
    System.setErr(java.io.PrintStream(System.err, true, Charsets.UTF_8))
    val result = studioResult {
        val options = StudioArgs(args)
        val specified = options["root"] ?: System.getProperty("echo.studio.root")
        val root = specified?.let { Path.of(it).toAbsolutePath().normalize() } ?: findReports()
        require(root != null && reportRoot(root)) {
            "请在 reports 工作树运行，或用 --root 指定工作树。"
        }
        val plugin = (options["plugin"] ?: System.getProperty("echo.studio.plugin"))?.let { Path.of(it).toAbsolutePath() }
            ?: root.resolveSibling("SPW Echo")
        val home = (options["workspace"] ?: System.getenv("ECHO_STUDIO_HOME"))?.let { Path.of(it).toAbsolutePath().normalize() }
            ?: root.resolve("build/studio-workspace")
        require(listOf("editions", "programs", "covers", "releases").none { home.startsWith(root.resolve(it)) } &&
            home != root && !home.startsWith(plugin.normalize())) { "Studio 工作目录必须与源码和发行目录分开。" }
        Files.createDirectories(home)
        val workspace = StudioWorkspace(root, home, plugin, options["offline"] == "true")
        if (options.command in listOf("gui", "")) launchStudio(workspace, options) else runCli(workspace, options)
    }
    result.exceptionOrNull()?.let {
        System.err.println(it.message ?: it.toString())
        if (args.contains("--trace")) it.printStackTrace()
        exitProcess(1)
    }
}

private fun reportRoot(path: Path) = path.resolve("settings.gradle.kts").toFile().isFile && path.resolve("editions").isDirectory()

private fun findReports(): Path? {
    val current = Path.of(".").toAbsolutePath().normalize()
    val launcher = Path.of(StudioArgs::class.java.protectionDomain.codeSource.location.toURI())
    return sequenceOf(current, launcher).flatMap { origin -> generateSequence(origin) { it.parent } }
        .firstOrNull(::reportRoot)
}

internal class StudioArgs(args: Array<String>) {
    private val flags = setOf("offline", "trace", "confirm")
    private val options = linkedMapOf<String, String>()
    val words = buildList {
        val iterator = args.iterator()
        while (iterator.hasNext()) {
            val next = iterator.next()
            if (next.startsWith("--")) {
                val key = next.substringAfter("--")
                check(key !in options) { "重复参数：$next" }
                options[key] = if (key in flags) "true" else {
                    require(iterator.hasNext()) { "$next 缺少参数值。" }
                    iterator.next()
                }
            } else add(next)
        }
    }
    val command: String get() = words.firstOrNull().orEmpty()
    operator fun get(key: String) = options[key]
    fun required(key: String): String = requireNotNull(get(key)) { "缺少 --$key。" }
    fun path(key: String): Path? = get(key)?.let { Path.of(it).toAbsolutePath() }
}
