package dev.gaboron.echo

import dev.gaboron.echo.reportapi.ReportDamage
import dev.gaboron.echo.reportapi.ReportEvent
import dev.gaboron.echo.reportapi.ReportInput
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.util.function.Consumer

internal sealed interface PreviewSource {
    val label: String

    data class Local(val path: Path, override val label: String) : PreviewSource

    enum class Sample(override val label: String, val days: List<Long>, val tracks: Int) : PreviewSource {
        Typical("模拟 · 典型记录", listOf(-1, 0, 1, 2, 4, 5, 6, 9, 11, 12, 14, 15, 16, 19, 20, 21, 22, 24, 27, 29, 30), 7),
        Sparse("模拟 · 单次播放", listOf(0), 1),
        Empty("模拟 · 空记录", emptyList(), 0)
    }
}

internal fun previewSources(history: Path?, cases: Path?): List<PreviewSource> = buildList {
    history?.let { add(PreviewSource.Local(it, "本地 · ${it.fileName}")) }
    addAll(PreviewSource.Sample.entries)
    if (cases != null) {
        require(Files.isDirectory(cases)) { "找不到场景目录：$cases" }
        Files.list(cases).use { paths ->
            paths.filter { Files.isDirectory(it) }.sorted().forEach { path ->
                add(PreviewSource.Local(path, "场景 · ${path.fileName}"))
            }
        }
    }
}

internal fun previewInput(edition: ReportEdition, source: PreviewSource, zoneId: String?): ReportInput {
    val zone = zoneId?.let(ZoneId::of)
    return when (source) {
        is PreviewSource.Sample -> SampleHistory(edition, zone ?: ZoneId.systemDefault(), source)
        is PreviewSource.Local -> localHistory(edition, source.path, zone)
    }
}

private fun localHistory(edition: ReportEdition, history: Path, zone: ZoneId?): ReportInput {
    val directory = Files.isDirectory(history)
    val root = if (directory) history else history.parent
    val store = WeekStore(root, zone ?: ZoneId.systemDefault())
    val files = if (directory) {
        store.committedFiles().also { require(it.isNotEmpty()) { "目录中没有 Echo 周记录：$history" } }
    } else {
        require(Files.isRegularFile(history)) { "找不到 Echo 周记录：$history" }
        require(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}\\.echo").matches(history.fileName.toString())) {
            "周记录应保留 YYYY-MM-DD.echo 文件名：$history"
        }
        listOf(WeekStore.CommittedFile(history, Files.size(history)))
    }
    val report = ListeningReport(
        edition.id(), edition.start(), edition.end(), zone ?: store.calendarZone, Instant.now(),
        0, 0, 0, 0, 0, 0, CoverTier.NONE, null
    )
    return ReportHistory.capture(files).input(report, root)
}

private class SampleHistory(
    private val edition: ReportEdition,
    private val zone: ZoneId,
    private val sample: PreviewSource.Sample
) : ReportInput {
    override fun id() = edition.id()
    override fun start() = edition.start()
    override fun end() = edition.end()
    override fun calendarZone() = zone

    override fun readEvents(events: Consumer<ReportEvent>, damage: Consumer<ReportDamage>) {
        var sequence = 0L
        val origin = start().minusDays(1).atStartOfDay(zone).toInstant()
        val tracks = listOf("潮汐线" to "白帆", "晚班电车" to "玻璃街", "空房间" to "南窗",
            "沿着河走" to "望川", "灯影" to "留白乐队", "微亮" to "白帆", "来时的路" to "南窗").take(sample.tracks)
        for (day in sample.days) {
            val playCount = if (sample == PreviewSource.Sample.Typical) 3 + Math.floorMod(day * 7 + 5, 24) else 1
            repeat(playCount) { slot ->
                val track = (slot % 4 + slot / 4 + Math.floorMod(day, 7)) % tracks.size
                val (title, artist) = tracks[track]
                val hour = (if (day % 3L == 0L) 8 else 18) + slot % 5
                val moment = start().plusDays(day).atTime(hour, slot / 5 * 7).atZone(zone).toInstant()
                val resource = "spw:preview-$track"
                val play = "preview-$day-$slot"
                val duration = 120_000L + track * 30_000

                fun emit(type: String, time: Instant, data: Map<String, String> = emptyMap(), from: Long? = null) {
                    events.accept(ReportEvent(
                        time.toEpochMilli(), (time.toEpochMilli() - origin.toEpochMilli()) * 1_000_000,
                        zone.id, zone.rules.getOffset(time).totalSeconds, "preview", ++sequence,
                        type, "echo", play, resource, null, data, from, null
                    ))
                }

                emit("track.snapshot", moment, mapOf(
                    "title" to title, "artistsRaw" to artist, "album" to "示例专辑 ${track % 4 + 1}", "durationMs" to "$duration"
                ))
                emit("play.open", moment)
                emit("play.interval", moment.plusMillis(duration), mapOf(
                    "elapsedMs" to "$duration", "fromPositionMs" to "0", "toPositionMs" to "$duration"
                ), moment.toEpochMilli())
                emit("play.close", moment.plusMillis(duration), mapOf("reason" to "state_Ended"))
            }
        }
    }
}
