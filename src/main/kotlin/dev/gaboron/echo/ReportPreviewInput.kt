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
        Typical("模拟 · 典型记录", listOf(-1, 0, 1, 5, 6, 12), 3),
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
        val titles = listOf("潮汐线", "晚班电车", "空房间").take(sample.tracks)
        for (day in sample.days) {
            for ((track, title) in titles.withIndex()) {
                val moment = start().plusDays(day).atTime(9 + track * 4, 0).atZone(zone).toInstant()
                val resource = "spw:preview-$track"
                val play = "preview-$day-$track"
                val duration = 120_000L + track * 30_000

                fun emit(type: String, time: Instant, data: Map<String, String> = emptyMap(), from: Long? = null) {
                    events.accept(ReportEvent(
                        time.toEpochMilli(), (time.toEpochMilli() - origin.toEpochMilli()) * 1_000_000,
                        zone.id, zone.rules.getOffset(time).totalSeconds, "preview", ++sequence,
                        type, "echo", play, resource, null, data, from, null
                    ))
                }

                emit("track.snapshot", moment, mapOf(
                    "title" to title, "artistsRaw" to "模拟艺人 ${track + 1}", "durationMs" to "$duration"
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
