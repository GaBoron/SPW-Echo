package dev.gaboron.echo

import dev.gaboron.echo.reportapi.ReportArtwork
import dev.gaboron.echo.reportapi.ReportArtwork.Artist
import dev.gaboron.echo.reportapi.ReportArtwork.Picture
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

internal fun previewPictures(root: Path?): ReportArtwork = if (root == null) ReportArtwork.NONE else LocalPictures(root)

private class LocalPictures(private val root: Path) : ReportArtwork {
    override fun trackCover(resource: String): Picture? =
        picture("tracks", resource.takeIf { it.startsWith("spw:") }?.removePrefix("spw:").orEmpty())

    override fun artistPortrait(artist: Artist): Picture? =
        picture("artists", artist.musicBrainzId().ifBlank { artist.name() })

    private fun picture(folder: String, name: String): Picture? {
        if (name.length !in 1..160 || name == "." || name == ".." || name.any { it in "/\\:*?\"<>|" || it.isISOControl() }) return null
        val file = root.resolve(folder).resolve("$name.jpg")
        return try {
            Files.newInputStream(file).use { stream ->
                val bytes = stream.readNBytes(512 * 1024 + 1)
                if (bytes.size in 1..512 * 1024) Picture(bytes, "", "", "", "") else null
            }
        } catch (_: IOException) {
            null
        }
    }
}
