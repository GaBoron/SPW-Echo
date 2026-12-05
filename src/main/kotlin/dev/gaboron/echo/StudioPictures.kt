package dev.gaboron.echo

import dev.gaboron.echo.previewPictures
import dev.gaboron.echo.reportapi.ReportArtwork
import dev.gaboron.echo.reportapi.ReportArtwork.Artist
import dev.gaboron.echo.reportapi.ReportArtwork.Picture
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import javax.imageio.ImageIO
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

internal data class PictureKey(val key: String, val name: String)

internal class StudioPictures(private val scene: StudioScenario) : ReportArtwork {
    private val local = previewPictures(scene.pictureDirectory?.let(Path::of))
    val requests = linkedSetOf<PictureKey>()
    private val results = mutableMapOf<String, Picture?>()

    override fun trackCover(resource: String): Picture? =
        lookup(PictureKey("track:$resource", resource)) { local.trackCover(resource) }

    override fun artistPortrait(artist: Artist): Picture? =
        lookup(PictureKey("artist:${artist.musicBrainzId().ifBlank { artist.name() }}", artist.name())) {
            local.artistPortrait(artist)
        }

    private fun lookup(key: PictureKey, fallback: () -> Picture?): Picture? {
        requests.add(key)
        if (!results.containsKey(key.key)) {
            results[key.key] = when {
                scene.pictureMode == "none" -> null
                key.key in scene.pictures -> scene.pictures.getValue(key.key).takeIf(String::isNotEmpty)
                    ?.let { Picture(Base64.getDecoder().decode(it), "", "", "", "") }
                scene.pictureMode == "all" -> fallback() ?: samplePicture(key)
                scene.pictureMode == "partial" -> if (requests.size % 2 == 1) fallback() ?: samplePicture(key) else null
                else -> fallback()
            }
        }
        return results[key.key]
    }
}

internal fun pictureBytes(path: Path): String {
    require(Files.size(path) in 1..16L * 1024 * 1024) { "图片文件超出 16 MB。" }
    val bytes = Image.makeFromEncoded(Files.readAllBytes(path)).use { image ->
        require(image.width.toLong() * image.height <= 12_000_000) { "图片像素超出上限。" }
        checkNotNull(image.encodeToData(EncodedImageFormat.JPEG, 85)).use { it.bytes }
    }
    return Base64.getEncoder().encodeToString(bytes)
}

private fun samplePicture(key: PictureKey): Picture {
    val bitmap = BufferedImage(180, 180, BufferedImage.TYPE_INT_RGB)
    val g = bitmap.createGraphics()
    try {
        val hue = (key.key.hashCode().toUInt() % 360u).toFloat() / 360f
        g.color = Color.getHSBColor(hue, 0.28f, 0.73f)
        g.fillRect(0, 0, 180, 180)
        g.color = Color.getHSBColor((hue + 0.12f) % 1f, 0.36f, 0.40f)
        if (key.key.startsWith("artist:")) {
            g.fillOval(62, 40, 56, 56)
            g.fillOval(35, 103, 110, 113)
        } else {
            g.fillOval(26, 26, 128, 128)
            g.color = Color.getHSBColor(hue, 0.27f, 0.86f)
            g.fillOval(76, 76, 28, 28)
        }
    } finally {
        g.dispose()
    }
    val output = ByteArrayOutputStream()
    ImageIO.write(bitmap, "jpg", output)
    return Picture(output.toByteArray(), "", "", "", "")
}
