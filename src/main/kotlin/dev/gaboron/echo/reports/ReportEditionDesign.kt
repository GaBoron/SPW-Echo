package dev.gaboron.echo.reports

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import dev.gaboron.echo.ListeningReport
import java.io.IOException
import java.util.Properties

internal typealias ReportPage = @Composable BoxScope.() -> Unit

/** Implemented by an edition that supplies pages after its cover. */
internal interface ReportEditionPages {
    fun pages(report: ListeningReport): List<ReportPage>
}

internal class ReportEditionDesign(path: String, title: String, private val content: ReportEditionPages?) {
    private val artwork = ReportCoverImage(path, title)
    val cover: ReportPage = { artwork.Draw() }

    fun pages(report: ListeningReport): List<ReportPage> = listOf(cover) + content?.pages(report).orEmpty()
}

internal object BundledReportDesigns {
    private val logger = System.getLogger(BundledReportDesigns::class.java.name)
    private val periodId = Regex("[0-9]{4}(-(0[1-9]|1[0-2]))?")
    private val designs = HashMap<String, ReportEditionDesign?>()

    @Synchronized
    fun find(period: String): ReportEditionDesign? {
        if (!periodId.matches(period)) return null
        if (period !in designs) designs[period] = read(period)
        return designs[period]
    }

    private fun read(period: String): ReportEditionDesign? {
        val folder = if (period.length == 4) "year/$period" else "month/$period"
        val metadata = Properties()
        try {
            val stream = BundledReportDesigns::class.java.getResourceAsStream("editions/$folder/edition.properties")
                ?: return null
            stream.bufferedReader(Charsets.UTF_8).use(metadata::load)
            if (metadata.getProperty("schema") != "1") {
                logger.log(System.Logger.Level.WARNING, "Unsupported report design schema for $period")
                return null
            }
        } catch (failure: IOException) {
            logger.log(System.Logger.Level.WARNING, "Could not read report design for $period", failure)
            return null
        } catch (failure: IllegalArgumentException) {
            logger.log(System.Logger.Level.WARNING, "Invalid report design for $period", failure)
            return null
        }
        val caption = metadata.getProperty("cover.title", period)
        val renderer = metadata.getProperty("pages.renderer")?.trim()?.takeIf { it.isNotEmpty() }
        return ReportEditionDesign(folder, caption, renderer?.let { loadPages(it, period) })
    }

    private fun loadPages(name: String, period: String): ReportEditionPages? {
        val owner = ReportEditionPages::class.java.classLoader
        return try {
            val type = Class.forName(name, false, owner)
            require(type.classLoader === owner) { "Report pages must be bundled with Echo" }
            type.asSubclass(ReportEditionPages::class.java).getConstructor().newInstance()
        } catch (failure: ReflectiveOperationException) {
            logger.log(System.Logger.Level.WARNING, "Could not load pages for $period", failure)
            null
        } catch (failure: IllegalArgumentException) {
            logger.log(System.Logger.Level.WARNING, "Invalid pages renderer for $period", failure)
            null
        } catch (failure: ClassCastException) {
            logger.log(System.Logger.Level.WARNING, "Invalid pages renderer for $period", failure)
            null
        } catch (failure: LinkageError) {
            logger.log(System.Logger.Level.WARNING, "Could not link pages for $period", failure)
            null
        }
    }
}
