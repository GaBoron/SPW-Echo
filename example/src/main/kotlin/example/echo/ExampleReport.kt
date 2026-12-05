package example.echo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.gaboron.echo.reportapi.ReportInput
import dev.gaboron.echo.reportapi.ReportPage
import dev.gaboron.echo.reportapi.ReportProgram
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class ExampleReport : ReportProgram {
    override fun calculate(input: ReportInput): ByteArray {
        val from = input.start().atStartOfDay(input.calendarZone()).toInstant().toEpochMilli()
        val until = input.end().atStartOfDay(input.calendarZone()).toInstant().toEpochMilli()
        val artistByTrack = mutableMapOf<String, String>()
        val timeByTrack = mutableMapOf<String?, Long>()
        input.readEvents({ event ->
            when (event.type()) {
                "track.snapshot" -> {
                    val artist = event.data()["artistsRaw"]
                    val track = event.resource()
                    if (!artist.isNullOrBlank() && track != null) artistByTrack[track] = artist
                }
                "play.interval" -> {
                    val start = event.intervalStart() ?: event.utcMillis()
                    val overlap = minOf(until, event.utcMillis()) - maxOf(from, start)
                    if (overlap > 0) timeByTrack.merge(event.resource(), overlap, Long::plus)
                }
            }
        }, { })
        val times = mutableMapOf<String, Long>()
        for ((track, duration) in timeByTrack) {
            times.merge(artistByTrack[track] ?: "未知艺人", duration, Long::plus)
        }
        return ExampleStats(timeByTrack.values.sum(), times).encode()
    }

    override fun pages(result: ByteArray): List<ReportPage> {
        val stats = ExampleStats.decode(result)
        val artists = stats.artistMs.entries.filter { it.value > 0 }.sortedByDescending { it.value }.take(5)
        return listOf(
            reportPage("本期听歌时长", listOf(if (stats.listeningMs > 0) duration(stats.listeningMs) else "本期还没有收听记录")),
            reportPage("艺人收听时长", artists.map { "${it.key}　${duration(it.value)}" }
                .ifEmpty { listOf("本期还没有艺人播放记录") })
        )
    }
}

private fun reportPage(title: String, lines: List<String>) = ReportPage {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
    ) {
        BasicText(title, style = TextStyle(color = Color(0xFFCC8855), fontSize = 24.sp))
        for (line in lines) BasicText(line, style = TextStyle(color = Color(0xFFCC8855), fontSize = 16.sp))
    }
}

private fun duration(millis: Long): String = "${millis / 60_000} 分 ${millis / 1_000 % 60} 秒"

data class ExampleStats(val listeningMs: Long, val artistMs: Map<String, Long>) {
    fun encode(): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeLong(listeningMs)
            out.writeInt(artistMs.size)
            for ((artist, time) in artistMs) {
                out.writeUTF(artist)
                out.writeLong(time)
            }
        }
        return bytes.toByteArray()
    }

    companion object {
        fun decode(result: ByteArray): ExampleStats = DataInputStream(ByteArrayInputStream(result)).use { input ->
            val listening = input.readLong()
            val artists = buildMap {
                repeat(input.readInt()) { put(input.readUTF(), input.readLong()) }
            }
            ExampleStats(listening, artists)
        }
    }
}
