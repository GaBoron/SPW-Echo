package dev.gaboron.echo

import dev.gaboron.echo.reportapi.ReportInput
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId

internal fun localHistory(edition: ReportEdition, history: Path, zone: ZoneId?): ReportInput {
    val source = history.toAbsolutePath().normalize()
    val directory = Files.isDirectory(source)
    val selectedRoot = if (directory) source else source.parent
    val historyRoot = if (selectedRoot.fileName?.toString() == "legacy") selectedRoot.parent else selectedRoot
    val dataRoot = historyRoot.parent
    val root = if (historyRoot.fileName?.toString() == "history" && dataRoot != null &&
        Files.isRegularFile(dataRoot.resolve("calendar-zone"))) dataRoot else selectedRoot
    val store = WeekStore(root, zone ?: ZoneId.systemDefault())
    val files = if (directory) {
        store.committedFiles().also { require(it.isNotEmpty()) { "目录中没有 Echo 周记录：$history" } }
    } else {
        require(Files.isRegularFile(source)) { "找不到 Echo 周记录：$history" }
        require(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}\\.echo").matches(source.fileName.toString())) {
            "周记录应保留 YYYY-MM-DD.echo 文件名：$history"
        }
        listOf(WeekStore.CommittedFile(source, Files.size(source)))
    }
    val report = ListeningReport(
        edition.id(), edition.start(), edition.end(), zone ?: store.calendarZone, Instant.now(),
        0, 0, 0, 0, 0, 0, CoverTier.NONE, null
    )
    return ReportHistory.capture(files, root).input(report, root)
}
