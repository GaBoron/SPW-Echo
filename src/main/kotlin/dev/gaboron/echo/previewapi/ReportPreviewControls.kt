package dev.gaboron.echo.previewapi

import androidx.compose.runtime.Composable
import dev.gaboron.echo.reportapi.ReportEvent
import java.math.BigDecimal

/** Optional service in the local preview JAR. The page index is zero-based. */
fun interface ReportPreviewControls {
    fun numbers(pageIndex: Int, result: ByteArray): List<PreviewNumber>

    /** A report-owned editable representation of its result. Studio stores the returned bytes unchanged. */
    fun editor(pageIndex: Int, result: ByteArray): PreviewResultEditor? = null

    /** Optional desktop controls. Keep editor() available for CLI access to the same data. */
    fun customEditor(pageIndex: Int, result: ByteArray): PreviewDesktopEditor? = null

    fun scenarios(): List<PreviewScenario> = emptyList()
}

fun interface PreviewDesktopEditor {
    @Composable
    fun Content(apply: (ByteArray) -> Unit)
}

data class PreviewResultEditor(
    val label: String,
    val json: String,
    val apply: (String) -> ByteArray
)

/** Scene suppliers run only in Studio. Page numbers are one-based and use the real program's ordering. */
data class PreviewScenario(
    val id: String,
    val label: String,
    val pages: List<Int>,
    val branches: List<String>,
    val sample: String = "typical",
    val seed: Long = 1,
    val events: List<ReportEvent>? = null,
    val pictureMode: String = "local",
    val editResult: ((ByteArray) -> ByteArray)? = null
)

/** Converts one numeric edit back to the edition's own result format. */
data class PreviewNumber(
    val label: String,
    val value: BigDecimal,
    val unit: String,
    val update: (BigDecimal) -> ByteArray
)
