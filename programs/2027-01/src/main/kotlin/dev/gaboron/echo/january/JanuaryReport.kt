package dev.gaboron.echo.january

import androidx.compose.ui.graphics.toComposeImageBitmap
import dev.gaboron.echo.reportapi.ReportArtwork
import dev.gaboron.echo.reportapi.ReportArtworkProgram
import dev.gaboron.echo.reportapi.ReportEvent
import dev.gaboron.echo.reportapi.ReportInput
import org.jetbrains.skia.Image
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.function.Consumer
import kotlin.math.roundToLong

class JanuaryReport : ReportArtworkProgram {
    override fun calculate(input: ReportInput): ByteArray = januaryListening(input).encode()

    override fun pages(result: ByteArray) = januaryPages(JanuaryListening.decode(result).data)

    override fun prepareArtwork(result: ByteArray, artwork: ReportArtwork) {
        JanuaryListening.decode(result).albumResources.firstNotNullOfOrNull(artwork::trackCover)
    }

    override fun pages(result: ByteArray, artwork: ReportArtwork): List<dev.gaboron.echo.reportapi.ReportPage> {
        val report = JanuaryListening.decode(result)
        val cover = report.albumResources.firstNotNullOfOrNull { resource ->
            val picture = artwork.trackCover(resource) ?: return@firstNotNullOfOrNull null
            runCatching { Image.makeFromEncoded(picture.bytes()).use { it.toComposeImageBitmap() } }.getOrNull()
        }
        return januaryPages(report.data, cover)
    }
}

internal data class JanuaryListening(val data: JanuaryPageData, val albumResources: List<String>) {
    fun encode(): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use { out ->
            out.writeInt(1)
            data.days.forEach(out::writeLong)
            out.writeInt(data.songCount)
            out.writeBoolean(data.first != null)
            data.first?.let { first ->
                out.writeInt(first.day); out.writeUTF(first.time); out.writeUTF(first.title)
                out.writeUTF(first.credit); out.writeLong(first.millis)
            }
            out.writeInt(data.returningCount)
            out.writeInt(data.returning.size)
            data.returning.forEach { song ->
                out.writeUTF(song.title); out.writeUTF(song.credit)
                out.writeInt(song.firstDay); out.writeInt(song.lastDay)
            }
            out.writeBoolean(data.album != null)
            data.album?.let { album ->
                out.writeUTF(album.title); out.writeUTF(album.credit)
                out.writeInt(album.days); out.writeInt(album.songCount); out.writeLong(album.millis)
            }
            out.writeInt(albumResources.size)
            albumResources.forEach(out::writeUTF)
        }
    }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): JanuaryListening = DataInputStream(bytes.inputStream()).use { input ->
            require(input.readInt() == 1) { "Unsupported January listening snapshot" }
            val days = List(31) { input.readLong().also { require(it >= 0) } }
            val songCount = input.readInt().also { require(it >= 0) }
            val first = if (input.readBoolean())
                JanuaryFirst(input.readInt(), input.readUTF(), input.readUTF(), input.readUTF(), input.readLong())
            else null
            val repeatCount = input.readInt().also { require(it in 0..songCount) }
            val repeated = List(input.readInt().also { require(it in 0..minOf(repeatCount, 3)) }) {
                JanuaryRepeat(input.readUTF(), input.readUTF(), input.readInt(), input.readInt())
            }
            val album = if (input.readBoolean())
                JanuaryAlbum(input.readUTF(), input.readUTF(), input.readInt(), input.readInt(), input.readLong())
            else null
            val covers = List(input.readInt().also { require(it in 0..5) }) { input.readUTF() }
            require(input.read() == -1) { "Unexpected January snapshot data" }
            JanuaryListening(JanuaryPageData(days, songCount, first, repeatCount, repeated, album), covers)
        }
    }
}

private class Track {
    var title = ""
    var artist = ""
    var album = ""
    var albumArtist = ""
    val days = LongArray(31)
    val knownTitle get() = title.ifBlank { "未命名曲目" }
    val knownArtist get() = artist.ifBlank { "未知艺人" }
}

private data class Start(val resource: String, val at: Long)
private data class AlbumKey(val title: String, val credit: String, val unverifiedResource: String)

internal fun januaryListening(input: ReportInput): JanuaryListening {
    val zone = input.calendarZone()
    val from = input.start().atStartOfDay(zone).toInstant().toEpochMilli()
    val until = input.end().atStartOfDay(zone).toInstant().toEpochMilli()
    val days = LongArray(31)
    val tracks = HashMap<String, Track>()
    val starts = HashMap<String, Start>()
    val playTotals = HashMap<Pair<String, String>, Long>()
    val intervals = HashSet<String>()
    val metadata = HashMap<String, MutableMap<String, Pair<Long, String>>>()
    fun track(id: String) = tracks.getOrPut(id, ::Track)
    val boundedFields = listOf("title", "performingArtists", "artistsRaw", "album", "albumArtistsRaw")
    val collect = Consumer<ReportEvent> { event ->
        val id = event.resource()
        val play = event.play()
        when (event.type()) {
            "track.snapshot" -> if (id != null && event.utcMillis() < until) {
                val tags = metadata.getOrPut(id, ::HashMap)
                for (tag in boundedFields) {
                    val value = event.data()[tag]?.trim()?.take(500)?.takeIf { it.isNotBlank() } ?: continue
                    if ((tags[tag]?.first ?: Long.MIN_VALUE) <= event.utcMillis()) tags[tag] = event.utcMillis() to value
                }
            }
            "play.open" -> if (id != null && play != null && event.utcMillis() in from until until) {
                starts.compute(play) { _, prior ->
                    if (prior == null || event.utcMillis() < prior.at) Start(id, event.utcMillis()) else prior
                }
            }
            "play.interval" -> {
                val begin = event.intervalStart() ?: return@Consumer
                if (begin >= until || event.utcMillis() < from || !intervals.add(event.id())) return@Consumer
                event.creditJanuary(begin, from, until, zone) { day, credit ->
                    days[day] += credit
                    if (id != null) {
                        track(id).days[day] += credit
                        if (play != null) playTotals.merge(play to id, credit, Long::plus)
                    }
                }
            }
        }
    }
    if (ReportInput::class.java.methods.any { it.name == "readStatisticsEvents" }) {
        input.readStatisticsEvents(collect) {}
    } else input.readEvents(collect) {}

    for ((id, item) in tracks) {
        val tags = metadata[id].orEmpty()
        item.title = tags["title"]?.second.orEmpty()
        item.artist = (tags["performingArtists"]?.second?.lineSequence()?.joinToString("、")
            ?: tags["artistsRaw"]?.second).orEmpty()
        item.album = tags["album"]?.second.orEmpty()
        item.albumArtist = tags["albumArtistsRaw"]?.second.orEmpty().ifBlank { item.artist }
    }
    val first = starts.entries.asSequence().filter { (play, start) ->
        (playTotals[play to start.resource] ?: 0) > 0
    }.minWithOrNull(compareBy({ it.value.at }, { it.key }))?.let { (play, start) ->
        val local = Instant.ofEpochMilli(start.at).atZone(zone)
        val info = tracks.getValue(start.resource)
        JanuaryFirst(local.dayOfMonth, local.format(DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)),
            info.knownTitle, info.knownArtist, playTotals.getValue(play to start.resource))
    }
    val returning = tracks.entries.filter { (_, track) ->
        (0..6).any { track.days[it] > 0 } && (24..30).any { track.days[it] > 0 }
    }.sortedWith(compareByDescending<Map.Entry<String, Track>> { it.value.days.sum() }.thenBy { it.key })
    val examples = returning.take(3).map { (_, t) ->
        JanuaryRepeat(t.knownTitle, t.knownArtist,
            (0..6).last { t.days[it] > 0 } + 1, (24..30).first { t.days[it] > 0 } + 1)
    }
    val albums = tracks.entries.filter { it.value.album.isNotBlank() }.groupBy { (id, track) ->
        AlbumKey(track.album, track.albumArtist, if (track.albumArtist.isBlank()) id else "")
    }
    fun albumDays(entries: List<Map.Entry<String, Track>>) = (0..30).count { day ->
        entries.any { it.value.days[day] > 0 }
    }
    val best = albums.entries.sortedWith(
        compareByDescending<Map.Entry<AlbumKey, List<Map.Entry<String, Track>>>> { albumDays(it.value) }
            .thenByDescending { it.value.sumOf { t -> t.value.days.sum() } }
            .thenBy { it.key.title }.thenBy { it.key.credit }.thenBy { it.key.unverifiedResource }
    ).firstOrNull()
    val album = best?.let { (key, entries) ->
        JanuaryAlbum(key.title, key.credit, albumDays(entries), entries.size, entries.sumOf { it.value.days.sum() })
    }
    val covers = best?.value.orEmpty().sortedWith(
        compareByDescending<Map.Entry<String, Track>> { it.value.days.sum() }.thenBy { it.key }
    ).take(5).map { it.key }
    return JanuaryListening(JanuaryPageData(days.toList(), tracks.size, first, returning.size, examples, album), covers)
}

private fun ReportEvent.creditJanuary(begin: Long, from: Long, until: Long, zone: ZoneId, add: (Int, Long) -> Unit) {
    fun creditSpan(lo: Long, hi: Long, duration: Long) {
        if (duration <= 0 || hi < lo) return
        if (lo == hi && lo in from until until) {
            add(Instant.ofEpochMilli(lo).atZone(zone).dayOfMonth - 1, duration)
            return
        }
        var cursor = maxOf(lo, from)
        while (cursor < minOf(hi, until)) {
            val day = Instant.ofEpochMilli(cursor).atZone(zone).toLocalDate()
            val end = minOf(hi, until, day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
            if (end <= cursor) break
            fun projected(t: Long) = (duration * ((t - lo).toDouble() / (hi - lo))).roundToLong()
            val delta = projected(end) - projected(cursor)
            if (delta > 0) add(day.dayOfMonth - 1, delta)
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
