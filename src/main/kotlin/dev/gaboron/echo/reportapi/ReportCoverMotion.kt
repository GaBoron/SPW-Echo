package dev.gaboron.echo.reportapi

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Register one public, no-argument implementation in the edition's cover JAR. */
interface ReportCoverMotion {
    /** Provides a drawing modifier for the static cover while its dynamic face is playing. */
    @Composable
    fun Overlay(): Modifier
}
