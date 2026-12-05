package dev.gaboron.echo.reportapi

import androidx.compose.runtime.staticCompositionLocalOf

/** False when a report page must draw its settled appearance immediately. */
val LocalReportPageEntrance = staticCompositionLocalOf { true }
