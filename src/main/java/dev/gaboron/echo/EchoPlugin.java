package dev.gaboron.echo;

import com.xuncorp.spw.workshop.api.*;
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem;
import dev.gaboron.echo.sidebar.EchoSidebar;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

public final class EchoPlugin extends SpwPlugin {
    static volatile EchoRuntime active;
    private static CompletableFuture<Void> previousStop = CompletableFuture.completedFuture(null);
    private EchoRuntime runtime;
    private Thread shutdownHook;
    private EchoSidebar sidebar;
    private volatile NativePlaybackCapture nativePlayback;
    private volatile NativeLibraryCapture nativeLibrary;

    public EchoPlugin(PluginContext context) {
        super(context);
    }

    @Override
    public void start() {
        synchronized (EchoPlugin.class) {
            var context = getPluginContext();
            var dataDirectory = EchoPaths.defaultDirectory();
            var audioTags = new AudioFileFacts(WorkshopApi.class.getClassLoader());
            runtime = new EchoRuntime(dataDirectory, Map.of(
                    "spwVersion", context.getSpwVersion(), "echoVersion", context.getPluginVersion(),
                    "channel", context.getSpwChannel().name(), "os", System.getProperty("os.name"),
                    "api", "0.1.0-dev24"), new EchoRuntime.Host() {
                @Override public boolean playing() {
                    return WorkshopApi.playback().isPlaying();
                }

                @Override public Track current() {
                    var item = WorkshopApi.playback().getCurrentMediaItem();
                    return item == null ? null : track(item, false);
                }

                @Override public CompletionStage<List<Track>> library() {
                    return WorkshopApi.library().getAllTracks().thenApplyAsync(
                            items -> items.stream().map(item -> track(item, false)).toList()).thenCompose(items -> {
                                var nativeView = nativeLibrary;
                                return nativeView == null ? CompletableFuture.completedFuture(items) : nativeView.enrich(items);
                            });
                }

                @Override public CompletionStage<List<HostObservation>> libraryObservations() {
                    var nativeView = nativeLibrary;
                    return nativeView == null ? CompletableFuture.completedFuture(List.of()) : nativeView.playlistFacts();
                }

                @Override public HostObservation.Sample observation() {
                    var capture = nativePlayback;
                    return capture == null ? null : capture.sample();
                }

                @Override public HostObservation audio(String resource) {
                    var item = WorkshopApi.playback().getCurrentMediaItem();
                    if (item == null || !resource.equals(track(item, true).resource())) return null;
                    return audioTags.read(resource, item.getPath());
                }

                @Override public CompletionStage<String> artwork(String id) {
                    return WorkshopApi.library().getCoverById(id).thenApplyAsync(
                            bytes -> bytes == null ? null : Track.fingerprint(bytes));
                }

                @Override public CompletionStage<byte[]> coverBytes(String id) {
                    return WorkshopApi.library().getCoverById(id).thenApplyAsync(ReportImageCodec::standardImage);
                }

                @Override public HostListeningCapture.Reader listeningHistory() {
                    var database = SpwListeningHistory.windowsDatabase();
                    if (database == null) return null;
                    return (from, until) -> WorkshopApi.manager().isPermissionGranted(PluginPermission.LIBRARY_READ)
                            ? SpwListeningHistory.read(database, from, until) : null;
                }
            }, reportSetting("report_portrait_source", "netease", "local"),
                    reportSetting("report_resource_mirror", "", ""));
            nativePlayback = new NativePlaybackCapture(context.getSpwVersion(), runtime);
            nativeLibrary = new NativeLibraryCapture(context.getSpwVersion(), runtime, nativePlayback);
            var next = runtime;
            previousStop.handle((ignored, error) -> {
                synchronized (EchoPlugin.class) {
                    if (runtime == next) {
                        next.start();
                        active = next;
                    }
                }
                return null;
            });
            shutdownHook = new Thread(() -> {
                try {
                    next.stop().get(4, TimeUnit.SECONDS);
                } catch (Exception problem) {
                    System.getLogger(EchoPlugin.class.getName()).log(System.Logger.Level.WARNING,
                            "Echo shutdown flush did not complete", problem);
                }
            }, "echo-shutdown");
            Runtime.getRuntime().addShutdownHook(shutdownHook);
            sidebar = EchoSidebar.install(context.getSpwVersion(), context.getPluginId(), dataDirectory,
                    next::status, next.reports());
        }
    }

    private static Supplier<String> reportSetting(String key, String defaultValue, String fallback) {
        try {
            var config = WorkshopApi.manager().createConfigManager().getConfig("echo.json");
            return () -> {
                try {
                    config.reload();
                    var value = config.get(key, defaultValue);
                    return value == null ? defaultValue : value;
                } catch (RuntimeException | LinkageError failure) {
                    return fallback;
                }
            };
        } catch (RuntimeException | LinkageError failure) {
            return () -> fallback;
        }
    }

    @Override
    public void stop() {
        synchronized (EchoPlugin.class) {
            if (runtime == null) return;
            if (sidebar != null) {
                sidebar.close();
                sidebar = null;
            }
            if (active == runtime) active = null;
            if (nativePlayback != null) nativePlayback.close();
            if (nativeLibrary != null) nativeLibrary.close();
            nativePlayback = null;
            nativeLibrary = null;
            previousStop = CompletableFuture.allOf(previousStop.handle((ignored, error) -> null), runtime.stop());
            runtime = null;
            // Keep the hook registered until the asynchronous close has finished.
            var hook = shutdownHook;
            previousStop.whenComplete((ignored, error) -> {
                try {
                    Runtime.getRuntime().removeShutdownHook(hook);
                } catch (IllegalStateException ignoredAtShutdown) {
                    // The hook is running or about to run.
                }
            });
        }
    }

    static Track track(MediaItem item, boolean lightweight) {
        var fields = new LinkedHashMap<String, String>();
        put(fields, "title", item.getTitle());
        put(fields, "artistsRaw", item.getArtist());
        put(fields, "album", item.getAlbum());
        put(fields, "albumArtistsRaw", item.getAlbumArtist());
        if (!lightweight) {
            put(fields, "genreRaw", item.getGenre());
            if (item.getYear() != 0) fields.put("year", Integer.toString(item.getYear()));
            if (item.getNumber() != 0) fields.put("discTrackNumber", Integer.toString(item.getNumber()));
            if (item.getDuration() > 0) fields.put("durationMs", Long.toString(item.getDuration()));
            fields.put("favorite", Boolean.toString(item.isFavorite()));
            fields.put("readable", Boolean.toString(item.getReadable()));
        }
        return new Track(item.getId(), Track.fingerprint(item.getPath()), Map.copyOf(fields));
    }

    private static void put(Map<String, String> fields, String key, String value) {
        if (!value.isEmpty() && !value.matches("(?s)([A-Za-z]:[\\\\/]|\\\\\\\\|file:).*")) {
            fields.put(key, value.substring(0, Math.min(value.length(), 4096)));
        }
    }

}
