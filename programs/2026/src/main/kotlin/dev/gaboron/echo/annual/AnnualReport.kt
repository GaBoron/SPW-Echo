package dev.gaboron.echo.annual

import dev.gaboron.echo.reportapi.*
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.function.Consumer
import kotlin.math.roundToLong

class AnnualReport : ReportArtworkProgram {
    override fun calculate(input: ReportInput): ByteArray {
        val year = ListeningYear(input)
        val collect = Consumer<ReportEvent>(year::accept)
        // Earlier Echo SDKs expose only the raw history.
        if (ReportInput::class.java.methods.any { it.name == "readStatisticsEvents" }) {
            input.readStatisticsEvents(collect) { year.damaged = true }
        } else input.readEvents(collect) { year.damaged = true }
        return encode(year.story())
    }

    fun encode(sheets: List<Sheet>): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            out.writeInt(2)
            out.writeInt(sheets.size)
            for (sheet in sheets) {
                out.writeUTF(sheet.section)
                out.writeUTF(sheet.number)
                out.writeUTF(sheet.unit)
                out.writeUTF(sheet.headline)
                out.writeUTF(sheet.note)
                out.writeInt(sheet.rows.size)
                sheet.rows.forEach(out::writeUTF)
                out.writeInt(sheet.bars.size)
                sheet.bars.forEach(out::writeLong)
                out.writeInt(sheet.art.size)
                for (ref in sheet.art) {
                    out.writeUTF(ref.artist)
                    out.writeUTF(ref.recording)
                    out.writeInt(ref.resources.size)
                    ref.resources.forEach(out::writeUTF)
                }
            }
        }
        return buffer.toByteArray()
    }

    fun decode(result: ByteArray) = DataInputStream(result.inputStream()).use { stream ->
        val schema = stream.readInt()
        require(schema in 1..2)
        fun size(limit: Int) = stream.readInt().also { require(it in 0..limit) }
        List(size(32)) {
            Sheet(stream.readUTF(), stream.readUTF(), stream.readUTF(), stream.readUTF(), stream.readUTF(),
                List(size(5)) { stream.readUTF() }, LongArray(size(366)) { stream.readLong() },
                if (schema == 1) emptyList() else List(size(5)) {
                    ArtRef(stream.readUTF(), stream.readUTF(), List(size(3)) { stream.readUTF() })
                })
        }.also { require(stream.available() == 0) }
    }

    override fun prepareArtwork(result: ByteArray, artwork: ReportArtwork) {
        val pictures = AnnualPictures(artwork)
        decode(result).forEach { sheet -> sheet.art.forEach { pictures.get(it) } }
    }

    override fun pages(result: ByteArray) = pages(result, ReportArtwork.NONE)

    override fun pages(result: ByteArray, artwork: ReportArtwork): List<ReportPage> {
        val pictures = AnnualPictures(artwork)
        return decode(result).mapIndexed { index, sheet ->
            val images = sheet.art.map(pictures::get)
            ReportPage { AnnualPage(index, sheet, images) }
        }
    }
}

class Sheet(
    val section: String, val number: String, val unit: String, val headline: String, val note: String,
    val rows: List<String> = emptyList(), val bars: LongArray = longArrayOf(),
    val art: List<ArtRef> = emptyList()
)

internal class TrackTime {
    var ms = 0L
    val months = LongArray(12)
    fun quarter(index: Int) = (index * 3..index * 3 + 2).sumOf { months[it] }
    val days = sortedSetOf<LocalDate>()
    val plays = mutableSetOf<String>()
}

internal class ListeningYear(input: ReportInput) {
    val zone = input.calendarZone()
    val start = input.start()
    private val from = start.atStartOfDay(zone).toInstant().toEpochMilli()
    private val until = input.end().atStartOfDay(zone).toInstant().toEpochMilli()
    val months = LongArray(12)
    val hours = LongArray(24)
    val weekdays = LongArray(7)
    val days = sortedMapOf<LocalDate, Long>()
    val tracks = sortedMapOf<String, TrackTime>()
    val plays = mutableSetOf<String>()
    private val tags = mutableMapOf<String, MutableMap<String, Pair<Long, String>>>()
    private val seen = mutableSetOf<String>()
    var first: Pair<Long, String?>? = null
    var last: Pair<Long, String?>? = null
    var hostMs = 0L
    var damaged = false

    fun field(id: String?, key: String) = tags[id]?.get(key)?.second

    fun accept(event: ReportEvent) {
        val id = event.resource()?.takeIf { it.isNotBlank() }
        val at = event.utcMillis()
        if (event.type() == "track.snapshot" && id != null && at < until) {
            val fields = tags.getOrPut(id) { mutableMapOf() }
            for (key in listOf("title", "album", "albumArtistsRaw", "artistsRaw", "performingArtists")) {
                val value = event.data()[key]?.trim()?.take(400) ?: continue
                if (value.isNotEmpty() && at >= (fields[key]?.first ?: Long.MIN_VALUE)) fields[key] = at to value
            }
            return
        }
        if (event.type() != "play.interval" || at < from || !seen.add(event.id())) return
        val begin = event.intervalStart() ?: return
        if (begin >= until) return
        val host = event.data()["precision"] == "host_total_at_start"
        fun credit(time: Long, ms: Long) {
            if (time !in from until until || ms <= 0) return
            val local = Instant.ofEpochMilli(time).atZone(zone)
            val day = local.toLocalDate()
            days.merge(day, ms, Long::plus)
            months[day.monthValue - 1] += ms
            hours[local.hour] += ms
            weekdays[day.dayOfWeek.value - 1] += ms
            if (host) hostMs += ms
            if (time < (first?.first ?: Long.MAX_VALUE)) first = time to id
            if (time > (last?.first ?: Long.MIN_VALUE)) last = time to id
            val play = event.play()
            if (play != null) plays.add(play)
            if (id != null) {
                val track = tracks.getOrPut(id, ::TrackTime)
                track.ms += ms
                track.months[day.monthValue - 1] += ms
                track.days.add(day)
                if (play != null) track.plays.add(play)
            }
        }
        fun span(lo: Long, hi: Long, ms: Long) {
            if (ms <= 0 || hi < lo) return
            if (lo == hi) return credit(lo, ms)
            var cursor = maxOf(lo, from)
            fun portion(t: Long) = (ms * ((t - lo).toDouble() / (hi - lo))).roundToLong()
            while (cursor < minOf(hi, until)) {
                val local = Instant.ofEpochMilli(cursor).atZone(zone)
                val hourEnd = local.truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli()
                val end = minOf(hi, until, hourEnd)
                if (end <= cursor) break
                credit(cursor, portion(end) - portion(cursor))
                cursor = end
            }
        }
        val samples = event.data()["sampleDeltasMs"]
        if (samples.isNullOrBlank()) {
            span(begin, at, event.data()["elapsedMs"]?.toLongOrNull() ?: return)
        } else {
            var cursor = begin
            for (sample in samples.split(';')) {
                val values = sample.split(',')
                val elapsed = values.getOrNull(0)?.toLongOrNull() ?: break
                val correction = values.getOrNull(2)?.toLongOrNull() ?: break
                val end = try {
                    Math.addExact(Math.addExact(cursor, elapsed), correction)
                } catch (_: ArithmeticException) {
                    break
                }
                span(cursor, end, elapsed)
                cursor = end
            }
        }
    }
}
