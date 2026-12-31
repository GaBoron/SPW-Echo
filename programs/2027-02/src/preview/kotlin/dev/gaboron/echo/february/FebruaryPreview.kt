package dev.gaboron.echo.february

import dev.gaboron.echo.previewapi.PageVariant
import dev.gaboron.echo.previewapi.PreviewData
import dev.gaboron.echo.previewapi.ReportPreview
import dev.gaboron.echo.reportapi.ReportEvent
import dev.gaboron.echo.reportapi.ReportInput

class FebruaryPreview : ReportPreview {
    override fun titles() = listOf("二月回响", "听歌日历", "昼夜之声", "一路相伴", "新春第一首", "心头曲", "常听的声音", "元宵灯火")

    override fun typical(period: ReportInput) = sample(period, false)

    override fun variants(period: ReportInput, typical: PreviewData, result: ByteArray) = listOf(
        PageVariant("空白月份", (1..8).toSet(), PreviewData()),
        PageVariant("跨夜与长曲名", (1..8).toSet(), sample(period, true)),
        PageVariant("单一艺人", setOf(7), PreviewData(events = typical.events.take(3)))
    )

    private fun sample(period: ReportInput, overnight: Boolean): PreviewData {
        val events = mutableListOf<ReportEvent>()
        fun listen(day: Int, hour: Int, minute: Int, minutes: Int, title: String, artist: String) {
            val at = period.start().withDayOfMonth(day).atTime(hour, minute)
                .atZone(period.calendarZone()).toInstant().toEpochMilli()
            val play = "play-${events.size}"
            fun add(type: String, time: Long, data: Map<String, String>, start: Long? = null) {
                events += ReportEvent(time, 0, period.calendarZone().id, 0, "demo", events.size.toLong(),
                    type, "preview", play, title, null, data, start, null)
            }
            add("track.snapshot", at, mapOf("title" to title, "performingArtists" to artist))
            add("play.open", at, emptyMap())
            add("play.interval", at + minutes * 60000L, mapOf("elapsedMs" to (minutes * 60000L).toString()), at)
        }
        if (overnight) {
            listen(5, 23, 58, 4, "除夕", "小舟")
            listen(6, 0, 3, 6, "沿着春天的河岸一直走到第一缕晨光落在窗前", "江南室内乐团与少年合唱团联合演奏")
        } else {
            listen(6, 0, 8, 4, "春风吻上我的脸", "姚莉")
            val minutes = listOf(36, 21, 0, 43, 90, 20, 60, 0, 48, 72, 32, 0, 10, 54,
                98, 66, 55, 45, 12, 87, 0, 12, 45, 77, 85, 40, 105, 90)
            minutes.forEachIndexed { index, length ->
                if (length == 0) return@forEachIndexed
                val hour = listOf(7, 12, 16, 20, 21, 22, 10)[index % 7]
                listen(index + 1, hour, 0, 5, "如愿", "王菲")
                val artist = listOf("陈奕迅", "王菲", "孙燕姿", "陈奕迅", "周杰伦")[index % 5]
                listen(index + 1, hour, 5, length - 5, "曲目 $index", artist)
            }
        }
        return PreviewData(events = events)
    }
}
