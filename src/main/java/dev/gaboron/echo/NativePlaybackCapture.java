package dev.gaboron.echo;

import io.github.gaboron.spwhooks.SpwHooks;
import io.github.gaboron.spwhooks.HostEvent;
import io.github.gaboron.spwhooks.playback.*;
import com.xuncorp.spw.workshop.api.PluginPermission;
import com.xuncorp.spw.workshop.api.WorkshopApi;
import com.xuncorp.spw.workshop.api.hook.HookHandle;
import com.xuncorp.spw.workshop.api.hook.MethodHook;
import com.xuncorp.spw.workshop.api.hook.MethodHookParam;

import java.lang.reflect.Method;
import java.util.*;

/** Read-only bindings for the SPW 1.21.0 playback implementation. */
final class NativePlaybackCapture implements AutoCloseable {
    private static final String APP = "spw.internal";
    private static final ClassLoader LOADER = WorkshopApi.class.getClassLoader();
    private static final Set<String> ROUTES = Set.of(
            "Track", "Album", "AlbumContent", "Artist", "ArtistContent", "Genre", "GenreContent",
            "Folder", "FolderContent", "CustomFolder", "MusicLibrary", "PlaylistContent", "EditPlaylist",
            "NewPlaylist", "ImportPlaylist", "TrackInformation", "Tag", "Settings", "PlaybackSpeed",
            "SoundEffects", "VST", "AudioEngine", "Lyrics", "LyricsRetrievalOrder", "MusicVideos", "Cast",
            "ModManagement", "ModConfigContent");

    private final EchoRuntime runtime;
    private final List<HookHandle> hooks = new ArrayList<>();
    private final List<HostObservation> capabilities = new ArrayList<>();
    private final List<StateProbe> states = new ArrayList<>();
    private QueueProbe queue;
    private volatile boolean closed;
    private volatile String lastRoute;

    private record StateProbe(String type, BoundProbe reader) {}
    @FunctionalInterface private interface BoundProbe { Map<String, String> read() throws ReflectiveOperationException; }
    @FunctionalInterface private interface ProbeFactory { BoundProbe bind() throws ReflectiveOperationException; }
    @FunctionalInterface interface Callback { void accept(MethodHookParam call) throws ReflectiveOperationException; }

    NativePlaybackCapture(String version, EchoRuntime runtime) {
        this.runtime = runtime;
        try {
            if (!SpwHooks.HOST_VERSION.equals(version)) {
                capabilities.add(capability("native_host", "unavailable", "unverified_host_version"));
                return;
            }
            if (!WorkshopApi.manager().isPermissionGranted(PluginPermission.CLASS_TRANSFORM)) {
                capabilities.add(capability("native_host", "unavailable", "class_transform_permission"));
                return;
            }
        } catch (RuntimeException | LinkageError failure) {
            capabilities.add(capability("native_host", "unavailable", "permission_check_failed"));
            return;
        }
        probe("settings.state", NativePlaybackCapture::settings);
        probe("output.state", NativePlaybackCapture::output);
        probe("player.audio_source", NativePlaybackCapture::audioSource);
        probe("player.ownership", NativePlaybackCapture::ownership);
        try {
            queue = new QueueProbe();
            capabilities.add(capability("queue.state", "available", "host_state_flow"));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            capabilities.add(capability("queue.state", "unavailable", "binding_missing"));
        }
        playbackHooks();
        navigationHooks();
        searchHooks();
    }

    HostObservation.Sample sample() {
        var facts = new ArrayList<HostObservation>();
        var availability = new LinkedHashMap<String, HostObservation>();
        for (var capability : capabilities) availability.put(capability.fields().get("capability"), capability);
        for (var state : states) {
            try {
                facts.add(HostObservation.snapshot(state.type, APP, null, state.reader.read()));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                availability.put(state.type, capability(state.type, "unavailable", "snapshot_failed"));
            }
        }
        HostObservation.Queue current = null;
        if (queue != null) {
            try {
                current = queue.read();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                availability.put("queue.state", capability("queue.state", "unavailable", "snapshot_failed"));
            }
        }
        facts.addAll(availability.values());
        return new HostObservation.Sample(facts, current);
    }

    private void probe(String name, ProbeFactory factory) {
        try {
            states.add(new StateProbe(name, factory.bind()));
            capabilities.add(capability(name, "available", "host_snapshot"));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            capabilities.add(capability(name, "unavailable", "binding_missing"));
        }
    }

    private void playbackHooks() {
        for (var event : List.of(HostEvent.play, HostEvent.pause, HostEvent.next, HostEvent.previous,
                HostEvent.prepare, HostEvent.clearPlaybackQueue)) {
            hook(event, call -> request("player.command", event.name(), Map.of()));
        }
        hook(HostEvent.playMusicAt, call -> request("player.command", "select_index",
                numericArgs(call, "index", "startPlaying")));
        hook(HostEvent.moveMediaItem, call -> request("queue.command", "move",
                numericArgs(call, "fromIndex", "toIndex")));
        hook(HostEvent.setPlaybackQueue, call -> request("queue.command", "replace",
                Map.of("size", Integer.toString(((List<?>) call.getArgs()[0]).size()),
                        "index", call.getArgs()[1].toString())));
        hook(HostEvent.addToPlay, call -> request("queue.command", "append", Map.of("size", "1")));
        hook(HostEvent.removeMediaItems, call -> request("queue.command", "remove_tracks", Map.of("size",
                    Integer.toString(java.lang.reflect.Array.getLength(call.getArgs()[0])))));
        hook(HostEvent.addToPlayNext, call -> request("queue.command", "add_next", Map.of("size",
                    Integer.toString(java.lang.reflect.Array.getLength(call.getArgs()[1])))));
        hook(HostEvent.selectQueueEntry,
                    call -> request("player.command", "select_entry", Map.of()));
        hook(HostEvent.moveQueueEntryBefore,
                    call -> request("queue.command", "move_entry", Map.of()));
        hook(HostEvent.changePlaybackMode, call -> request("queue.command", "cycle_mode", Map.of()));
        hook(HostEvent.releaseAudioEngine, call -> request("player.command", "release_audio_engine", Map.of()));
        hook(HostEvent.stop, call -> request("player.command", "stop", Map.of()));
        for (var event : List.of(HostEvent.changeVolume, HostEvent.changeSpeed, HostEvent.changeGain)) {
            hook(event, call -> request("settings.command", event.name(), numericArgs(call, "value")));
        }
        hook(HostEvent.changeAutoMixEnabled, call -> request("settings.command", "changeAutoMixEnabled", numericArgs(call, "enabled")));
        hook(HostEvent.changeSingingEnabled, call -> request("settings.command", "changeSingingEnabled$Voxzen_composeApp", numericArgs(call, "enabled")));
        hook(HostEvent.changeDevice, call -> request("output.command", "select_device", Map.of()));
        hook(HostEvent.playSelection, call ->
                request("player.source_context", "play_selected_tracks", Map.of("surface", "track_context_menu")));
        hook(HostEvent.updatePlaybackScreenLyricsVisible, call -> request("usage.lyrics", "playback_panel",
                numericArgs(call, "visible")));
        hook(HostEvent.setDesktopLyrics, call -> request("usage.lyrics", "desktop_panel",
                numericArgs(call, "visible")));
        hook(HostEvent.updateMainWindowVisible, call -> request("usage.window", "visibility",
                numericArgs(call, "visible")));
    }

    private void navigationHooks() {
        try {
            var stack = PlaybackState.stack(LOADER);
            for (var event : List.of(HostEvent.navigate, HostEvent.replace, HostEvent.back, HostEvent.forward)) {
                hook(event, call -> {
                    var pages = (List<?>) stack.invoke(call.getThisObject());
                    if (pages.isEmpty()) return;
                    String page = PlaybackState.routeName(pages.getLast());
                    lastRoute = ROUTES.contains(page) ? page : null;
                    if (lastRoute != null) observed("usage.route", Map.of("page", page, "navigation", event.name()));
                });
            }
            for (var event : List.of(HostEvent.expandPlayer, HostEvent.collapsePlayer)) {
                hook(event, call -> request("usage.player_sheet", event.name(), Map.of()));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            capabilities.add(capability("usage.route", "unavailable", "binding_missing"));
        }
    }

    private void searchHooks() {
        hook(HostEvent.openSearch, call -> search("panel_opened"));
        hook(HostEvent.closeSearch, call -> search("panel_closed"));
    }

    private void search(String signal) {
        String route = lastRoute;
        String category = route == null ? "unknown" : switch (route) {
            case "Track", "AlbumContent", "ArtistContent", "GenreContent", "FolderContent", "PlaylistContent" -> "track";
            case "Album" -> "album";
            case "Artist" -> "artist";
            case "Genre" -> "genre";
            case "CustomFolder", "Folder" -> "folder";
            default -> "unknown";
        };
        observed("usage.search", Map.of("category", category, "signal", signal));
    }

    boolean hook(HostEvent event, Callback callback) {
        String capability = event.label();
        try {
            var target = event.resolve(LOADER);
            hooks.add(WorkshopApi.hookRegistrar().hookMethod(target.getDeclaringClass().getName(), target.getName(),
                    Arrays.stream(target.getParameterTypes()).map(Class::getName).toList(), new MethodHook() {
                        @Override public void after(MethodHookParam call) {
                            if (closed || call.getThrowable() != null || !runtime.collecting()) return;
                            try {
                                callback.accept(call);
                            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                                runtime.observe(capability(capability, "unavailable", "hook_observation_failed"));
                            }
                        }
                    }));
            capabilities.add(capability(capability, "available", "host_hook"));
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            capabilities.add(capability(capability, "unavailable", "hook_binding_failed"));
            return false;
        }
    }

    private void request(String type, String operation, Map<String, String> fields) {
        var data = new LinkedHashMap<>(fields);
        data.put("operation", operation);
        data.put("phase", "requested");
        observed(type, data);
    }

    void observed(String type, Map<String, String> data) {
        runtime.observe(HostObservation.action(type, APP, null, null, data));
    }

    private static Map<String, String> numericArgs(MethodHookParam call, String... keys) {
        var data = new LinkedHashMap<String, String>();
        for (int i = 0; i < keys.length; i++) putScalar(data, keys[i], call.getArgs()[i]);
        return data;
    }

    private static BoundProbe settings() throws ReflectiveOperationException {
        var settings = new PlaybackSettings(LOADER);
        var scalar = bindScalars(settings.scalar);
        return () -> {
            var values = new LinkedHashMap<>(scalar.read());
            putScalar(values, "speed", settings.speed.invoke(settings.controls));
            var properties = settings.exclusive.invoke(settings.config);
            if (properties != null) putScalar(values, "exclusiveConfigured", settings.exclusiveValue.invoke(properties));
            if (settings.order.invoke(settings.config) instanceof List<?> sources) {
                values.put("lyricsRetrievalOrder", String.join(",", sources.stream()
                        .filter(Enum.class::isInstance).map(value -> ((Enum<?>) value).name()).toList()));
            }
            return values;
        };
    }

    private static BoundProbe output() throws ReflectiveOperationException {
        var output = new OutputState(LOADER);
        return () -> {
            var fields = new LinkedHashMap<String, String>();
            String current = (String) output.selected.invoke(output.controls);
            var devices = (List<?>) output.list.invoke(output.controls);
            if (devices != null) fields.put("devices", Integer.toString(devices.size()));
            if (current != null && !current.isBlank()) {
                fields.put("selection", current.equals("follow_system") ? "follow_system" : "specific_device");
                if (devices != null) {
                    for (var item : devices) {
                        if (output.device.isInstance(item) && current.equals(output.deviceId.invoke(item))) {
                            putScalar(fields, "selectedDeviceEnabled", output.available.invoke(item));
                            putScalar(fields, "selectedDeviceFlags", output.flags.invoke(item));
                            break;
                        }
                    }
                }
            }
            var info = output.outputInfo.invoke(output.controls);
            fields.put("streamInfo", info == null ? "not_returned" : "observed");
            if (info != null) {
                int hertz = (int) output.rate.invoke(info);
                int count = (int) output.channels.invoke(info);
                if (hertz > 0) fields.put("outputSampleRateHz", Integer.toString(hertz));
                if (count > 0) fields.put("outputChannels", Integer.toString(count));
                putScalar(fields, "outputBitDepthMode", output.depth.get(info));
            }
            return fields;
        };
    }

    private static BoundProbe audioSource() throws ReflectiveOperationException {
        var source = new AudioSource(LOADER);
        var value = PlaybackState.stateValue(LOADER);
        return () -> {
            var current = value.invoke(source.flow);
            if (current == null) return Map.of("status", "not_returned");
            String typeName = source.kind(current);
            if (!Set.of("Track", "MusicVideo", "Switching", "Error").contains(typeName)) return Map.of("status", "unknown_state");
            var fields = new LinkedHashMap<String, String>();
            fields.put("kind", typeName);
            try {
                var resource = Track.reference(source.trackId(current));
                if (resource != null) fields.put("trackResource", resource);
            } catch (NoSuchMethodException absent) {
                // Some source transition states do not expose a track ID.
            }
            return fields;
        };
    }

    private static BoundProbe ownership() {
        return bindScalars(PlaybackState.ownership(LOADER));
    }

    private static BoundProbe bindScalars(ScalarBindings source) {
        var target = source.getTarget();
        var bindings = source.getBindings();
        return () -> {
            var values = new LinkedHashMap<String, String>();
            for (var entry : bindings.entrySet()) putScalar(values, entry.getKey(), entry.getValue().invoke(target));
            return values;
        };
    }

    private static final class QueueProbe {
        private static final int MAX_ENTRIES = 50_000;
        private final Object flow;
        private final Method value;
        private final Method mode;
        private final Method normal;
        private final Method normalIndex;
        private final Method random;
        private final Method randomIndex;
        private final Method ready;
        private final Method entryId;
        private final Method entryData;
        private final Method mediaId;
        private Object previousState;
        private List<?> previousNormal;
        private List<?> previousRandom;
        private HostObservation.Queue previous;

        QueueProbe() throws ReflectiveOperationException {
            var controller = PlaybackState.controller(LOADER);
            var hooks = new SpwHooks(LOADER);
            flow = hooks.resolve(SpwHooks.QUEUE_FLOW).invoke(controller);
            value = PlaybackState.stateValue(LOADER);
            var layout = hooks.resolve(SpwHooks.QUEUE);
            mode = layout.mode();
            normal = layout.original();
            normalIndex = layout.index();
            random = layout.shuffled();
            randomIndex = layout.shuffledIndex();
            ready = layout.ready();
            entryId = layout.slot();
            entryData = layout.media();
            mediaId = hooks.resolve(SpwHooks.MEDIA_ID);
        }

        HostObservation.Queue read() throws ReflectiveOperationException {
            var current = value.invoke(flow);
            if (current == null) return null;
            if (current == previousState) return previous;
            var first = (List<?>) normal.invoke(current);
            var second = (List<?>) random.invoke(current);
            var normalEntries = previous != null && previousNormal == first ? previous.normal() : entries(first);
            var randomEntries = previous != null && previousRandom == second ? previous.random() : entries(second);
            previous = new HostObservation.Queue(((Enum<?>) mode.invoke(current)).name(), (int) normalIndex.invoke(current),
                    (int) randomIndex.invoke(current), (boolean) ready.invoke(current), normalEntries, randomEntries);
            previousState = current;
            previousNormal = first;
            previousRandom = second;
            return previous;
        }

        private List<HostObservation.Entry> entries(List<?> rows) throws ReflectiveOperationException {
            if (rows.size() > MAX_ENTRIES) throw new IllegalArgumentException("queue snapshot exceeds entry limit");
            var result = new ArrayList<HostObservation.Entry>(rows.size());
            for (var row : rows) {
                var item = entryData.invoke(row);
                result.add(new HostObservation.Entry((int) entryId.invoke(row), Track.reference((String) mediaId.invoke(item))));
            }
            return result;
        }
    }

    static HostObservation capability(String name, String status, String detail) {
        return HostObservation.snapshot("capture.capability", APP, null,
                Map.of("capability", name, "status", status, "detail", detail));
    }

    static void putScalar(Map<String, String> values, String key, Object value) {
        if (value instanceof Enum<?> enumeration) values.put(key, enumeration.name());
        else if (value instanceof Boolean || value instanceof Integer || value instanceof Long) values.put(key, value.toString());
        else if (value instanceof Number number && Double.isFinite(number.doubleValue())) values.put(key, number.toString());
    }

    @Override public void close() {
        closed = true;
        for (var hook : hooks.reversed()) {
            try {
                hook.close();
            } catch (Exception | LinkageError ignored) {
                // The closed flag still prevents this recorder from observing the host.
            }
        }
        hooks.clear();
    }
}
