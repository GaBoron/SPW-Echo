package dev.gaboron.echo;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;

/** Imports host rows off the history writer and commits them together with Echo's weekly records. */
final class HostListeningCapture implements AutoCloseable {
    static final String LIVE = "listen.host";
    static final String BACKFILL = "listen.host_backfill";
    private static final long REVISIONS = Duration.ofDays(1).toMillis();
    private static final long POLL = Duration.ofMinutes(1).toNanos();
    private static final long STARTUP_WAIT = Duration.ofSeconds(5).toNanos();
    private static final System.Logger LOG = System.getLogger(HostListeningCapture.class.getName());

    @FunctionalInterface
    interface Reader {
        List<SpwListeningHistory.Row> read(long from, long until) throws Exception;
    }

    private record Batch(List<SpwListeningHistory.Row> rows, Map<String, EchoEvent> existing, long through) {}

    private final WeekStore store;
    private final Reader reader;
    private final Path checkpoint;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("echo-spw-listens").factory());
    private final Map<String, EchoEvent> recent = new HashMap<>();
    private long enabledFrom;
    private long readThrough;
    private long nextPoll;
    private long startupDeadline;
    private boolean starting;
    private CompletableFuture<Batch> pending;

    HostListeningCapture(WeekStore store, Reader reader) {
        this.store = store;
        this.reader = reader;
        checkpoint = store.root.resolve("spw-listens-through");
    }

    void enable(Moment time) {
        enabledFrom = time.utc();
        readThrough = readCheckpoint();
        nextPoll = 0;
        startupDeadline = time.nanos() + STARTUP_WAIT;
        starting = true;
        recent.clear();
    }

    void disable() {
        if (pending != null) pending.cancel(false);
        pending = null;
        starting = false;
    }

    boolean readyForReports(long nanos) {
        return !starting || nanos - startupDeadline >= 0;
    }

    void poll(Moment time) {
        try {
            if (pending != null && pending.isDone()) {
                var request = pending;
                pending = null;
                try {
                    accept(request.join());
                } finally {
                    starting = false;
                }
            }
            if (pending != null || nextPoll != 0 && time.nanos() - nextPoll < 0 || time.utc() <= enabledFrom) return;
            nextPoll = time.nanos() + POLL;
            long through = time.utc();
            boolean catchUp = starting || readThrough < enabledFrom;
            long from = Math.max(0, Math.min(readThrough, through) - REVISIONS);
            if (!catchUp) from = Math.max(from, enabledFrom);
            long start = from;
            var files = catchUp ? store.committedFiles() : List.<WeekStore.CommittedFile>of();
            pending = CompletableFuture.supplyAsync(() -> {
                try {
                    return read(start, through, files);
                } catch (Exception failure) {
                    throw new CompletionException(failure);
                }
            }, executor);
        } catch (IOException | CompletionException failure) {
            LOG.log(System.Logger.Level.DEBUG, "Could not supplement Echo with SPW listening history", failure);
        }
    }

    private Batch read(long from, long through, List<WeekStore.CommittedFile> files) throws Exception {
        var rows = reader.read(from, through);
        if (rows == null || files.isEmpty()) return new Batch(rows, Map.of(), through);
        var week = store.week(from);
        var coverage = new TreeMap<Long, Boolean>();
        var existing = new HashMap<String, EchoEvent>();
        for (var file : files.reversed()) {
            var date = LocalDate.parse(file.path().getFileName().toString().substring(0, 10));
            boolean older = date.isBefore(week);
            if (older && coverage.floorEntry(from) != null) break;
            WeekStore.read(file, event -> {
                String type = event.type();
                if (type.equals("capture.paused") || type.equals("capture.enabled")) {
                    coverage.put(event.time().utc(), type.equals("capture.enabled"));
                } else if (!older && (type.equals(LIVE) || type.equals(BACKFILL)) && event.related() != null
                        && event.time().utc() >= from && event.time().utc() < through) {
                    existing.put(event.related(), event);
                }
            }, ignored -> {});
        }
        var allowed = rows.stream().filter(row -> outsidePause(row, coverage)).toList();
        return new Batch(allowed, existing, through);
    }

    private static boolean outsidePause(SpwListeningHistory.Row row, NavigableMap<Long, Boolean> coverage) {
        var before = coverage.floorEntry(row.start());
        if (before != null && !before.getValue()) return false;
        var end = row.start() + row.duration();
        return !coverage.subMap(row.start(), false, end, false).containsValue(false);
    }

    private long readCheckpoint() {
        try {
            return Math.max(0, Long.parseLong(Files.readString(checkpoint).strip()));
        } catch (NoSuchFileException missing) {
            return 0;
        } catch (IOException | NumberFormatException failure) {
            LOG.log(System.Logger.Level.DEBUG, "Could not read the SPW listening checkpoint", failure);
            return 0;
        }
    }

    private void accept(Batch batch) throws IOException {
        if (batch.rows() == null) return;
        recent.putAll(batch.existing());
        var events = new ArrayList<EchoEvent>();
        for (var row : batch.rows()) {
            if (row.start() >= batch.through()) continue;
            var previous = recent.get(row.key());
            var type = previous == null ? (row.start() < enabledFrom ? BACKFILL : LIVE) : previous.type();
            var event = event(row, type);
            if (previous == null || !previous.id().equals(event.id())) events.add(event);
        }
        store.append(events);
        for (var event : events) recent.put(event.related(), event);
        var pendingCheckpoint = checkpoint.resolveSibling(checkpoint.getFileName() + ".pending");
        Files.writeString(pendingCheckpoint, Long.toString(batch.through()));
        Files.move(pendingCheckpoint, checkpoint, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        readThrough = batch.through();
        recent.values().removeIf(event -> event.time().utc() < readThrough - REVISIONS);
    }

    private EchoEvent event(SpwListeningHistory.Row row, String type) {
        var fields = new TreeMap<>(row.metadata());
        fields.put("elapsedMs", Long.toString(row.duration()));
        var revision = Track.fingerprint(row.key() + "\n" + row.start() + "\n" + row.resource() + "\n" + fields);
        var zone = store.calendarZone;
        var offset = zone.getRules().getOffset(Instant.ofEpochMilli(row.start())).getTotalSeconds();
        var moment = new Moment(row.start(), 0, zone.getId(), offset);
        return new EchoEvent(moment, "spw-listen-" + revision, 1, type, "spw.listen",
                null, row.resource(), row.key(), fields, null, null);
    }

    @Override public void close() {
        disable();
        executor.shutdownNow();
    }
}
