package dev.gaboron.echo

import dev.gaboron.echo.reportapi.ReportInput
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId

internal fun localHistory(edition: ReportEdition, history: Path, zone: ZoneId?): ReportInput {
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
