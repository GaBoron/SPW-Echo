package dev.gaboron.echo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.time.Clock;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;

final class EchoRuntime {
    private static final System.Logger LOG = System.getLogger(EchoRuntime.class.getName());
    private static final long LIBRARY_PERIOD_MS = TimeUnit.HOURS.toMillis(6);
    private final ArrayBlockingQueue<Input> inputs = new ArrayBlockingQueue<>(2048);
    private final ExecutorService snapshots = Executors.newSingleThreadExecutor(r -> daemon(r, "echo-snapshot"));
    private final Thread worker;
    private final Path root;
    private final Map<String, String> environment;
    private final Host host;
    private final ReportService reports;
    private final CompletableFuture<Void> done = new CompletableFuture<>();
    private volatile CaptureStatus status = CaptureStatus.STARTING;
    private volatile boolean closing;
    private boolean started;
    private boolean accepting;
    private long generation;
    private long dropped;
    private long stateRevision;
    private long trackRevision;
    private long refreshedTrack;
    private boolean trackRefreshInFlight;
    private boolean libraryInFlight;
    private final Set<String> artworkRequested = new HashSet<>();
    private Map<String, Track> libraryBaseline;
    private String librarySnapshot;
    private Long lastSuccessfulForceUtc;

    interface Host {
        boolean playing();
        Track current();
        CompletionStage<List<Track>> library();
        CompletionStage<String> artwork(String id);
    }

    EchoRuntime(Path root, Map<String, String> environment, Host host) {
        this.root = root;
        this.environment = environment;
        this.host = host;
        reports = new ReportService(root, Clock.systemUTC());
        worker = daemon(this::run, "echo-writer");
    }

    CaptureStatus status() {
        return status;
    }

    ReportService reports() {
        return reports;
    }

    synchronized void start() {
        if (closing) return;
        started = true;
        accepting = true;
        worker.start();
    }

    synchronized void offer(BiConsumer<PlaybackRecorder, Moment> action) {
        if (closing || !accepting) return;
        if (!inputs.offer(new Input(Moment.now(), action))) dropped++;
        java.util.concurrent.locks.LockSupport.unpark(worker);
    }

    synchronized void onPlaying(boolean playing) {
        stateRevision++;
        offer((recorder, time) -> recorder.playing(time, playing, "spw.callback"));
    }

    synchronized void onState(String state) {
        offer((recorder, time) -> recorder.state(time, state));
        if ("Ready".equals(state) && accepting) trackRevision++;
    }

    synchronized void onMedia(java.util.function.Supplier<Track> conversion) {
        offer((recorder, time) -> {
            Track item = conversion.get();
            recorder.lyricsMedia(time, item);
            if (item.resource() != null && recorder.resource() != null && !item.resource().equals(recorder.resource())) {
                // Confirmation is asynchronous. Leave this part unattributed instead of assigning it to the old item.
                recorder.track(time, null, "echo.identity_pending");
            }
        });
        if (accepting) trackRevision++;
    }

    CompletableFuture<Void> stop() {
        synchronized (this) {
            closing = true;
            accepting = false;
            if (!started) {
                status = CaptureStatus.STOPPED;
                reports.close();
                done.complete(null);
            }
        }
        java.util.concurrent.locks.LockSupport.unpark(worker);
        snapshots.shutdownNow();
        return done;
    }

    private void run() {
        try {
            var store = new WeekStore(root, ZoneId.systemDefault());
            try (var lease = store.lock()) {
                store.initialize();
                reports.start(store.calendarZone);
                try {
                    record(store);
                } finally {
                    reports.close();
                }
            }
            status = CaptureStatus.STOPPED;
            done.complete(null);
        } catch (IOException | RuntimeException failure) {
            status = CaptureStatus.FAILED;
            LOG.log(System.Logger.Level.ERROR, "Echo recording stopped: " + failure, failure);
            done.completeExceptionally(failure);
        } finally {
            reports.close();
            synchronized (this) {
                accepting = false;
            }
            snapshots.shutdownNow();
        }
    }

    private void record(WeekStore store) throws IOException {
        var pending = new ArrayList<EchoEvent>(WeekStore.BATCH_SIZE);
        var recorder = new PlaybackRecorder(store, event -> {
            pending.add(event);
            if (pending.size() >= WeekStore.BATCH_SIZE) {
                try {
                    flush(store, pending);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }
        });
        var recovery = Recovery.inspect(store);
        boolean enabled = !paused();
        Moment started;
        synchronized (this) {
            accepting = enabled && !closing;
            started = inputs.isEmpty() ? Moment.now() : inputs.peek().time;
            if (!enabled) inputs.clear();
        }
        recorder.open(started, enabled, environment);
        recovery.record(recorder, started);
        recorder.notice(started, "capture.capabilities", "echo", null, Map.of(
                "supportRevision", "2", "playback", "state_seek_position_trajectory_activity",
                "library", "requires_library_read", "lyrics", "timeline_features",
                "unavailable", "playback_actions,source_context,queue,playlists,search,audio_settings,window_events"));
        flush(store, pending);
        status = enabled ? CaptureStatus.RECORDING : CaptureStatus.PAUSED;
        if (enabled && !closing) initializePlayback();
        long checkAt = started.nanos();
        long flushAt = started.nanos();
        long libraryAt = started.nanos();
        while (!closing || !inputs.isEmpty()) {
            Input input;
            long lost;
            Moment now;
            synchronized (this) {
                lost = dropped;
                dropped = 0;
                if (lost > 0) {
                    lost += inputs.size();
                    inputs.clear();
                    generation++;
                    trackRefreshInFlight = false;
                    libraryInFlight = false;
                    libraryAt = System.nanoTime();
                }
                input = inputs.poll();
                now = input == null ? Moment.now() : input.time;
            }
            if (lost > 0) {
                recorder.loss(now, lost);
                if (!closing) initializePlayback();
            }
            if (input != null) {
                recorder.clock(input.time);
                input.action.accept(recorder, input.time);
            } else {
                recorder.tick(now);
            }
            if (!closing && reports.due(now.utc())) {
                recorder.checkpointForReport(now);
                flush(store, pending);
                reports.prepare(store, now.utc());
            }
            long clock = System.nanoTime();
            if (!closing && clock - checkAt >= TimeUnit.SECONDS.toNanos(2)) {
                checkAt = clock;
                boolean requested = !paused();
                if (requested != enabled) {
                    synchronized (this) {
                        now = Moment.now();
                        accepting = requested && !closing;
                        lost = inputs.size();
                        inputs.clear();
                        generation++;
                        trackRefreshInFlight = false;
                        libraryInFlight = false;
                    }
                    if (lost > 0) recorder.loss(now, lost);
                    recorder.coverage(now, requested);
                    enabled = requested;
                    status = enabled ? CaptureStatus.RECORDING : CaptureStatus.PAUSED;
                    if (enabled) {
                        initializePlayback();
                        libraryBaseline = null;
                        librarySnapshot = null;
                        libraryAt = clock;
                    }
                }
            }
            if (enabled && !closing) {
                refreshTrack();
                if (clock - libraryAt >= 0 && requestLibrary()) {
                    libraryAt = clock + TimeUnit.MILLISECONDS.toNanos(LIBRARY_PERIOD_MS);
                }
            }
            if (clock - flushAt >= TimeUnit.SECONDS.toNanos(3)) {
                if (!pending.isEmpty() && pending.size() < WeekStore.BATCH_SIZE - 1 && lastSuccessfulForceUtc != null) {
                    recorder.notice(now, "storage.commit_anchor", "echo", null,
                            Map.of("previousForceUtc", Long.toString(lastSuccessfulForceUtc)));
                }
                flush(store, pending);
                flushAt = clock;
            }
            if (input == null && !closing) {
                // Sleep briefly without holding the producer lock or advancing the observation clock.
                java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.SECONDS.toNanos(1));
            }
        }
        recorder.close(Moment.now());
        flush(store, pending);
    }

    private boolean paused() throws IOException {
        var file = root.resolve("capture-paused");
        try {
            return Files.readString(file).strip().equals("1");
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    private synchronized void initializePlayback() {
        if (closing) return;
        long revision = stateRevision;
        long epoch = generation;
        trackRevision++;
        snapshots.execute(() -> {
            try {
                boolean value = host.playing();
                synchronized (this) {
                    if (revision == stateRevision && epoch == generation) {
                        offer((recorder, time) -> recorder.playing(time, value, "spw.snapshot"));
                    }
                }
            } catch (RuntimeException | LinkageError failure) {
                unavailable(epoch, "playback_snapshot", failure);
            }
        });
    }

    private synchronized void refreshTrack() {
        if (closing || trackRefreshInFlight || refreshedTrack == trackRevision) return;
        long revision = trackRevision;
        long epoch = generation;
        refreshedTrack = revision;
        trackRefreshInFlight = true;
        snapshots.execute(() -> {
            try {
                Track item = host.current();
                synchronized (this) {
                    if (epoch == generation && revision == trackRevision) {
                        offer((sink, time) -> sink.track(time, item, "spw.snapshot"));
                        if (item != null && !item.id().isEmpty() && artworkRequested.add(item.id())) {
                            requestArtwork(epoch, item);
                        }
                    }
                }
            } catch (RuntimeException | LinkageError failure) {
                unavailable(epoch, "current_media", failure);
            } finally {
                synchronized (this) {
                    if (epoch == generation) trackRefreshInFlight = false;
                }
            }
        });
    }

    private void requestArtwork(long epoch, Track item) {
        snapshots.execute(() -> {
            try {
                host.artwork(item.id()).whenComplete((fingerprint, failure) -> {
                    synchronized (this) {
                        if (epoch != generation || closing) return;
                        if (failure != null) {
                            artworkRequested.remove(item.id());
                            unavailable(epoch, "artwork", failure);
                            return;
                        }
                        offer((recorder, time) -> recorder.artwork(time, item, fingerprint));
                    }
                });
            } catch (RuntimeException | LinkageError failure) {
                synchronized (this) {
                    artworkRequested.remove(item.id());
                    unavailable(epoch, "artwork", failure);
                }
            }
        });
    }

    private synchronized boolean requestLibrary() {
        if (closing || libraryInFlight) return false;
        long epoch = generation;
        libraryInFlight = true;
        snapshots.execute(() -> {
            try {
                host.library().whenComplete((items, failure) -> {
                    synchronized (this) {
                        if (epoch != generation) return;
                        libraryInFlight = false;
                        if (failure == null) {
                            offer((recorder, time) -> library(recorder, time, items));
                        } else {
                            unavailable(epoch, "library", failure);
                        }
                    }
                });
            } catch (RuntimeException | LinkageError failure) {
                synchronized (this) {
                    if (epoch == generation) libraryInFlight = false;
                }
                unavailable(epoch, "library", failure);
            }
        });
        return true;
    }

    private synchronized void unavailable(long epoch, String capability, Throwable failure) {
        if (epoch != generation) return;
        Throwable cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
        offer((recorder, time) -> recorder.notice(time, "capture.unavailable", "echo", null,
                Map.of("capability", capability, "reason", cause.getClass().getSimpleName())));
    }

    private void library(PlaybackRecorder recorder, Moment time, List<Track> items) {
        var observed = items.stream().filter(item -> item.resource() != null)
                .collect(Collectors.toMap(Track::resource, item -> item, (first, last) -> last, LinkedHashMap::new));
        String batch = UUID.randomUUID().toString();
        recorder.notice(time, "library.begin", "spw.library", batch, Map.of(
                "mode", libraryBaseline == null ? "baseline" : "comparison",
                "size", Integer.toString(observed.size())));
        observed.forEach((key, track) -> {
            Track before = libraryBaseline == null ? null : libraryBaseline.get(key);
            if (!track.equals(before)) recorder.snapshot(time, track, "spw.library");
            if (before == null) {
                recorder.libraryMembership(time, key, libraryBaseline == null ? "library.present" : "library.observed_added", batch);
            }
        });
        if (libraryBaseline != null) {
            for (var item : libraryBaseline.keySet()) {
                if (!observed.containsKey(item)) recorder.libraryMembership(time, item, "library.observed_removed", batch);
            }
        }
        recorder.notice(time, "library.complete", "spw.library", batch,
                librarySnapshot == null ? Map.of() : Map.of("previousSnapshot", librarySnapshot));
        libraryBaseline = observed;
        librarySnapshot = batch;
    }

    private void flush(WeekStore store, List<EchoEvent> pending) throws IOException {
        if (pending.isEmpty()) return;
        store.append(pending);
        lastSuccessfulForceUtc = System.currentTimeMillis();
        pending.clear();
    }

    private static Thread daemon(Runnable action, String name) {
        var thread = new Thread(action, name);
        thread.setDaemon(true);
        return thread;
    }

    private record Input(Moment time, BiConsumer<PlaybackRecorder, Moment> action) {}
}
