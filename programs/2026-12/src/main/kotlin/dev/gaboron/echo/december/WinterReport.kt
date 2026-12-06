package dev.gaboron.echo.december

import dev.gaboron.echo.reportapi.ReportEvent
import dev.gaboron.echo.reportapi.ReportArtwork
import dev.gaboron.echo.reportapi.ReportArtworkProgram
import dev.gaboron.echo.reportapi.ReportInput
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.function.Consumer

class WinterReport : ReportArtworkProgram {
    override fun calculate(input: ReportInput): ByteArray = collectListening(input).encode()

    override fun pages(result: ByteArray) = winterPages(WinterListening.decode(result))

    override fun prepareArtwork(result: ByteArray, artwork: ReportArtwork) {
        resolveCovers(WinterListening.decode(result), artwork)
    }

    override fun pages(result: ByteArray, artwork: ReportArtwork): List<dev.gaboron.echo.reportapi.ReportPage> {
        val report = WinterListening.decode(result)
        return winterPages(report, resolveCovers(report, artwork), report.artistKeys.map(artwork::artistPortrait))
    }

    private fun resolveCovers(report: WinterListening, artwork: ReportArtwork): List<ReportArtwork.Picture?> {
        val resolved = mutableMapOf<String, ReportArtwork.Picture?>()
        return report.coverKeys.map { candidates ->
            candidates.firstNotNullOfOrNull { resource ->
                if (!resolved.containsKey(resource)) resolved[resource] = artwork.trackCover(resource)
                resolved[resource]
            }
        }
    }
}

internal data class RankedSong(val title: String, val credit: String, val millis: Long, val plays: Int)
internal data class RankedArtist(val name: String, val millis: Long)

internal data class WinterListening(
    val days: List<Long>,
    val hours: List<Long>,
    val songs: List<RankedSong>,
    val artists: List<RankedArtist>,
    val songCount: Int,
    val artistCount: Int,
    val albumCount: Int,
    val coverKeys: List<List<String>> = emptyList(),
    val artistKeys: List<ReportArtwork.Artist> = emptyList(),
) {
    val totalMillis: Long get() = days.sum()

    fun encode(): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            days.forEach(out::writeLong)
            hours.forEach(out::writeLong)
            out.writeInt(songCount)
            out.writeInt(artistCount)
            out.writeInt(albumCount)
            out.writeInt(songs.size)
            for (song in songs) {
                out.writeUTF(song.title)
                out.writeUTF(song.credit)
                out.writeLong(song.millis)
                out.writeInt(song.plays)
            }
            out.writeInt(artists.size)
            for (artist in artists) {
                out.writeUTF(artist.name)
                out.writeLong(artist.millis)
            }
            out.writeInt(coverKeys.size)
            for (keys in coverKeys) {
                out.writeInt(keys.size)
                keys.forEach(out::writeUTF)
            }
            out.writeInt(artistKeys.size)
            for (artist in artistKeys) {
                out.writeUTF(artist.name())
                out.writeUTF(artist.recording())
                out.writeUTF(artist.musicBrainzId())
            }
        }
        return bytes.toByteArray()
    }

    companion object {
        fun decode(result: ByteArray): WinterListening = DataInputStream(result.inputStream()).use { input ->
            val days = List(31) { input.readLong() }
            val hours = List(24) { input.readLong() }
            val songs = input.readInt()
            val artists = input.readInt()
            val albums = input.readInt()
            val rankedSongs = List(input.readInt().also { require(it in 0..5) }) {
                RankedSong(input.readUTF(), input.readUTF(), input.readLong(), input.readInt())
            }
            val rankedArtists = List(input.readInt().also { require(it in 0..5) }) {
                RankedArtist(input.readUTF(), input.readLong())
            }
            val coverKeys = if (input.available() == 0) emptyList() else List(input.readInt().also { require(it in 0..5) }) {
                List(input.readInt().also { require(it in 0..4) }) { input.readUTF() }
            }
            val artistKeys = if (input.available() == 0) emptyList() else List(input.readInt().also { require(it in 0..5) }) {
                ReportArtwork.Artist(input.readUTF(), input.readUTF(), input.readUTF())
            }
            WinterListening(days, hours, rankedSongs, rankedArtists, songs, artists, albums, coverKeys, artistKeys)
        }
    }
}

private class TrackListening(var millis: Long = 0, val plays: MutableSet<String> = mutableSetOf())
private class TrackDetails {
    var title = ""
    var artists = emptyList<String>()
    var hostArtists = emptyList<String>()
    var album = ""
    var albumArtist = ""

    val performingArtists: List<String> get() = hostArtists.ifEmpty { artists }
    val albumCredit: String get() = albumArtist.ifBlank { performingArtists.joinToString("/") }
}

internal fun collectListening(input: ReportInput): WinterListening {
    val zone = input.calendarZone()
    val from = input.start().atStartOfDay(zone).toInstant().toEpochMilli()
    val until = input.end().atStartOfDay(zone).toInstant().toEpochMilli()
    val days = LongArray(31)
    val hours = LongArray(24)
    val tracks = mutableMapOf<String, TrackListening>()
    val details = mutableMapOf<String, TrackDetails>()
    val artistIds = mutableMapOf<String, String>()
    val intervals = mutableSetOf<String>()
    val collect = Consumer<ReportEvent> { event ->
        val id = event.resource()
        when (event.type()) {
            "track.audio_file" -> if (id != null && event.utcMillis() < until) {
                event.data()["musicbrainzArtistIds"]?.trim()?.takeIf {
                    it.matches(Regex("(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
                }?.let { artistIds[id] = it.lowercase() }
            }
            "track.snapshot" -> if (id != null && event.utcMillis() < until) {
                val track = details.getOrPut(id, ::TrackDetails)
                event.data()["title"]?.takeIf(String::isNotBlank)?.let { track.title = it.take(500) }
                event.data()["artistsRaw"]?.takeIf(String::isNotBlank)?.let { credit ->
                    // SPW joins its individual track artist entries with a slash.
                    track.artists = credit.split('/').map { it.trim().take(500) }.filter(String::isNotBlank).distinct()
                }
                event.data()["performingArtists"]?.let { credit ->
                    track.hostArtists = credit.lineSequence().map { it.trim().take(500) }
                        .filter(String::isNotBlank).distinct().toList()
                }
                event.data()["album"]?.takeIf(String::isNotBlank)?.let { track.album = it.trim().take(500) }
                event.data()["albumArtistsRaw"]?.takeIf(String::isNotBlank)?.let { track.albumArtist = it.trim().take(500) }
            }
            "play.interval" -> {
                val start = event.intervalStart() ?: return@Consumer
                if (event.utcMillis() < from || start >= until || !intervals.add(event.id())) return@Consumer
                val credited = event.credit(from, until, zone, days, hours, start)
                if (id != null && credited > 0) {
                    val track = tracks.getOrPut(id, ::TrackListening)
                    track.millis += credited
                    event.play()?.let(track.plays::add)
                }
            }
        }
    }
    if (ReportInput::class.java.methods.any { it.name == "readStatisticsEvents" }) {
        input.readStatisticsEvents(collect) { }
    } else {
        input.readEvents(collect) { }
    }

    val artistTimes = mutableMapOf<String, Long>()
    val artistTracks = mutableMapOf<String, MutableList<String>>()
    val albums = mutableSetOf<Pair<String, String>>()
    val rankedSongs = tracks.entries.sortedWith(compareByDescending<Map.Entry<String, TrackListening>> { it.value.millis }
        .thenByDescending { it.value.plays.size }.thenBy { it.key })
    for ((id, totals) in rankedSongs) {
        val track = details[id] ?: continue
        for (artist in track.performingArtists) {
            artistTimes.merge(artist, totals.millis, Long::plus)
            artistTracks.getOrPut(artist) { mutableListOf() }.add(id)
        }
        if (track.album.isNotBlank()) albums += track.albumCredit to track.album
    }
    val leaders = rankedSongs.take(5)
    val songs = leaders.map { (id, totals) ->
        val track = details[id]
        RankedSong(track?.title.orEmpty().ifBlank { "未命名曲目" },
            track?.performingArtists.orEmpty().joinToString("、").take(500).ifBlank { "未知艺人" },
            totals.millis, totals.plays.size)
    }
    val artists = artistTimes.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
        .take(5).map { RankedArtist(it.key, it.value) }
    val covers = leaders.map { (id, _) ->
        val detailsForSong = details[id]
        val alternates = if (detailsForSong == null || detailsForSong.album.isBlank()) emptyList() else rankedSongs.asSequence()
            .map { it.key }.filter { other ->
                if (other == id) return@filter false
                val track = details[other] ?: return@filter false
                track.album == detailsForSong.album && track.albumCredit == detailsForSong.albumCredit
            }.take(3).toList()
        listOf(id) + alternates
    }
    val portraits = artists.map { artist ->
        val credits = artistTracks.getValue(artist.name)
        // A single file tag cannot identify which member of a collaboration it describes.
        val ids = credits.filter { details.getValue(it).performingArtists.size == 1 }.mapNotNull(artistIds::get).distinct()
        val recording = if (ids.size > 1) "" else credits.firstNotNullOfOrNull {
            details.getValue(it).title.takeIf(String::isNotBlank)
        }.orEmpty()
        ReportArtwork.Artist(artist.name, recording, ids.singleOrNull().orEmpty())
    }
    return WinterListening(days.toList(), hours.toList(), songs, artists, tracks.size, artistTimes.size, albums.size, covers, portraits)
}

private fun ReportEvent.credit(from: Long, until: Long, zone: ZoneId, days: LongArray, hours: LongArray, start: Long): Long {
    var total = 0L
    fun creditSpan(begin: Long, end: Long, elapsed: Long) {
        if (elapsed <= 0 || end < begin) return
        var cursor = maxOf(begin, from)
        val limit = minOf(end, until)
        if (begin == end && begin >= from && begin < until) {
            val time = Instant.ofEpochMilli(begin).atZone(zone)
            days[time.dayOfMonth - 1] += elapsed
            hours[time.hour] += elapsed
            total += elapsed
        }
        while (cursor < limit) {
            val instant = Instant.ofEpochMilli(cursor)
            val local = instant.atZone(zone)
            val nextHour = local.withMinute(0).withSecond(0).withNano(0).plusHours(1).toInstant().toEpochMilli()
            val transition = zone.rules.nextTransition(instant)?.instant?.toEpochMilli() ?: Long.MAX_VALUE
            val stop = minOf(limit, nextHour, transition)
            // Rounded endpoints make neighboring buckets sum to the same credited duration as the month.
            val credited = Math.round(elapsed * ((stop - begin).toDouble() / (end - begin))) -
                Math.round(elapsed * ((cursor - begin).toDouble() / (end - begin)))
            days[local.dayOfMonth - 1] += credited
            hours[local.hour] += credited
            total += credited
            cursor = stop
        }
    }

    val trajectory = data()["sampleDeltasMs"]
    if (trajectory == null) {
        creditSpan(start, utcMillis(), data()["elapsedMs"]?.toLongOrNull() ?: 0)
    } else {
        var sample = start
        for (step in trajectory.split(';')) {
            val fields = step.split(',')
            val elapsed = fields.getOrNull(0)?.toLongOrNull() ?: break
            val correction = fields.getOrNull(2)?.toLongOrNull() ?: break
            val next = sample + elapsed + correction
            creditSpan(sample, next, elapsed)
            sample = next
        }
    }
    return total
}
