package dev.gaboron.echo

import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.lang.reflect.Method
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Reads the audio columns and playlist relationships behind SPW's permission-gated library. */
internal class NativeLibraryCapture(
    version: String,
    private val runtime: EchoRuntime,
    hooks: NativePlaybackCapture
) : AutoCloseable {
    private val compatible = version == "1.20.0"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var playlists: Map<String, Playlist> = emptyMap()
    private var playlistBaseline = false
    private var playlistEpoch = Long.MIN_VALUE

    init {
        if (compatible && granted()) register(hooks)
    }

    private fun register(hooks: NativePlaybackCapture) {
        val continuation = Continuation::class.java
        runCatching {
            val trackArray = java.lang.reflect.Array.newInstance(type(TRACK), 0).javaClass
            hooks.hook(TRACK_REPOSITORY, OBFUSCATED_FIRST, {
                if (granted()) {
                    runtime.libraryChanged()
                    mutation("library.command", "upsert_tracks",
                        mapOf("count" to java.lang.reflect.Array.getLength(it.args[0]).toString()))
                }
            }, trackArray, continuation)
            hooks.hook(TRACK_REPOSITORY, OBFUSCATED_FIRST, {
                if (granted()) {
                    runtime.libraryChanged()
                    mutation("library.command", "remove_tracks", mapOf("count" to (it.args[0] as List<*>).size.toString()))
                }
            }, List::class.java, type("com.xuncorp.voxzen.data.AppDatabase"), continuation)
            hooks.hook(TRACK_REPOSITORY, OBFUSCATED_FIRST, {
                if (granted() && it.args[0] != null) {
                    runtime.observe(HostObservation.action("usage.search", SOURCE, null, null,
                        mapOf("category" to "track", "signal" to "query_dispatched")))
                }
            }, String::class.java, Int::class.javaPrimitiveType, continuation)
            val playlist = type(PLAYLIST)
            hooks.hook(PLAYLIST_REPOSITORY, OBFUSCATED_FIRST, {
                if (granted()) {
                    runtime.libraryChanged()
                    mutation("playlist.command", "upsert", emptyMap())
                }
            }, playlist, continuation)
            hooks.hook(PLAYLIST_REPOSITORY, OBFUSCATED_FIRST, {
                if (granted()) {
                    runtime.libraryChanged()
                    mutation("playlist.command", "update_metadata", emptyMap())
                }
            }, type("com.xuncorp.voxzen.data.entity.PlaylistUpdate"), continuation)
            hooks.hook(PLAYLIST_REPOSITORY, OBFUSCATED_FIRST, {
                if (granted()) {
                    runtime.libraryChanged()
                    mutation("playlist.command", "add_tracks", mapOf("count" to (it.args[0] as List<*>).size.toString()))
                }
            }, List::class.java, String::class.java, continuation)
        }.onFailure {
            runtime.observe(NativePlaybackCapture.capability("library.native_hooks", "unavailable", "binding_missing"))
        }
    }

    private fun mutation(type: String, operation: String, fields: Map<String, String>) {
        runtime.observe(HostObservation.action(type, SOURCE, null, null,
            fields + mapOf("operation" to operation, "phase" to "requested")))
    }

    fun enrich(tracks: List<Track>): CompletionStage<List<Track>> = background(tracks, "library.audio_columns") {
        val repo = type("${TRACK_REPOSITORY}\$${OBFUSCATED_FIRST}").getMethod(OBFUSCATED_FIRST).invoke(null)
        val method = repo.javaClass.getMethod(OBFUSCATED_FIRST, Continuation::class.java)
        val hostRows = callSuspend(method, repo) as List<*>
        val model = type(TRACK)
        val id = model.getMethod("getId")
        val gain = model.getMethod("getReplayGain")
        val gainFields = mapOf(
            "replayGainTrackDb" to "getTrackGain", "replayGainAlbumDb" to "getAlbumGain",
            "replayGainTrackPeak" to "getTrackPeak", "replayGainAlbumPeak" to "getAlbumPeak")
            .mapValues { gain.returnType.getMethod(it.value) }
        val scalars = mapOf(
            "librarySampleRateHz" to "getSampleRate", "libraryBitrateRaw" to "getBitrate",
            "libraryBitsPerSample" to "getBitsPerSample", "fileSizeBytes" to "getSize",
            "libraryAddedTime" to "getAddedTime", "libraryModifiedTime" to "getModifiedTime"
        ).mapValues { model.getMethod(it.value) }
        val hash = model.getMethod("getAudioHash")
        val native = hostRows.filterNotNull().associateBy { id.invoke(it) as String }
        tracks.map { track ->
            val row = native[track.id()] ?: return@map track
            val fields = LinkedHashMap(track.fields())
            fields["audioFieldsSource"] = "spw.internal.library"
            for ((key, accessor) in scalars) {
                val scalar = accessor.invoke(row) as Number
                if (scalar.toDouble() > 0) NativePlaybackCapture.putScalar(fields, key, scalar)
            }
            val gainValue = gain.invoke(row)
            if (gainValue != null) {
                val values = gainFields.mapValues { (_, accessor) -> accessor.invoke(gainValue) as Number }
                for ((key, value) in values) NativePlaybackCapture.putScalar(fields, key, value)
                fields["replayGainDefaultTuple"] = values.all { (key, value) ->
                    value.toDouble() == if (key.endsWith("Peak")) 1.0 else 0.0
                }.toString()
            }
            val fingerprint = hash.invoke(row) as? String
            if (fingerprint != null && fingerprint.matches(Regex("[0-9a-fA-F]{8,128}"))) {
                fields["hostAudioHash"] = fingerprint
            }
            Track(track.id(), track.location(), fields.toMap())
        }
    }

    fun playlistFacts(): CompletionStage<List<HostObservation>> = background(emptyList(), "library.playlists") {
        val epoch = runtime.supplementalEpoch()
        val repository = type(PLAYLIST_REPOSITORY)
        val lazyRepo = repository.getMethod("\u0528").invoke(null) as Lazy<*>
        val repo = lazyRepo.value ?: return@background emptyList()
        val flow = repository.getMethod(OBFUSCATED_FIRST)
        val membership = repository.getMethod("\u0528", String::class.java)
        val model = type(PLAYLIST)
        val id = model.getMethod("getId")
        val title = model.getMethod("getTitle")
        val description = model.getMethod("getDescription")
        val created = model.getMethod("getCreatedTime")
        val sort = model.getMethod("getTrackSort")
        val descending = model.getMethod("getTrackSortDescending")
        val rows = type("com.xuncorp.voxzen.data.entity.PlaylistWithOrderedTracks").getMethod("getTracks")
        val member = type("com.xuncorp.voxzen.data.entity.TrackInPlaylist")
        val item = member.getMethod("getTrack")
        val itemId = item.returnType.getMethod("getId")
        val all = (flow.invoke(repo) as Flow<*>).first() as List<*>
        if (all.size > 250) throw IllegalStateException("playlist count exceeds observation limit")
        var remaining = 50_000
        val observed = linkedMapOf<String, Playlist>()
        for (playlist in all.filterNotNull()) {
            val hostId = id.invoke(playlist) as String
            val playlistId = "playlist:" + Track.fingerprint(hostId)
            val detail = (membership.invoke(repo, hostId) as Flow<*>).first()
            val entries = detail?.let { rows.invoke(it) as List<*> }
            if (entries != null) {
                remaining -= entries.size
                if (remaining < 0) throw IllegalStateException("playlist membership exceeds observation limit")
            }
            observed[playlistId] = Playlist(
                Track.fingerprint(title.invoke(playlist) as? String ?: ""),
                Track.fingerprint(description.invoke(playlist) as? String ?: ""),
                created.invoke(playlist) as Long,
                sort.invoke(playlist) as Int,
                descending.invoke(playlist) as Boolean,
                entries?.map { row -> Track.reference(itemId.invoke(item.invoke(row)) as? String) }
            )
        }
        if (epoch != runtime.supplementalEpoch()) return@background emptyList()
        if (playlistEpoch != epoch) {
            playlists = emptyMap()
            playlistBaseline = false
            playlistEpoch = epoch
        }
        describePlaylists(observed)
    }

    private fun describePlaylists(observed: Map<String, Playlist>): List<HostObservation> = buildList {
        for ((id, current) in observed) {
            val previous = playlists[id]
            if (current == previous) continue
            val batch = UUID.randomUUID().toString()
            val membershipChanged = previous?.tracks != current.tracks
            val data = mutableMapOf(
                "observation" to (if (previous != null) "changed" else if (playlistBaseline) "added" else "baseline"),
                "hostCreatedTime" to current.created.toString(), "sort" to current.sort.toString(),
                "descending" to current.descending.toString(), "membership" to when {
                    current.tracks == null -> "unavailable"
                    membershipChanged -> "snapshot"
                    else -> "unchanged"
                }
            )
            if (previous != null) {
                data["titleChanged"] = (previous.title != current.title).toString()
                data["descriptionChanged"] = (previous.description != current.description).toString()
            }
            if (membershipChanged && current.tracks != null) data["size"] = current.tracks.size.toString()
            add(HostObservation.action("playlist.snapshot", SOURCE, id, batch, data))
            if (membershipChanged && current.tracks != null) {
                current.tracks.chunked(64).forEachIndexed { index, tracks ->
                    add(HostObservation.action("playlist.entries", SOURCE, id, batch,
                        mapOf("offset" to (index * 64).toString(), "rows" to tracks.joinToString("\n") { it ?: "" })))
                }
            }
            add(HostObservation.action("playlist.complete", SOURCE, id, batch, emptyMap()))
        }
        for (id in playlists.keys - observed.keys) {
            add(HostObservation.action("playlist.observed_removed", SOURCE, id, null, emptyMap()))
        }
        playlists = observed
        playlistBaseline = true
    }

    private data class Playlist(
        val title: String, val description: String, val created: Long, val sort: Int, val descending: Boolean,
        val tracks: List<String?>?
    )

    private fun <T> background(fallback: T, capability: String, block: suspend () -> T): CompletionStage<T> {
        if (!compatible || !granted()) {
            runtime.observe(NativePlaybackCapture.capability(capability, "unavailable", "unsupported_or_permission"))
            return CompletableFuture.completedFuture(fallback)
        }
        val output = CompletableFuture<T>()
        val task = scope.launch {
            try {
                val result = withTimeout(30_000) { block() }
                runtime.observe(NativePlaybackCapture.capability(capability, "available", "host_library"))
                output.complete(result)
            } catch (_: TimeoutCancellationException) {
                runtime.observe(NativePlaybackCapture.capability(capability, "unavailable", "snapshot_timed_out"))
                output.complete(fallback)
            } catch (cancelled: CancellationException) {
                output.cancel(false)
                throw cancelled
            } catch (failure: Exception) {
                runtime.observe(NativePlaybackCapture.capability(capability, "unavailable", "snapshot_failed"))
                output.complete(fallback)
            } catch (failure: LinkageError) {
                runtime.observe(NativePlaybackCapture.capability(capability, "unavailable", "binding_missing"))
                output.complete(fallback)
            }
        }
        task.invokeOnCompletion { if (it != null && !output.isDone) output.cancel(false) }
        return output
    }

    override fun close() = scope.cancel()

    private companion object {
        const val SOURCE = "spw.internal.library"
        const val TRACK = "com.xuncorp.voxzen.data.entity.Track"
        const val TRACK_REPOSITORY = "androidx.compose.ui.\u03ee"
        const val PLAYLIST = "com.xuncorp.voxzen.data.entity.Playlist"
        const val PLAYLIST_REPOSITORY = "androidx.compose.ui.\u0b88"
        const val OBFUSCATED_FIRST = "\u037f"

        fun type(name: String) = NativePlaybackCapture.type(name)
        fun granted(): Boolean = try {
            val manager = WorkshopApi.manager
            manager.isPermissionGranted(PluginPermission.LIBRARY_READ) &&
                manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM)
        } catch (_: RuntimeException) {
            false
        } catch (_: LinkageError) {
            false
        }

        suspend fun callSuspend(method: Method, receiver: Any): Any? =
            suspendCoroutineUninterceptedOrReturn { continuation -> method.invoke(receiver, continuation) }
    }
}
