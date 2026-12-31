package dev.gaboron.echo.annual

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import dev.gaboron.echo.reportapi.ReportArtwork
import org.jetbrains.skia.Image

data class ArtRef(
    val artist: String = "",
    val recording: String = "",
    val resources: List<String> = emptyList()
)

internal fun cover(id: String) = ArtRef(resources = listOf(id))

internal class AnnualPictures(private val artwork: ReportArtwork) {
    // Cache misses too, as a song can occur in multiple charts and narrative pages.
    private val cache = mutableMapOf<ArtRef, ImageBitmap?>()

    fun get(ref: ArtRef): ImageBitmap? {
        if (ref.resources.size > 1) return ref.resources.firstNotNullOfOrNull { get(cover(it)) }
        if (ref in cache) return cache[ref]
        if (Thread.currentThread().isInterrupted) return null
        val image = try {
            val picture = if (ref.artist.isNotBlank()) {
                artwork.artistPortrait(ReportArtwork.Artist(ref.artist, ref.recording, ""))
            } else ref.resources.firstOrNull()?.let(artwork::trackCover)
            picture?.let { Image.makeFromEncoded(it.bytes()).use { src -> src.toComposeImageBitmap() } }
        } catch (_: Exception) {
            null
        }
        cache[ref] = image
        return image
    }
}
