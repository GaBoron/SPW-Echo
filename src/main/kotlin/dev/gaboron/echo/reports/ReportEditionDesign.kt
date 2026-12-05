@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.reports

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import dev.gaboron.echo.ListeningReport
import dev.gaboron.echo.ReportAssets
import dev.gaboron.echo.reportapi.ReportCoverMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal typealias ReportPage = @Composable BoxScope.() -> Unit
internal typealias CoverFace = @Composable BoxScope.(playMotion: Boolean) -> Unit

/** Adapts downloaded page data to the existing Compose page slots. */
internal class ReportEditionDesign(private val assets: ReportAssets, readMotion: suspend () -> ReportCoverMotion?) {
    private val artwork = ReportCoverImage(assets, readMotion)
    val cover: CoverFace = { playMotion -> artwork.Draw(playMotion) }

    fun pages(report: ListeningReport): List<ReportPage> = assets.pages().map { page ->
        val title = renderText(page.title(), report)
        val text = renderText(page.text(), report)
        val content: ReportPage = { Page(assets, page.image(), title, text) }
        content
    }

    private fun renderText(text: String, report: ListeningReport): String = text
        .replace("{period}", report.id())
        .replace("{listeningMinutes}", (report.listeningMs() / 60_000).toString())
        .replace("{activeDays}", report.activeDays().toString())
        .replace("{tracksHeard}", report.tracksHeard().toString())
        .replace("{playsStarted}", report.playsStarted().toString())
}

@Composable
private fun BoxScope.Page(assets: ReportAssets, imageName: String, title: String, text: String) {
    if (imageName.isNotEmpty()) {
        val image by produceState<ImageBitmap?>(null, assets, imageName) {
            value = withContext(Dispatchers.IO) { loadArtwork { assets.image(imageName) } }
        }
        image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
    if (title.isNotBlank() || text.isNotBlank()) {
        Column(
            Modifier.align(Alignment.Center).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (title.isNotBlank()) Text(title, style = SaltTheme.textStyles.largeTitle)
            if (text.isNotBlank()) Text(text)
        }
    }
}
