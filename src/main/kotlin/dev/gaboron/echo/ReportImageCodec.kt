@file:JvmName("ReportImageCodec")

package dev.gaboron.echo

import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

/** SPW may return embedded WebP, which the basic JDK image readers do not decode. */
internal fun standardImage(bytes: ByteArray?): ByteArray? {
    if (bytes == null || bytes.size !in 1..16 * 1024 * 1024) return null
    if (bytes.size < 12 || String(bytes, 8, 4, Charsets.US_ASCII) != "WEBP") return bytes
    return try {
        Image.makeFromEncoded(bytes).use { image ->
            if (image.width.toLong() * image.height > 12_000_000) return null
            image.encodeToData(EncodedImageFormat.JPEG, 88)?.use { it.bytes }
        }
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    }
}
