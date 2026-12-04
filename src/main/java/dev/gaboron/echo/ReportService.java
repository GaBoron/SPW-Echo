package dev.gaboron.echo;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import static java.nio.file.StandardOpenOption.*;

/** Creates and saves local collectibles on a single background worker. */
public final class ReportService {
    private static final System.Logger LOG = System.getLogger(ReportService.class.getName());
    private static final long NEVER = Long.MAX_VALUE;
    private static final long EMPTY_RETRY = Duration.ofHours(6).toMillis();
    private static final long ERROR_RETRY = Duration.ofMinutes(5).toMillis();
    private static final String REPORT_SUFFIX = ".report";

    public record Collection(List<ListeningReport> reports, Set<String> unread) {
        static final Collection EMPTY = new Collection(List.of(), Set.of());
    }

    private final Path directory;
    private final Clock clock;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("echo-reports").factory());
    private final Map<String, ListeningReport> published = new HashMap<>();
    private final Set<String> archived = new HashSet<>();
    private final Set<String> unread = new HashSet<>();
    private final Map<String, Long> retry = new HashMap<>();
    private volatile Collection collection = Collection.EMPTY;
    private volatile long nextCheck = NEVER;
    private List<ReportEdition> editions = List.of();

    ReportService(Path root, Clock clock) {
        directory = root.resolve("reports");
        this.clock = clock;
    }

    public Collection collection() {
        return collection;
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
                schedule(zone);
            } catch (IOException failure) {
                LOG.log(System.Logger.Level.WARNING, "Could not load Echo report catalog", failure);
            }
        });
    }

    boolean due(long time) {
        return time >= nextCheck;
    }

    // Called by the history writer directly after flushing the last observations.
    void prepare(WeekStore store, long time) {
        nextCheck = NEVER;
        try {
            var files = store.committedFiles();
            submit(() -> {
                for (var edition : editions) {
                    if (Thread.currentThread().isInterrupted()) return;
                    if (!archived.contains(edition.id()) && eligibleAt(edition, store.calendarZone) <= time) {
                        generate(edition, store, files);
                    }
                }
                publishCollection();
                schedule(store.calendarZone);
            });
        } catch (IOException failure) {
            nextCheck = time + ERROR_RETRY;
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
            publishCollection();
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

    private void schedule(ZoneId zone) {
        nextCheck = editions.stream().filter(edition -> !archived.contains(edition.id()))
                .mapToLong(edition -> eligibleAt(edition, zone)).min().orElse(NEVER);
    }

    private long eligibleAt(ReportEdition edition, ZoneId zone) {
        return Math.max(edition.releaseMillis(zone), retry.getOrDefault(edition.id(), Long.MIN_VALUE));
    }

    private void generate(ReportEdition edition, WeekStore store, List<WeekStore.CommittedFile> files) {
        try {
            var stats = new ReportStatistics(edition, store.calendarZone);
            var start = store.week(edition.start().atStartOfDay(store.calendarZone).toInstant().toEpochMilli());
            var end = store.week(edition.end().atStartOfDay(store.calendarZone).toInstant().toEpochMilli());
            var seen = new HashSet<String>();
            int[] damage = {0};
            for (var file : files) {
                if (Thread.currentThread().isInterrupted()) return;
                var week = LocalDate.parse(file.path().getFileName().toString().substring(0, 10));
                if (week.isBefore(start) || week.isAfter(end)) continue;
                WeekStore.read(file, event -> {
                    if (event.type().startsWith("play.") && seen.add(event.id())) stats.accept(event);
                }, ignored -> damage[0]++);
            }
            var report = stats.finish(clock.instant(), damage[0]);
            if (report == null) {
                retry.put(edition.id(), clock.millis() + EMPTY_RETRY);
            } else if (!Thread.currentThread().isInterrupted()) {
                save(report);
                archived.add(report.id());
                published.put(report.id(), report);
                if (!Files.isRegularFile(directory.resolve(report.id() + ".seen"), LinkOption.NOFOLLOW_LINKS)) {
                    unread.add(report.id());
                }
                retry.remove(report.id());
            }
        } catch (IOException | RuntimeException failure) {
            if (!Thread.currentThread().isInterrupted()) {
                retry.put(edition.id(), clock.millis() + ERROR_RETRY);
                LOG.log(System.Logger.Level.WARNING, "Could not generate Echo report " + edition.id(), failure);
            }
        }
    }

    private void publishCollection() {
        var sorted = published.values().stream()
                .sorted(Comparator.comparing(ListeningReport::start).reversed().thenComparing(ListeningReport::id))
                .toList();
        collection = new Collection(sorted, Set.copyOf(unread));
    }

    private void loadCollection() {
        try (var files = Files.list(directory)) {
            for (var file : files.filter(path -> path.getFileName().toString().matches("[0-9]{4}(-[0-9]{2})?\\.report"))
                    .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).toList()) {
                var name = file.getFileName().toString();
                var id = name.substring(0, name.length() - REPORT_SUFFIX.length());
                archived.add(id);
                try {
                    published.put(id, read(file, id));
                    if (!Files.isRegularFile(directory.resolve(id + ".seen"), LinkOption.NOFOLLOW_LINKS)) unread.add(id);
                } catch (IOException | RuntimeException failure) {
                    LOG.log(System.Logger.Level.WARNING, "Could not read Echo report " + file, failure);
                }
            }
            publishCollection();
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
