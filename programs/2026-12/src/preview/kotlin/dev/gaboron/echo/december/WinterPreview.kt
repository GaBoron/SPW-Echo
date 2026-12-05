package dev.gaboron.echo.december

import dev.gaboron.echo.previewapi.PageVariant
import dev.gaboron.echo.previewapi.PreviewData
import dev.gaboron.echo.previewapi.ReportPreview
import dev.gaboron.echo.reportapi.ReportArtwork
import dev.gaboron.echo.reportapi.ReportEvent
import dev.gaboron.echo.reportapi.ReportInput
import java.awt.Color
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class WinterPreview : ReportPreview {
    override fun titles() = listOf("听了多久", "三十一日", "心头好", "余音", "同行者", "拾得", "朝暮之间", "冬日留声")

    override fun typical(period: ReportInput) = PreviewData(listening(period), artwork())

    override fun variants(period: ReportInput, typical: PreviewData, result: ByteArray): List<PageVariant> {
        val stats = WinterListening.decode(result)
        return listOf(
            PageVariant("十二月未听歌", (1..7).toSet(), PreviewData()),
            PageVariant("只听一首", setOf(2, 3, 4, 5, 6), PreviewData(listening(period, sparse = true), typical.artwork)),
            PageVariant("长标题与合作艺人", setOf(3, 4, 5, 6), PreviewData(listening(period, long = true), typical.artwork)),
            PageVariant("只有部分图片", setOf(4, 5), typical.copy(artwork = artwork(partial = true))),
            PageVariant("完全没有图片", setOf(3, 4, 5), typical.copy(artwork = ReportArtwork.NONE)),
            PageVariant("记录缺少署名与专辑", setOf(3, 4, 6), typical.copy(
                events = typical.events.filterNot { it.type() == "track.snapshot" })),
            PageVariant("时长并列", setOf(4, 5), typical.copy(result = stats.copy(
                songs = stats.songs.map { it.copy(millis = 180_000) },
                artists = stats.artists.map { it.copy(millis = 180_000) }
            ).encode())),
            PageVariant("长时间收听", setOf(1, 2, 6), typical.copy(result = stats.copy(
                days = stats.days.map { it * 9 }, hours = stats.hours.map { it * 9 },
                songCount = 2_815, artistCount = 517, albumCount = 960
            ).encode()))
        ) + listOf("深夜" to 2, "晨间" to 8, "正午" to 13, "黄昏" to 18, "入夜" to 22).map { (name, hour) ->
            val distribution = List(24) { if (it == hour) stats.totalMillis else 0 }
            PageVariant(name, setOf(7), typical.copy(result = stats.copy(hours = distribution).encode()))
        }
    }
}

private val recordings = listOf(
    "候车室" to "陈舟", "长路" to "远岸", "雨中来信" to "林见", "旧日风声" to "青木",
    "漫游" to "晚沙", "沿海公路" to "远岸", "静默" to "青木"
)

private fun listening(period: ReportInput, sparse: Boolean = false, long: Boolean = false): List<ReportEvent> = buildList {
    val zone = period.calendarZone()
    val days = if (sparse) listOf(0) else (0..30).filter { it % 4 != 2 && it !in 23..25 }
    val origin = period.start().atStartOfDay(zone).toInstant().toEpochMilli()
    for (day in days) {
        repeat(if (sparse) 1 else 3 + day % 11) { slot ->
            val track = if (sparse) 0 else (slot + day * 3) % recordings.size
            val (title, artist) = recordings[track]
            val id = "studio-$track"
            val start = period.start().plusDays(day.toLong()).atTime(6 + (day + slot) % 17, slot % 6 * 8).atZone(zone)
            val utc = start.toInstant().toEpochMilli()
            val play = "$day-$slot"
            val duration = 120_000L + track * 30_000L
            val credit = if (long) "$artist/遠い夜のアンサンブル/Mariana do Horizonte" else artist
            val song = if (long) "$title — A Letter Across the Northern Horizon · 夜の手紙 · 편지" else title
            add(ReportEvent(utc, (utc - origin) * 1_000_000L, zone.id, start.offset.totalSeconds, "preview", size + 1L,
                "track.snapshot", "echo", play, id, null,
                mapOf("title" to song, "artistsRaw" to credit, "album" to "唱片 ${track / 2 + 1}"), null, null))
            val end = utc + duration
            add(ReportEvent(end, (end - origin) * 1_000_000L, zone.id, start.offset.totalSeconds, "preview", size + 1L,
                "play.interval", "echo", play, id, null, mapOf("elapsedMs" to duration.toString()), utc, null))
        }
    }
}

private fun artwork(partial: Boolean = false) = object : ReportArtwork {
    private val cache = mutableMapOf<String, ReportArtwork.Picture>()

    override fun trackCover(resource: String) = picture(resource, false)
    override fun artistPortrait(artist: ReportArtwork.Artist) = picture(artist.name(), true)

    private fun picture(name: String, portrait: Boolean): ReportArtwork.Picture? {
        if (partial && name.hashCode() % 2 == 0) return null
        return cache.getOrPut(name) {
            val bitmap = BufferedImage(150, 150, BufferedImage.TYPE_INT_RGB)
            val ink = bitmap.createGraphics()
            try {
                ink.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                val hue = (name.hashCode().toUInt() % 360u).toFloat() / 360
                ink.paint = GradientPaint(0f, 0f, Color.getHSBColor(hue, .30f, .82f),
                    150f, 150f, Color.getHSBColor((hue + .14f) % 1, .38f, .50f))
                ink.fillRect(0, 0, 150, 150)
                ink.color = Color(33, 39, 46, 145)
                if (portrait) {
                    ink.fillOval(50, 30, 50, 55)
                    ink.fillOval(24, 90, 103, 95)
                } else {
                    ink.fillOval(24, 24, 102, 102)
                    ink.color = Color(238, 229, 192, 145)
                    ink.fillOval(65, 65, 20, 20)
                }
            } finally {
                ink.dispose()
            }
            val bytes = ByteArrayOutputStream().apply { ImageIO.write(bitmap, "jpg", this) }.toByteArray()
            ReportArtwork.Picture(bytes, "", "", "", "")
        }
    }
}
