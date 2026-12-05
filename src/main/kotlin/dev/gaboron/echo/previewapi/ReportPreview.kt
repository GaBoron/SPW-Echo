package dev.gaboron.echo.previewapi

import dev.gaboron.echo.reportapi.ReportArtwork
import dev.gaboron.echo.reportapi.ReportEvent
import dev.gaboron.echo.reportapi.ReportInput

/** Optional service loaded only by Studio. Body page numbers start at one. */
interface ReportPreview {
    fun typical(period: ReportInput): PreviewData
    fun titles(): List<String> = emptyList()
    fun variants(period: ReportInput, typical: PreviewData, result: ByteArray): List<PageVariant> = emptyList()
}

data class PreviewData(
    val events: List<ReportEvent> = emptyList(),
    val artwork: ReportArtwork = ReportArtwork.NONE,
    val result: ByteArray? = null
)

data class PageVariant(val title: String, val pages: Set<Int>, val data: PreviewData)
