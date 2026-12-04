package dev.gaboron.echo;

import com.xuncorp.spw.workshop.api.PluginPermission;
import com.xuncorp.spw.workshop.api.WorkshopApi;
import com.xuncorp.spw.workshop.api.hook.HookHandle;
import com.xuncorp.spw.workshop.api.hook.MethodHook;
import com.xuncorp.spw.workshop.api.hook.MethodHookParam;

import java.lang.reflect.Method;
import java.util.*;

/** Read-only bindings for the SPW 1.20.0 playback implementation. */
final class NativePlaybackCapture implements AutoCloseable {
    private static final String SERVICE = "com.xuncorp.voxzen.service.PlaybackService";
    private static final String CONTROLLER = "com.xuncorp.voxzen.service.PlaybackController";
    private static final String CONFIG = "com.xuncorp.voxzen.util.AppConfig";
    private static final String NAV = "com.xuncorp.voxzen.ui.navigation.Navigator";
    private static final String ROUTE = "com.xuncorp.voxzen.ui.navigation.ScreenRoute";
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
            if (!"1.20.0".equals(version)) {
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
        for (String action : List.of("play", "pause", "next", "previous", "prepare", "clearPlaybackQueue")) {
            hook(SERVICE, action, call -> request("player.command", action, Map.of()));
        }
        hook(SERVICE, "playMusicAt", call -> request("player.command", "select_index",
                numericArgs(call, "index", "startPlaying")), int.class, boolean.class);
        hook(SERVICE, "moveMediaItem", call -> request("queue.command", "move",
                numericArgs(call, "fromIndex", "toIndex")), int.class, int.class);
        hook(SERVICE, "setPlaybackQueue", call -> request("queue.command", "replace",
                Map.of("size", Integer.toString(((List<?>) call.getArgs()[0]).size()),
                        "index", call.getArgs()[1].toString())), List.class, int.class);
        try {
            var media = type("com.xuncorp.pisces.PiscesMediaItem");
            var items = java.lang.reflect.Array.newInstance(media, 0).getClass();
            var continuation = type("kotlin.coroutines.Continuation");
            hook(SERVICE, "addToPlay", call -> request("queue.command", "append", Map.of("size", "1")), media);
            hook(SERVICE, "removeMediaItems", call -> request("queue.command", "remove_tracks", Map.of("size",
                    Integer.toString(java.lang.reflect.Array.getLength(call.getArgs()[0])))), items);
            hook(SERVICE, "addToPlayNext", call -> request("queue.command", "add_next", Map.of("size",
                    Integer.toString(java.lang.reflect.Array.getLength(call.getArgs()[1])))),
                    type("androidx.compose.ui.\u0165$\u037f"), items);
            hook(SERVICE, "selectQueueEntry$Voxzen_composeApp",
                    call -> request("player.command", "select_entry", Map.of()), String.class, continuation);
            hook(SERVICE, "moveQueueEntryBefore$Voxzen_composeApp",
                    call -> request("queue.command", "move_entry", Map.of()), String.class, String.class, continuation);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            capabilities.add(capability("queue.extended_commands", "unavailable", "binding_missing"));
        }
        hook(CONTROLLER, "changePlaybackMode", call -> request("queue.command", "cycle_mode", Map.of()));
        hook(CONTROLLER, "releaseAudioEngine", call -> request("player.command", "release_audio_engine", Map.of()));
        hook(CONTROLLER, "stop", call -> request("player.command", "stop", Map.of()));
        for (String method : List.of("changeVolume", "changeSpeed", "changeGain")) {
            hook(CONTROLLER, method, call -> request("settings.command", method, numericArgs(call, "value")), float.class);
        }
        for (String method : List.of("changeAutoMixEnabled", "changeSingingEnabled$Voxzen_composeApp")) {
            hook(CONTROLLER, method, call -> request("settings.command", method, numericArgs(call, "enabled")), boolean.class);
        }
        hook(CONTROLLER, "changeDevice", call -> request("output.command", "select_device", Map.of()), String.class);
        hook("androidx.compose.ui.\u0430", "\u037f", call ->
                request("player.source_context", "play_selected_tracks", Map.of("surface", "track_context_menu")), Set.class);
        hook(CONFIG, "updatePlaybackScreenLyricsVisible", call -> request("usage.lyrics", "playback_panel",
                numericArgs(call, "visible")), boolean.class);
        hook(CONFIG, "setDesktopLyrics", call -> request("usage.lyrics", "desktop_panel",
                numericArgs(call, "visible")), boolean.class);
        hook(CONFIG, "updateMainWindowVisible", call -> request("usage.window", "visibility",
                numericArgs(call, "visible")), boolean.class);
    }

    private void navigationHooks() {
        try {
            var navigator = type(NAV);
            var route = type(ROUTE);
            var stack = navigator.getMethod("getNavBackStack");
            for (String action : List.of("navigate", "replace", "back", "forward")) {
                hook(NAV, action, call -> {
                    var pages = (List<?>) stack.invoke(call.getThisObject());
                    if (pages.isEmpty()) return;
                    String page = pages.getLast().getClass().getSimpleName();
                    lastRoute = ROUTES.contains(page) ? page : null;
                    if (lastRoute != null) observed("usage.route", Map.of("page", page, "navigation", action));
                }, action.equals("navigate") || action.equals("replace") ? new Class<?>[]{route} : new Class<?>[0]);
            }
            for (String action : List.of("expandPlayer", "collapsePlayer")) {
                hook(NAV, action, call -> request("usage.player_sheet", action, Map.of()));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            capabilities.add(capability("usage.route", "unavailable", "binding_missing"));
        }
    }

    private void searchHooks() {
        String search = "com.xuncorp.voxzen.ui.component.\u0790";
        try {
            var state = type("androidx.compose.runtime.MutableState");
            var field = type("androidx.compose.foundation.text.input.TextFieldState");
            hook(search, "\u0529", call -> search("panel_opened"), state);
            // This host callback clears the field and closes its bar. The field is never read by Echo.
            hook(search, "\u0528", call -> search("panel_closed"), field, state);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            capabilities.add(capability("usage.search_panel", "unavailable", "binding_missing"));
        }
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

    boolean hook(String owner, String name, Callback callback, Class<?>... parameters) {
        String capability = owner.substring(owner.lastIndexOf('.') + 1) + "." + name;
        try {
            type(owner).getDeclaredMethod(name, parameters);
            hooks.add(WorkshopApi.hookRegistrar().hookMethod(owner, name,
                    Arrays.stream(parameters).map(Class::getName).toList(), new MethodHook() {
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
        var config = instance(CONFIG);
        var controls = instance(CONTROLLER);
        var scalar = bindScalars(config, Map.ofEntries(
                Map.entry("volume", "getVolume"), Map.entry("replayGainEnabled", "getVolumeBalance"),
                Map.entry("autoMixEnabled", "getMorvaniumAutoMix"), Map.entry("powerSaving", "getPowerSaving"),
                Map.entry("engineMode", "getPlayerMode"), Map.entry("mainWindowVisible", "getMainWindowVisible"),
                Map.entry("desktopLyrics", "getDesktopLyrics"), Map.entry("playerLyrics", "getPlaybackScreenLyricsVisible"),
                Map.entry("playerLyricsSubText", "getShowPlayerLyricsSubText"),
                Map.entry("desktopLyricsSubText", "getShowDesktopLyricsSubText"),
                Map.entry("romanizationMode", "getLyricsRomanizationMode")));
        var speed = controls.getClass().getMethod("getPlaybackSpeed");
        var order = config.getClass().getMethod("getLyricsRetrievalOrder");
        var exclusive = config.getClass().getMethod("getExclusiveProperties");
        var exclusiveValue = exclusive.getReturnType().getMethod("\u037f");
        return () -> {
            var values = new LinkedHashMap<>(scalar.read());
            putScalar(values, "speed", speed.invoke(controls));
            var properties = exclusive.invoke(config);
            if (properties != null) putScalar(values, "exclusiveConfigured", exclusiveValue.invoke(properties));
            if (order.invoke(config) instanceof List<?> sources) {
                values.put("lyricsRetrievalOrder", String.join(",", sources.stream()
                        .filter(Enum.class::isInstance).map(value -> ((Enum<?>) value).name()).toList()));
            }
            return values;
        };
    }

    private static BoundProbe output() throws ReflectiveOperationException {
        var controls = instance(CONTROLLER);
        var selected = controls.getClass().getMethod("getCurrentDeviceId");
        var list = controls.getClass().getMethod("getOutputDevices");
        var outputInfo = controls.getClass().getMethod("getPiscesInfo");
        var device = type("com.xuncorp.pisces.PiscesPlayer$\u052e");
        var deviceId = device.getMethod("\u037f");
        var available = device.getMethod("\u052a");
        var flags = device.getMethod("\u052c");
        var infoType = outputInfo.getReturnType();
        var rate = infoType.getMethod("\u037f");
        var channels = infoType.getMethod("\u0528");
        var depth = infoType.getDeclaredField("\u052b");
        if (!depth.trySetAccessible()) throw new IllegalAccessException("output bit depth");
        return () -> {
            var fields = new LinkedHashMap<String, String>();
            String current = (String) selected.invoke(controls);
            var devices = (List<?>) list.invoke(controls);
            if (devices != null) fields.put("devices", Integer.toString(devices.size()));
            if (current != null && !current.isBlank()) {
                fields.put("selection", current.equals("follow_system") ? "follow_system" : "specific_device");
                if (devices != null) {
                    for (var item : devices) {
                        if (device.isInstance(item) && current.equals(deviceId.invoke(item))) {
                            putScalar(fields, "selectedDeviceEnabled", available.invoke(item));
                            putScalar(fields, "selectedDeviceFlags", flags.invoke(item));
                            break;
                        }
                    }
                }
            }
            var info = outputInfo.invoke(controls);
            fields.put("streamInfo", info == null ? "not_returned" : "observed");
            if (info != null) {
                int hertz = (int) rate.invoke(info);
                int count = (int) channels.invoke(info);
                if (hertz > 0) fields.put("outputSampleRateHz", Integer.toString(hertz));
                if (count > 0) fields.put("outputChannels", Integer.toString(count));
                putScalar(fields, "outputBitDepthMode", depth.get(info));
            }
            return fields;
        };
    }

    private static BoundProbe audioSource() throws ReflectiveOperationException {
        var monitor = instance("com.xuncorp.voxzen.service.PlaybackAudioSourceMonitor");
        var flow = monitor.getClass().getMethod("getState").invoke(monitor);
        var value = stateValue();
        return () -> {
            var current = value.invoke(flow);
            if (current == null) return Map.of("status", "not_returned");
            String typeName = current.getClass().getSimpleName();
            if (!Set.of("Track", "MusicVideo", "Switching", "Error").contains(typeName)) return Map.of("status", "unknown_state");
            var fields = new LinkedHashMap<String, String>();
            fields.put("kind", typeName);
            try {
                var resource = Track.reference((String) current.getClass().getMethod("getTrackId").invoke(current));
                if (resource != null) fields.put("trackResource", resource);
            } catch (NoSuchMethodException absent) {
                // Some source transition states do not expose a track ID.
            }
            return fields;
        };
    }

    private static BoundProbe ownership() throws ReflectiveOperationException {
        return bindScalars(instance("com.xuncorp.voxzen.service.realtime.PlaybackOwnership"),
                Map.of("role", "getCurrentRole"));
    }

    private static BoundProbe bindScalars(Object target, Map<String, String> getters) throws ReflectiveOperationException {
        var bindings = new LinkedHashMap<String, Method>();
        for (var entry : getters.entrySet()) {
            try {
                bindings.put(entry.getKey(), target.getClass().getMethod(entry.getValue()));
            } catch (NoSuchMethodException absent) {
                // Optional fields can be missing independently.
            }
        }
        if (bindings.isEmpty()) throw new NoSuchMethodException(target.getClass().getName());
        return () -> {
            var values = new LinkedHashMap<String, String>();
            for (var entry : bindings.entrySet()) putScalar(values, entry.getKey(), entry.getValue().invoke(target));
            return values;
        };
    }

    private static Method stateValue() throws ReflectiveOperationException {
        return type("kotlinx.coroutines.flow.StateFlow").getMethod("getValue");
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
            var controller = instance(CONTROLLER);
            flow = controller.getClass().getMethod("getPlaybackQueueState").invoke(controller);
            value = stateValue();
            var state = type("androidx.compose.ui.\u0f4b");
            mode = state.getMethod("\u037f");
            normal = state.getMethod("\u0528");
            normalIndex = state.getMethod("\u0529");
            random = state.getMethod("\u052a");
            randomIndex = state.getMethod("\u052b");
            ready = state.getMethod("\u052c");
            var entry = type("androidx.compose.ui.\u0166");
            entryId = entry.getMethod("\u037f");
            entryData = entry.getMethod("\u0528");
            mediaId = type("com.xuncorp.pisces.PiscesMediaItem").getMethod("\u037f");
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

    static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, LOADER);
    }

    static Object instance(String name) throws ReflectiveOperationException {
        return type(name).getField("INSTANCE").get(null);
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
