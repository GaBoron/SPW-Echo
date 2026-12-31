package dev.gaboron.echo.february

import dev.gaboron.echo.reportapi.ReportEvent
import dev.gaboron.echo.reportapi.ReportInput
import dev.gaboron.echo.reportapi.ReportProgram
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.function.Consumer
import kotlin.math.roundToLong

internal data class Song(val title: String, val artist: String, val detail: String)

internal data class Artist(val name: String, val millis: Long, val songs: Int)
internal data class Month(
    val days: LongArray,
    val first: Song?,
    val longest: Song?,
    val hours: LongArray,
    val songs: Int?,
    val artists: List<Artist>,
    val firstDays: Int,
    val longestDays: Int,
)

class FebruaryReport : ReportProgram {
    override fun calculate(input: ReportInput): ByteArray {
        val zone = input.calendarZone()
        val from = input.start().atStartOfDay(zone).toInstant().toEpochMilli()
        val until = input.end().atStartOfDay(zone).toInstant().toEpochMilli()
        val newYear = input.start().withDayOfMonth(6).atStartOfDay(zone).toInstant().toEpochMilli()
        val days = LongArray(28)
        val hours = LongArray(24)
        val trackDays = mutableMapOf<String, Int>()
        val totals = mutableMapOf<String, Long>()
        val tags = mutableMapOf<String, MutableMap<String, Pair<Long, String>>>()
        val starts = mutableMapOf<Pair<String, String>, Long>()
        val heard = mutableSetOf<Pair<String, String>>()
        val intervals = mutableSetOf<String>()
        val collect = Consumer<ReportEvent> { e ->
            val id = e.resource()
            val play = e.play()
            val at = e.utcMillis()
            when (e.type()) {
                "track.snapshot" -> if (id != null && at < until) {
                    val fields = tags.getOrPut(id) { mutableMapOf() }
                    for (key in listOf("title", "performingArtists", "artistsRaw")) {
                        val text = e.data()[key]?.trim()?.take(500) ?: continue
                        if (text.isNotBlank() && at >= (fields[key]?.first ?: Long.MIN_VALUE)) {
                            fields[key] = at to text
                        }
                    }
                }
                "play.open" -> if (id != null && play != null && at in newYear until until) {
                    starts.merge(play to id, at, ::minOf)
                }
                "play.interval" -> {
                    val begin = e.intervalStart() ?: return@Consumer
                    if (begin >= until || at < from || !intervals.add(e.id())) return@Consumer
                    e.creditFebruary(begin, from, until, zone) { day, hour, duration ->
                        hours[hour] += duration
                        days[day] += duration
                        if (id != null) {
                            trackDays[id] = (trackDays[id] ?: 0) or (1 shl day)
                            totals.merge(id, duration, Long::plus)
                            if (play != null && day >= 5) heard.add(play to id)
                        }
                    }
                }
            }
        }
        if (ReportInput::class.java.methods.any { it.name == "readStatisticsEvents" }) {
            input.readStatisticsEvents(collect) {}
        } else input.readEvents(collect) {}

        val first = starts.entries.filter { it.key in heard }
            .minWithOrNull(compareBy({ it.value }, { it.key.first }, { it.key.second }))
        val longest = totals.entries.minWithOrNull(
            compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key }
        )
        fun credits(id: String): List<String> {
            val fields = tags[id].orEmpty()
            val credit = fields["performingArtists"] ?: fields["artistsRaw"] ?: return emptyList()
            return credit.second.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        }
        val artistTotals = mutableMapOf<String, Artist>()
        for ((id, ms) in totals) {
            for (name in credits(id)) {
                val prior = artistTotals[name] ?: Artist(name, 0, 0)
                artistTotals[name] = Artist(name, prior.millis + ms, prior.songs + 1)
            }
        }
        val leaders = artistTotals.values.sortedWith(compareByDescending<Artist> { it.millis }.thenBy { it.name }).take(3)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            fun song(id: String?, detail: String) {
                out.writeBoolean(id != null)
                if (id == null) return
                val fields = tags[id].orEmpty()
                out.writeUTF(fields["title"]?.second ?: "未命名曲目")
                out.writeUTF(credits(id).joinToString("、").ifBlank { "未知艺人" })
                out.writeUTF(detail)
            }
            out.writeInt(2)
            days.forEach(out::writeLong)
            val format = DateTimeFormatter.ofPattern("M 月 d 日   HH:mm", Locale.ROOT)
            song(first?.key?.second, first?.let { Instant.ofEpochMilli(it.value).atZone(zone).format(format) }.orEmpty())
            song(longest?.key, durationText(longest?.value ?: 0L))
            hours.forEach(out::writeLong)
            out.writeInt(totals.size)
            out.writeInt(leaders.size)
            for (artist in leaders) {
                out.writeUTF(artist.name)
                out.writeLong(artist.millis)
                out.writeInt(artist.songs)
            }
            out.writeInt((trackDays[first?.key?.second] ?: 0).countOneBits())
            out.writeInt((trackDays[longest?.key] ?: 0).countOneBits())
        }
        return bytes.toByteArray()
    }

    override fun pages(result: ByteArray) = DataInputStream(result.inputStream()).use { input ->
        fun song() = if (input.readBoolean()) Song(input.readUTF(), input.readUTF(), input.readUTF()) else null
        val version = input.readInt()
        require(version in 1..2)
        val days = LongArray(28) { input.readLong() }
        val first = song()
        val longest = song()
        if (version == 1) {
            februaryPages(Month(days, first, longest, LongArray(24), null, emptyList(), 0, 0))
        } else {
            val hours = LongArray(24) { input.readLong() }
            val songs = input.readInt()
            val artists = List(input.readInt().also { require(it in 0..3) }) {
                Artist(input.readUTF(), input.readLong(), input.readInt())
            }
            februaryPages(Month(days, first, longest, hours, songs, artists, input.readInt(), input.readInt()))
        }
    }
}

internal fun durationText(ms: Long): String = when {
    ms >= 3_600_000 && ms / 60_000 % 60 == 0L -> "${ms / 3_600_000} 小时"
    ms >= 3_600_000 -> "${ms / 3_600_000} 小时 ${ms / 60_000 % 60} 分"
    ms >= 60_000 -> "${ms / 60_000} 分钟"
    ms in 1..999 -> "不足 1 秒"
    else -> "${ms / 1000} 秒"
}

private fun ReportEvent.creditFebruary(begin: Long, from: Long, until: Long, zone: ZoneId, add: (Int, Int, Long) -> Unit) {
    fun creditSpan(lo: Long, hi: Long, duration: Long) {
        if (duration <= 0 || hi < lo) return
        if (lo == hi && lo in from until until) {
            val local = Instant.ofEpochMilli(lo).atZone(zone)
            add(local.dayOfMonth - 1, local.hour, duration)
            return
        }
        var cursor = maxOf(lo, from)
        while (cursor < minOf(hi, until)) {
            val local = Instant.ofEpochMilli(cursor).atZone(zone)
            val end = minOf(hi, until, local.truncatedTo(java.time.temporal.ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli())
            if (end <= cursor) break
            fun projected(t: Long) = (duration * ((t - lo).toDouble() / (hi - lo))).roundToLong()
            val delta = projected(end) - projected(cursor)
            if (delta > 0) add(local.dayOfMonth - 1, local.hour, delta)
            cursor = end
        }
    }
    val samples = data()["sampleDeltasMs"]
    if (samples.isNullOrBlank()) {
        creditSpan(begin, utcMillis(), data()["elapsedMs"]?.toLongOrNull() ?: 0)
    } else {
        var current = begin
        for (step in samples.split(';')) {
            val values = step.split(',')
            val elapsed = values.getOrNull(0)?.toLongOrNull() ?: break
            val correction = values.getOrNull(2)?.toLongOrNull() ?: break
            val next = try {
                Math.addExact(Math.addExact(current, elapsed), correction)
            } catch (_: ArithmeticException) {
                break
            }
            creditSpan(current, next, elapsed)
            current = next
        }
    }
}
