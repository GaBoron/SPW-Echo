package example.echo

import dev.gaboron.echo.previewapi.PreviewNumber
import dev.gaboron.echo.previewapi.ReportPreviewControls
import java.math.BigDecimal

class ExamplePreviewControls : ReportPreviewControls {
    override fun numbers(pageIndex: Int, result: ByteArray): List<PreviewNumber> {
        val stats = ExampleStats.decode(result)
        return when (pageIndex) {
            0 -> listOf(seconds("听歌时长", stats.listeningMs) { newTime ->
                stats.copy(listeningMs = newTime).encode()
            })
            1 -> artistControls(stats)
            else -> emptyList()
        }
    }

    private fun artistControls(stats: ExampleStats): List<PreviewNumber> {
        val artists = stats.artistMs.ifEmpty { mapOf("模拟艺人 1" to 0L, "模拟艺人 2" to 0L) }
        return artists.toSortedMap().map { (artist, time) ->
            seconds(artist, time) { newTime -> stats.copy(artistMs = artists + (artist to newTime)).encode() }
        }
    }

    private fun seconds(label: String, millis: Long, update: (Long) -> ByteArray): PreviewNumber =
        PreviewNumber(label, BigDecimal.valueOf(millis, 3), "秒") { seconds ->
            require(seconds.signum() >= 0) { "请输入非负时长。" }
            update(seconds.movePointRight(3).longValueExact())
        }
}
