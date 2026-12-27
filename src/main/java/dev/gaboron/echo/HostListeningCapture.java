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
    private static final String CHECKPOINT = "spw-listens-through";
    private static final String DELETED_WEEKS = "spw-listens-deleted";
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
    private final Path deletedWeeksFile;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("echo-spw-listens").factory());
    private final Map<String, EchoEvent> recent = new HashMap<>();
    private Map<LocalDate, Long> deletedWeeks = Map.of();
    private long enabledFrom;
    private long readThrough;
    private long nextPoll;
    private long startupDeadline;
    private boolean starting;
    private CompletableFuture<Batch> pending;

    HostListeningCapture(WeekStore store, Reader reader) {
        this.store = store;
        this.reader = reader;
        checkpoint = store.root.resolve(CHECKPOINT);
        deletedWeeksFile = store.root.resolve(DELETED_WEEKS);
    }

    static void recordDeletedWeek(WeekStore store, LocalDate monday, long deletedAtUtc) throws IOException {
        store.file(monday);
        long weekEnd = monday.plusWeeks(1).atStartOfDay(store.calendarZone).toInstant().toEpochMilli();
        long checkpoint = readCheckpoint(store.root.resolve(CHECKPOINT));
        // Suppress host backfill for any listen in the deleted week up to the deletion (or already-read) point.
        long until = deletedAtUtc >= weekEnd
                ? weekEnd
                : Math.min(weekEnd, Math.max(deletedAtUtc, checkpoint));
        var file = store.root.resolve(DELETED_WEEKS);
        var deleted = new TreeMap<>(readDeletedWeeks(file));
        deleted.merge(monday, until, Math::max);
        var content = new StringBuilder();
        for (var entry : deleted.entrySet()) {
            content.append(entry.getKey()).append(' ').append(entry.getValue()).append('\n');
        }
        writeAtomically(file, content.toString());
    }

    void enable(Moment time) {
        enabledFrom = time.utc();
        readThrough = readCheckpoint(checkpoint);
        deletedWeeks = readDeletedWeeks(deletedWeeksFile);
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
            var deleted = deletedWeeks;
            pending = CompletableFuture.supplyAsync(() -> {
                try {
                    return read(start, through, files, deleted);
                } catch (Exception failure) {
                    throw new CompletionException(failure);
                }
            }, executor);
        } catch (IOException | CompletionException failure) {
            LOG.log(System.Logger.Level.DEBUG, "Could not supplement Echo with SPW listening history", failure);
        }
    }

    private Batch read(long from, long through, List<WeekStore.CommittedFile> files,
                       Map<LocalDate, Long> deleted) throws Exception {
        var rows = reader.read(from, through);
        if (rows == null) return new Batch(null, Map.of(), through);
        var retained = deleted.isEmpty() ? rows : rows.stream()
                .filter(row -> !isDeleted(row, deleted))
                .toList();
        if (files.isEmpty()) return new Batch(retained, Map.of(), through);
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
        var allowed = retained.stream().filter(row -> outsidePause(row, coverage)).toList();
        return new Batch(allowed, existing, through);
    }

    private boolean isDeleted(SpwListeningHistory.Row row, Map<LocalDate, Long> deleted) {
        Long until = deleted.get(store.week(row.start()));
        return until != null && row.start() < until;
    }

    private static boolean outsidePause(SpwListeningHistory.Row row, NavigableMap<Long, Boolean> coverage) {
        var before = coverage.floorEntry(row.start());
        if (before != null && !before.getValue()) return false;
        var end = row.start() + row.duration();
        return !coverage.subMap(row.start(), false, end, false).containsValue(false);
    }

    private static long readCheckpoint(Path file) {
        try {
            return Math.max(0, Long.parseLong(Files.readString(file).strip()));
        } catch (NoSuchFileException missing) {
            return 0;
        } catch (IOException | NumberFormatException failure) {
            LOG.log(System.Logger.Level.DEBUG, "Could not read the SPW listening checkpoint", failure);
            return 0;
        }
    }

    private static Map<LocalDate, Long> readDeletedWeeks(Path file) {
        try {
            var result = new TreeMap<LocalDate, Long>();
            for (var line : Files.readAllLines(file)) {
                var trimmed = line.strip();
                if (trimmed.isEmpty()) continue;
                int separator = trimmed.indexOf(' ');
                if (separator <= 0 || separator >= trimmed.length() - 1) continue;
                try {
                    var monday = LocalDate.parse(trimmed.substring(0, separator));
                    long until = Long.parseLong(trimmed.substring(separator + 1).strip());
                    if (until > 0) result.merge(monday, until, Math::max);
                } catch (RuntimeException malformed) {
                    LOG.log(System.Logger.Level.DEBUG, "Ignoring invalid deleted week entry", malformed);
                }
            }
            return Map.copyOf(result);
        } catch (NoSuchFileException missing) {
            return Map.of();
        } catch (IOException failure) {
            LOG.log(System.Logger.Level.DEBUG, "Could not read deleted Echo week markers", failure);
            return Map.of();
        }
    }

    private static void writeAtomically(Path target, String content) throws IOException {
        var pendingFile = target.resolveSibling(target.getFileName() + ".pending");
        Files.writeString(pendingFile, content);
        Files.move(pendingFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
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
        writeAtomically(checkpoint, Long.toString(batch.through()));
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
