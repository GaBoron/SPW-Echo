package dev.gaboron.echo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.time.Clock;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

final class EchoRuntime {
    private static final System.Logger LOG = System.getLogger(EchoRuntime.class.getName());
    private static final long LIBRARY_PERIOD_MS = TimeUnit.HOURS.toMillis(6);
    private final ArrayBlockingQueue<Input> inputs = new ArrayBlockingQueue<>(2048);
    private final ArrayBlockingQueue<ExtraInput> extraInputs = new ArrayBlockingQueue<>(256);
    private final ExecutorService snapshots = Executors.newSingleThreadExecutor(r -> daemon(r, "echo-snapshot"));
    private final ExecutorService telemetry = Executors.newSingleThreadExecutor(r -> daemon(r, "echo-telemetry"));
    private final ExecutorService audio = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(1), r -> daemon(r, "echo-audio-tags"), new ThreadPoolExecutor.DiscardOldestPolicy());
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
    private long droppedExtra;
    private long supplementalEpoch;
    private final Snapshot playback = new Snapshot("playback_snapshot");
    private final Snapshot media = new Snapshot("current_media");
    private boolean libraryInFlight;
    private boolean libraryObservationsInFlight;
    private boolean telemetryInFlight;
    private boolean libraryChanged;
    private final Set<String> artworkRequested = new HashSet<>();
    private Map<String, Track> libraryBaseline;
    private String librarySnapshot;
    private Long lastSuccessfulForceUtc;

    interface Host {
        boolean playing();
        Track current();
        CompletionStage<List<Track>> library();
        CompletionStage<String> artwork(String id);
        default CompletionStage<byte[]> coverBytes(String id) { return CompletableFuture.completedFuture(null); }
        default HostListeningCapture.Reader listeningHistory() { return null; }
        default HostObservation.Sample observation() { return null; }
        default HostObservation audio(String resource) { return null; }
        default CompletionStage<List<HostObservation>> libraryObservations() {
            return CompletableFuture.completedFuture(List.of());
        }
    }

    EchoRuntime(Path root, Map<String, String> environment, Host host) {
        this(root, environment, host, () -> "local", () -> "");
    }

    EchoRuntime(Path root, Map<String, String> environment, Host host, Supplier<String> portraitSource,
                Supplier<String> reportMirror) {
        this.root = root;
        this.environment = environment;
        this.host = host;
        reports = host == null ? new ReportService(root, Clock.systemUTC())
                : new ReportService(root, Clock.systemUTC(), ReportResources.withMirror(root, reportMirror),
                        host::coverBytes, portraitSource);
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

    synchronized boolean collecting() {
        return accepting && !closing;
    }

    synchronized long supplementalEpoch() {
        return supplementalEpoch;
    }

    void observe(HostObservation fact) {
        if (fact != null) offerExtra((journal, time) -> journal.record(time, fact));
    }

    private synchronized void offerExtra(BiConsumer<ObservationJournal, Moment> action) {
        if (!collecting()) return;
        if (!extraInputs.offer(new ExtraInput(Moment.now(), action))) droppedExtra++;
        java.util.concurrent.locks.LockSupport.unpark(worker);
    }

    synchronized void libraryChanged() {
        if (collecting()) libraryChanged = true;
    }

    synchronized void onPlaying(boolean playing) {
        playback.cancel();
        media.invalidatePending();
        offer((recorder, time) -> recorder.playing(time, playing, "spw.callback"));
    }

    synchronized void onState(String state) {
        offer((recorder, time) -> recorder.state(time, state));
        if ("Ready".equals(state) && accepting) media.request();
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
        if (accepting) {
            media.request();
            playback.invalidatePending();
        }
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
        telemetry.shutdownNow();
        audio.shutdownNow();
        return done;
    }

    private void run() {
        try {
            var store = new WeekStore(root, ZoneId.systemDefault());
            try (var lease = store.lock()) {
                store.initialize();
                reports.start(store.calendarZone);
                var reader = host == null ? null : host.listeningHistory();
                try (var listens = reader == null ? null : new HostListeningCapture(store, reader)) {
                    record(store, listens);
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
            telemetry.shutdownNow();
            audio.shutdownNow();
        }
    }

    private void record(WeekStore store, HostListeningCapture listens) throws IOException {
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
        var journal = new ObservationJournal(recorder, store);
        var recovery = Recovery.inspect(store);
        boolean enabled = !paused();
        Moment started;
        synchronized (this) {
            accepting = enabled && !closing;
            started = inputs.isEmpty() ? Moment.now() : inputs.peek().time;
            if (!enabled) {
                inputs.clear();
                extraInputs.clear();
            }
        }
        recorder.open(started, enabled, environment);
        recovery.record(recorder, started);
        recorder.notice(started, "capture.capabilities", "echo", null, Map.of(
                "supportRevision", "3", "playback", "state_seek_position_trajectory_activity",
                "library", "requires_library_read", "lyrics", "timeline_features",
                "supplement", "capability_signals_and_separate_queue"));
        flush(store, pending);
        status = enabled ? CaptureStatus.RECORDING : CaptureStatus.PAUSED;
        if (enabled && listens != null) listens.enable(started);
        long checkAt = started.nanos();
        long flushAt = started.nanos();
        long libraryAt = started.nanos();
        long telemetryAt = started.nanos();
        while (!closing || !inputs.isEmpty() || !extraInputs.isEmpty()) {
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
                    playback.request();
                    media.request();
                    libraryInFlight = false;
                    libraryObservationsInFlight = false;
                    telemetryInFlight = false;
                    libraryAt = System.nanoTime();
                }
                input = inputs.poll();
                now = input == null ? Moment.now() : input.time;
            }
            if (lost > 0) {
                recorder.loss(now, lost);
            }
            if (input != null) {
                recorder.clock(input.time);
                input.action.accept(recorder, input.time);
            } else {
                recorder.tick(now);
            }
            if (input == null || inputs.size() < 32) drainExtra(journal, recorder, now);
            if (enabled && !closing && listens != null) listens.poll(Moment.now());
            if (!closing && reports.due(now.utc()) && (listens == null || listens.readyForReports(System.nanoTime()))) {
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
                        extraInputs.clear();
                        droppedExtra = 0;
                        generation++;
                        supplementalEpoch++;
                        playback.request();
                        media.request();
                        libraryInFlight = false;
                        libraryObservationsInFlight = false;
                        telemetryInFlight = false;
                    }
                    if (lost > 0) recorder.loss(now, lost);
                    recorder.coverage(now, requested);
                    if (listens != null) flush(store, pending);
                    journal.reset();
                    enabled = requested;
                    status = enabled ? CaptureStatus.RECORDING : CaptureStatus.PAUSED;
                    if (enabled) {
                        if (listens != null) listens.enable(now);
                        libraryBaseline = null;
                        librarySnapshot = null;
                        libraryAt = clock;
                        telemetryAt = clock;
                    } else if (listens != null) {
                        listens.disable();
                    }
                }
            }
            if (enabled && !closing) {
                refreshPlayback(clock);
                if (clock - telemetryAt >= 0) {
                    refreshTelemetry();
                    telemetryAt = clock + TimeUnit.SECONDS.toNanos(2);
                }
                if (clock - libraryAt >= 0 && requestLibrary()) {
                    libraryAt = clock + TimeUnit.MILLISECONDS.toNanos(LIBRARY_PERIOD_MS);
                } else if (recentLibraryChange(clock, libraryAt) && requestLibrary()) {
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
            if (input == null && !closing && extraInputs.isEmpty()) {
                // Sleep briefly without holding the producer lock or advancing the observation clock.
                java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.SECONDS.toNanos(1));
            }
        }
        recorder.close(Moment.now());
        flush(store, pending);
    }

    private synchronized boolean recentLibraryChange(long now, long libraryAt) {
        return libraryChanged && now - (libraryAt - TimeUnit.MILLISECONDS.toNanos(LIBRARY_PERIOD_MS))
                >= TimeUnit.MINUTES.toNanos(2);
    }

    private void drainExtra(ObservationJournal journal, PlaybackRecorder recorder, Moment now) {
        long lost;
        synchronized (this) {
            lost = droppedExtra;
            droppedExtra = 0;
            if (lost > 0) {
                lost += extraInputs.size();
                extraInputs.clear();
                supplementalEpoch++;
                libraryChanged = true;
            }
        }
        if (lost > 0) {
            journal.reset();
            recorder.notice(now, "coverage.supplement_gap", "echo", null, Map.of("dropped", Long.toString(lost)));
        }
        for (int index = 0; index < 12; index++) {
            var item = extraInputs.poll();
            if (item == null) break;
            try {
                item.action.accept(journal, item.time);
            } catch (UncheckedIOException storageFailure) {
                throw storageFailure;
            } catch (RuntimeException | LinkageError invalidObservation) {
                journal.reset();
                recorder.notice(now, "capture.unavailable", "echo.supplement", null,
                        Map.of("capability", "supplement_writer", "reason", invalidObservation.getClass().getSimpleName()));
            }
        }
    }

    private synchronized void refreshTelemetry() {
        if (closing || telemetryInFlight) return;
        long epoch = generation;
        telemetryInFlight = true;
        telemetry.execute(() -> {
            try {
                var sample = host.observation();
                synchronized (this) {
                    if (epoch == generation && sample != null) offerExtra((journal, time) -> journal.sample(time, sample));
                }
            } catch (RuntimeException | LinkageError failure) {
                supplementalFailure(epoch, "host_snapshot", failure);
            } finally {
                synchronized (this) {
                    if (epoch == generation) telemetryInFlight = false;
                }
            }
        });
    }

    private boolean paused() throws IOException {
        var file = root.resolve("capture-paused");
        try {
            return Files.readString(file).strip().equals("1");
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    private synchronized void refreshPlayback(long now) {
        if (!collecting()) return;
        playback.poll(now, host::playing, (epoch, value) ->
                offer((recorder, time) -> recorder.playing(time, value, "spw.snapshot")));
        media.poll(now, host::current, this::acceptTrack);
    }

    private void acceptTrack(long epoch, Track item) {
        offer((sink, time) -> sink.track(time, item, "spw.snapshot"));
        if (item != null && item.resource() != null) requestAudio(epoch, item.resource());
        if (item != null && !item.id().isEmpty() && artworkRequested.add(item.id())) {
            requestArtwork(epoch, item);
        }
    }

    // All state is guarded by EchoRuntime. Only the host read runs outside the lock.
    private final class Snapshot {
        private static final int MAX_RETRIES = 4;
        private final String capability;
        private long revision;
        private boolean pending = true;
        private boolean inFlight;
        private int failures;
        private long retryAt;

        Snapshot(String capability) {
            this.capability = capability;
        }

        void request() {
            revision++;
            pending = true;
            failures = 0;
        }

        void cancel() {
            revision++;
            pending = false;
        }

        void invalidatePending() {
            if (pending) revision++;
        }

        <T> void poll(long now, Supplier<T> read, BiConsumer<Long, T> accept) {
            if (!pending || inFlight || (failures > 0 && now - retryAt < 0)) return;
            long expected = revision;
            long epoch = generation;
            inFlight = true;
            snapshots.execute(() -> {
                synchronized (EchoRuntime.this) {
                    if (!current(epoch, expected)) {
                        inFlight = false;
                        return;
                    }
                }
                T value;
                try {
                    value = read.get();
                } catch (RuntimeException | LinkageError failure) {
                    synchronized (EchoRuntime.this) {
                        inFlight = false;
                        if (!current(epoch, expected)) return;
                        failed(epoch, failure);
                    }
                    return;
                }
                synchronized (EchoRuntime.this) {
                    inFlight = false;
                    if (!current(epoch, expected)) return;
                    pending = false;
                    accept.accept(epoch, value);
                }
            });
        }

        private boolean current(long epoch, long expected) {
            return collecting() && epoch == generation && expected == revision;
        }

        private void failed(long epoch, Throwable failure) {
            if (++failures == 1) {
                unavailable(epoch, capability, failure);
                if (this == media) {
                    offer((sink, time) -> sink.track(time, null, "echo.identity_pending"));
                }
            }
            pending = failures <= MAX_RETRIES;
            if (pending) retryAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(1L << (failures - 1));
        }
    }

    private void requestAudio(long epoch, String resource) {
        audio.execute(() -> {
            try {
                var evidence = host.audio(resource);
                synchronized (this) {
                    if (epoch == generation) observe(evidence);
                }
            } catch (RuntimeException | LinkageError failure) {
                supplementalFailure(epoch, "audio_tags", failure);
            }
        });
    }

    private synchronized void supplementalFailure(long epoch, String capability, Throwable failure) {
        if (epoch != generation) return;
        observe(HostObservation.snapshot("capture.unavailable", "echo.supplement", null,
                Map.of("capability", capability, "reason", failure.getClass().getSimpleName())));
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
        libraryChanged = false;
        snapshots.execute(() -> {
            try {
                host.library().whenComplete((items, failure) -> {
                    synchronized (this) {
                        if (epoch != generation) return;
                        libraryInFlight = false;
                        if (failure == null) {
                            offer((recorder, time) -> library(recorder, time, items));
                            requestLibraryObservations(epoch);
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

    private synchronized void requestLibraryObservations(long epoch) {
        if (closing || libraryObservationsInFlight) return;
        libraryObservationsInFlight = true;
        try {
            host.libraryObservations().whenComplete((facts, failure) -> {
                synchronized (this) {
                    if (epoch != generation) return;
                    libraryObservationsInFlight = false;
                    if (failure != null) {
                        supplementalFailure(epoch, "playlist_snapshot", failure);
                    } else if (!facts.isEmpty()) {
                        offerExtra((journal, time) -> facts.forEach(fact -> journal.record(time, fact)));
                    }
                }
            });
        } catch (RuntimeException | LinkageError failure) {
            libraryObservationsInFlight = false;
            supplementalFailure(epoch, "playlist_snapshot", failure);
        }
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
            } else if (!track.equals(before)) {
                var names = new TreeSet<>(before.fields().keySet());
                names.addAll(track.fields().keySet());
                names.removeIf(name -> Objects.equals(before.fields().get(name), track.fields().get(name)));
                // A missing enrichment result only changes coverage, not the underlying metadata.
                if (before.fields().containsKey("audioFieldsSource") != track.fields().containsKey("audioFieldsSource")) {
                    names.removeIf(name -> !before.fields().containsKey(name) || !track.fields().containsKey(name));
                }
                if (!Objects.equals(before.location(), track.location())) names.add("locationFingerprint");
                if (!names.isEmpty()) {
                    recorder.rawObservation(time, HostObservation.action("library.track_changed", "spw.library", key, batch,
                            Map.of("fields", String.join(",", names))));
                }
                String oldFavorite = before.fields().get("favorite");
                String favorite = track.fields().get("favorite");
                if (oldFavorite != null && favorite != null && !favorite.equals(oldFavorite)) {
                    recorder.rawObservation(time, HostObservation.action("library.favorite_changed", "spw.library", key,
                            batch, Map.of("previous", oldFavorite, "value", favorite)));
                }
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
    private record ExtraInput(Moment time, BiConsumer<ObservationJournal, Moment> action) {}
}
