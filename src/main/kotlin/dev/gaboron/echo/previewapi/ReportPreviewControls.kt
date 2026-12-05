package dev.gaboron.echo.previewapi

import java.math.BigDecimal

/** Optional service in the local preview JAR. The page index is zero-based. */
fun interface ReportPreviewControls {
    fun numbers(pageIndex: Int, result: ByteArray): List<PreviewNumber>
}

/** Converts one numeric edit back to the edition's own result format. */
data class PreviewNumber(
    val label: String,
    val value: BigDecimal,
    val unit: String,
    val update: (BigDecimal) -> ByteArray
)
