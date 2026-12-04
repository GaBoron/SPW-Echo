package dev.gaboron.echo;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.file.StandardOpenOption.*;

/** Creates and saves local collectibles on a single background worker. */
public final class ReportService {
    private static final System.Logger LOG = System.getLogger(ReportService.class.getName());
    private static final long NEVER = Long.MAX_VALUE;
    private static final long ERROR_RETRY = Duration.ofMinutes(5).toMillis();
    private static final String REPORT_SUFFIX = ".report";
    private static final String MISSED_SUFFIX = ".missed";

    public record LockedEdition(String id, LocalDate start, int requiredHours, boolean yearly, boolean attained) {}

    public record Collection(List<ListeningReport> reports, Set<String> unread, List<LockedEdition> locked) {
        static final Collection EMPTY = new Collection(List.of(), Set.of(), List.of());
    }

    private final Path directory;
    private final Clock clock;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("echo-reports").factory());
    private final Map<String, ListeningReport> published = new HashMap<>();
    private final Set<String> archived = new HashSet<>();
    private final Set<String> unread = new HashSet<>();
    private final Set<String> attained = new HashSet<>();
    private final Map<String, ListeningReport> settled = new HashMap<>();
    private final Map<String, List<WeekStore.CommittedFile>> progressFiles = new HashMap<>();
    private final Map<String, Long> retry = new HashMap<>();
    private final AtomicBoolean progressRequested = new AtomicBoolean();
    private volatile Collection collection = Collection.EMPTY;
    private volatile long nextCheck = NEVER;
    private volatile boolean preparing;
    private List<ReportEdition> editions = List.of();

    ReportService(Path root, Clock clock) {
        directory = root.resolve("reports");
        this.clock = clock;
    }

    public Collection collection() {
        return collection;
    }

    public void refreshProgress() {
        if (collection.locked().stream().anyMatch(edition -> !edition.attained())) {
            progressRequested.set(true);
        }
    }

    void start(ZoneId zone) {
        start(zone, ReportEdition::bundled);
    }

    interface Catalog {
        List<ReportEdition> read() throws IOException;
    }

    void start(ZoneId zone, Catalog catalog) {
        submit(() -> {
            loadCollection();
            try {
                editions = List.copyOf(catalog.read());
                updateShelf(zone, clock.millis());
            } catch (IOException failure) {
                LOG.log(System.Logger.Level.WARNING, "Could not load Echo report catalog", failure);
            }
        });
    }

    boolean due(long time) {
        return !preparing && (time >= nextCheck || progressRequested.get());
    }

    // Called by the history writer directly after flushing the last observations.
    void prepare(WeekStore store, long time) {
        preparing = true;
        boolean refresh = progressRequested.getAndSet(false);
        try {
            var files = store.committedFiles();
            submit(() -> {
                try {
                    for (var edition : editions) {
                        if (Thread.currentThread().isInterrupted()) return;
                        if (archived.contains(edition.id())) continue;
                        if (eligibleAt(edition, store.calendarZone, time) <= time) {
                            settle(edition, store, files, time);
                        } else if (refresh && inProgress(edition, store.calendarZone, time)) {
                            updateProgress(edition, store, files);
                        }
                    }
                    updateShelf(store.calendarZone, time);
                } finally {
                    preparing = false;
                }
            });
        } catch (IOException failure) {
            nextCheck = time + ERROR_RETRY;
            preparing = false;
            LOG.log(System.Logger.Level.WARNING, "Could not read committed Echo report history", failure);
        }
    }

    public void acknowledge(Set<String> shown) {
        if (shown.isEmpty()) return;
        var ids = Set.copyOf(shown);
        submit(() -> {
            for (String id : ids) {
                if (!unread.contains(id)) continue;
                try {
                    var receipt = directory.resolve(id + ".seen");
                    try {
                        Files.createFile(receipt);
                    } catch (FileAlreadyExistsException exists) {
                        if (!Files.isRegularFile(receipt, LinkOption.NOFOLLOW_LINKS)) throw exists;
                    }
                    unread.remove(id);
                } catch (IOException failure) {
                    LOG.log(System.Logger.Level.WARNING, "Could not acknowledge Echo report " + id, failure);
                }
            }
            publishCollection(collection.locked());
        });
    }

    void close() {
        worker.shutdownNow();
        worker.close();
    }

    private void submit(Runnable task) {
        try {
            worker.execute(task);
        } catch (RejectedExecutionException stopped) {
            if (!worker.isShutdown()) throw stopped;
        }
    }

    private void updateShelf(ZoneId zone, long time) {
        long next = NEVER;
        var locked = new ArrayList<LockedEdition>();
        for (var edition : editions) {
            if (archived.contains(edition.id())) continue;
            var id = edition.id();
            next = Math.min(next, eligibleAt(edition, zone, time));
            if (inProgress(edition, zone, time) || settled.containsKey(id)) {
                locked.add(new LockedEdition(id, edition.start(), edition.requiredHours(), edition.yearly(),
                        attained.contains(id) || settled.containsKey(id)));
            }
        }
        locked.sort(Comparator.comparing(LockedEdition::start).reversed());
        publishCollection(List.copyOf(locked));
        nextCheck = next;
    }

    private static long startsAt(ReportEdition edition, ZoneId zone) {
        return edition.start().atStartOfDay(zone).toInstant().toEpochMilli();
    }

    private static boolean inProgress(ReportEdition edition, ZoneId zone, long time) {
        return time >= startsAt(edition, zone) && time < edition.settlementMillis(zone);
    }

    private long eligibleAt(ReportEdition edition, ZoneId zone, long time) {
        long start = startsAt(edition, zone);
        if (time < start) return start;
        long due = settled.containsKey(edition.id()) ? edition.releaseMillis(zone) : edition.settlementMillis(zone);
        return Math.max(due, retry.getOrDefault(edition.id(), Long.MIN_VALUE));
    }

    private void updateProgress(ReportEdition edition, WeekStore store, List<WeekStore.CommittedFile> files) {
        var id = edition.id();
        if (attained.contains(id) || files.equals(progressFiles.get(id))) return;
        try {
            if (scan(edition, store, files, true) != null) {
                attained.add(id);
                progressFiles.remove(id);
            } else {
                progressFiles.put(id, files);
            }
        } catch (IOException | RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "Could not check Echo listening progress for " + id, failure);
        }
    }

    private void settle(ReportEdition edition, WeekStore store, List<WeekStore.CommittedFile> files, long time) {
        var id = edition.id();
        try {
            var report = settled.get(id);
            if (report == null) {
                report = scan(edition, store, files, false);
                if (Thread.currentThread().isInterrupted()) return;
                if (report == null) {
                    markMissed(id);
                    finish(id);
                    return;
                }
                settled.put(id, report);
                attained.remove(id);
                progressFiles.remove(id);
            }
            if (time < edition.releaseMillis(store.calendarZone)) {
                retry.remove(id);
                return;
            }
            save(report);
            published.put(id, report);
            if (!Files.isRegularFile(directory.resolve(id + ".seen"), LinkOption.NOFOLLOW_LINKS)) {
                unread.add(id);
            }
            finish(id);
        } catch (IOException | RuntimeException failure) {
            if (Thread.currentThread().isInterrupted()) return;
            retry.put(id, time + ERROR_RETRY);
            LOG.log(System.Logger.Level.WARNING, "Could not settle Echo report " + id, failure);
        }
    }

    private ListeningReport scan(ReportEdition edition, WeekStore store, List<WeekStore.CommittedFile> files,
                                 boolean onlyMinimum) throws IOException {
        var stats = new ReportStatistics(edition, store.calendarZone);
        var start = store.week(startsAt(edition, store.calendarZone));
        var end = store.week(edition.end().atStartOfDay(store.calendarZone).toInstant().toEpochMilli());
        var seen = new HashSet<String>();
        int[] damage = {0};
        for (var file : files) {
            if (Thread.currentThread().isInterrupted()) return null;
            var week = LocalDate.parse(file.path().getFileName().toString().substring(0, 10));
            if (week.isBefore(start) || week.isAfter(end)) continue;
            WeekStore.read(file, event -> {
                if (onlyMinimum && (stats.reachedMinimum() || !event.type().equals("play.interval"))) return;
                if (event.type().startsWith("play.") && seen.add(event.id())) stats.accept(event);
            }, ignored -> damage[0]++);
            if (onlyMinimum && stats.reachedMinimum()) break;
        }
        return stats.reachedMinimum() ? stats.finish(clock.instant(), damage[0]) : null;
    }

    private void markMissed(String id) throws IOException {
        Files.createDirectories(directory);
        var marker = directory.resolve(id + MISSED_SUFFIX);
        try {
            Files.createFile(marker);
        } catch (FileAlreadyExistsException exists) {
            if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) throw exists;
        }
    }

    private void finish(String id) {
        archived.add(id);
        retry.remove(id);
        attained.remove(id);
        settled.remove(id);
        progressFiles.remove(id);
    }

    private void publishCollection(List<LockedEdition> locked) {
        var sorted = published.values().stream()
                .sorted(Comparator.comparing(ListeningReport::start).reversed().thenComparing(ListeningReport::id))
                .toList();
        collection = new Collection(sorted, Set.copyOf(unread), locked);
    }

    private void loadCollection() {
        try (var files = Files.list(directory)) {
            for (var file : files.filter(path -> path.getFileName().toString().matches("[0-9]{4}(-[0-9]{2})?\\.(report|missed)"))
                    .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).toList()) {
                var name = file.getFileName().toString();
                var id = name.substring(0, name.lastIndexOf('.'));
                archived.add(id);
                if (name.endsWith(MISSED_SUFFIX)) continue;
                try {
                    published.put(id, read(file, id));
                    if (!Files.isRegularFile(directory.resolve(id + ".seen"), LinkOption.NOFOLLOW_LINKS)) unread.add(id);
                } catch (IOException | RuntimeException failure) {
                    LOG.log(System.Logger.Level.WARNING, "Could not read Echo report " + file, failure);
                }
            }
            publishCollection(List.of());
        } catch (NoSuchFileException ignored) {
            // The collection directory is created with the first report.
        } catch (IOException failure) {
            LOG.log(System.Logger.Level.WARNING, "Could not read the Echo report collection", failure);
        }
    }

    private void save(ListeningReport report) throws IOException {
        var data = new Properties();
        data.setProperty("schema", "1");
        data.setProperty("start", report.start().toString());
        data.setProperty("end", report.end().toString());
        data.setProperty("zone", report.calendarZone().getId());
        data.setProperty("generatedAt", report.generatedAt().toString());
        data.setProperty("listeningMs", Long.toString(report.listeningMs()));
        data.setProperty("playerActivityMs", Long.toString(report.playerActivityMs()));
        data.setProperty("playsStarted", Long.toString(report.playsStarted()));
        data.setProperty("activeDays", Integer.toString(report.activeDays()));
        data.setProperty("tracksHeard", Integer.toString(report.tracksHeard()));
        data.setProperty("damagedFrames", Integer.toString(report.damagedFrames()));
        Files.createDirectories(directory);
        var pending = directory.resolve(report.id() + ".pending");
        try (var channel = FileChannel.open(pending, CREATE, TRUNCATE_EXISTING, WRITE)) {
            data.store(Channels.newOutputStream(channel), null);
            channel.force(true);
        }
        Files.move(pending, directory.resolve(report.id() + REPORT_SUFFIX),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static ListeningReport read(Path file, String id) throws IOException {
        var data = new Properties();
        try (var in = Files.newInputStream(file)) {
            data.load(in);
        }
        if (!"1".equals(data.getProperty("schema"))) throw new IOException("Unsupported Echo report schema");
        return new ListeningReport(id, LocalDate.parse(data.getProperty("start")), LocalDate.parse(data.getProperty("end")),
                ZoneId.of(data.getProperty("zone")), Instant.parse(data.getProperty("generatedAt")),
                Long.parseLong(data.getProperty("listeningMs")), Long.parseLong(data.getProperty("playerActivityMs")),
                Long.parseLong(data.getProperty("playsStarted")), Integer.parseInt(data.getProperty("activeDays")),
                Integer.parseInt(data.getProperty("tracksHeard")), Integer.parseInt(data.getProperty("damagedFrames")));
    }
}
