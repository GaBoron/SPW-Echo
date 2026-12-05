package dev.gaboron.echo.reportapi

/** Optional extension for editions that use personal artwork in their saved report. */
interface ReportArtworkProgram : ReportProgram {
    /** Saves the local pictures needed for this edition as it enters the collection. */
    fun prepareArtwork(result: ByteArray, artwork: ReportArtwork)

    /** Receives archived pictures and can resolve still-missing pictures when displayed. */
    fun pages(result: ByteArray, artwork: ReportArtwork): List<ReportPage>
}
