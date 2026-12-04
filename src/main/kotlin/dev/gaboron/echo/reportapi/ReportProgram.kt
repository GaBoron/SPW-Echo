package dev.gaboron.echo.reportapi

import androidx.compose.runtime.Composable
import java.io.IOException

/** Register one public, no-argument implementation in META-INF/services. */
interface ReportProgram {
    /** Calculates an edition-specific result to be saved permanently by Echo. */
    @Throws(IOException::class)
    fun calculate(input: ReportInput): ByteArray

    /** Creates body pages in reading order from the saved result, on a background thread. */
    fun pages(result: ByteArray): List<ReportPage>
}

fun interface ReportPage {
    @Composable
    fun Content()
}
