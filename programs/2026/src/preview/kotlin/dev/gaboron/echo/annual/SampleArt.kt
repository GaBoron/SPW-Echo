package dev.gaboron.echo.annual

import dev.gaboron.echo.reportapi.ReportArtwork
import dev.gaboron.echo.reportapi.ReportArtwork.Picture
import java.awt.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** Generated Studio illustrations, deliberately different aspect ratios for crop checks. */
internal object SampleArt : ReportArtwork {
    override fun trackCover(resource: String) = illustration(resource, false)
    override fun artistPortrait(artist: ReportArtwork.Artist) = illustration(artist.name(), true)

    private fun illustration(id: String, portrait: Boolean): Picture {
        val tint = listOf(0x497878, 0xD96946, 0x594777, 0x224F75, 0xAE474D, 0x5D7746)
        val n = id.hashCode().mod(120)
        val base = Color(tint[n % tint.size])
        val canvas = BufferedImage(if (portrait) 320 else 380, if (portrait) 400 else 320, BufferedImage.TYPE_INT_RGB)
        val g = canvas.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.paint = GradientPaint(0f, 0f, base, 0f, 330f, Color(0xFFD399))
        g.fillRect(0, 0, 380, 400)
        g.color = Color(0xFFE6B8)
        if (portrait) {
            g.fillOval(82, 82, 156, 188)
            g.color = base.darker().darker()
            g.fillArc(58, 61, 191, 184, 24 + n / 3, 180)
            g.fillOval(44, 256, 232, 240)
            g.fillOval(124, 171, 9, 16)
            g.fillOval(188, 171, 9, 16)
            g.drawArc(142, 201, 36, 21, 190, 160)
        } else {
            g.fillOval(64 + n, 80 - n / 2, 125, 125)
            repeat(5) { i ->
                g.color = Color(base.red, base.green, base.blue, 80 + i * 34)
                g.fillOval(-150 + (n + i * 31) % 160, 120 + i * 36, 530, 240)
            }
            g.color = Color.WHITE
            g.font = Font(Font.SERIF, Font.BOLD, 38)
            g.drawString("Op. $n", 59, 281)
        }
        g.dispose()
        val out = ByteArrayOutputStream()
        ImageIO.write(canvas, "png", out)
        return Picture(out.toByteArray(), "", "", "", "")
    }
}
