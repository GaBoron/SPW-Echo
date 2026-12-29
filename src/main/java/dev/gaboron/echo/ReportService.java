package dev.gaboron.echo;

import com.google.gson.Gson;
import dev.gaboron.echo.reportapi.ReportAudio;
import dev.gaboron.echo.reportapi.ReportArtwork;
import dev.gaboron.echo.reportapi.ReportArtworkProgram;
import dev.gaboron.echo.reportapi.ReportCoverMotion;
import dev.gaboron.echo.reportapi.ReportPage;
import dev.gaboron.echo.reportapi.ReportProgram;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

import static java.nio.file.StandardOpenOption.*;

/** Creates and saves local collectibles on a single background worker. */
public final class ReportService {
    private static final System.Logger LOG = System.getLogger(ReportService.class.getName());
    private static final Gson JSON = new Gson();
    private static final long NEVER = Long.MAX_VALUE;
    private static final long ERROR_RETRY = Duration.ofMinutes(5).toMillis();
    private static final String REPORT_SUFFIX = ".report";
    private static final String MISSED_SUFFIX = ".missed";
    private static final String READY_SUFFIX = ".ready";
    private static final boolean UNLOCKED_PREVIEW = ReportService.class.getResource("unlocked-preview.txt") != null;

    public record LockedEdition(String id, LocalDate start, int staticHours, int dynamicHours, boolean yearly,
                                CoverTier attained, long listeningMs, boolean settled, ReportRelease cover) {
        public boolean needsProgress() {
            return !settled && attained != CoverTier.DYNAMIC;
        }
    }

    public record Collection(List<ListeningReport> reports, Set<String> unread, List<LockedEdition> locked,
                             Map<String, ReportRelease> releases, List<PreviewEdition> previews) {
        static final Collection EMPTY = new Collection(List.of(), Set.of(), List.of(), Map.of(), List.of());
    }

    public record PreviewEdition(String id, LocalDate start, boolean yearly, ReportRelease release) {}

    public record PreviewBody(ListeningReport statistics, ReportAssets assets, List<ReportPage> pages) {}

    public record ResourceUpdate(Map<ReportRelease, ReportAssets> assets, boolean complete) {}

    private record Saved(ListeningReport report, ReportHistory history) {}

    private final Path root;
    private final Path directory;
    private final Clock clock;
    private final ReportResources resources;
    private final ReportPictures pictures;
    private final boolean unlockedPreview;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("echo-reports").factory());
    private final ExecutorService pageWorker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("echo-report-pages").factory());
    private final Map<String, ListeningReport> published = new HashMap<>();
    private final Set<String> archived = new HashSet<>();
    private final Set<String> unread = new HashSet<>();
    private final Map<String, Long> progress = new HashMap<>();
    private final Map<String, Saved> settled = new HashMap<>();
    private final Map<String, ReportProgress> progressReaders = new HashMap<>();
    private final Map<String, Long> retry = new HashMap<>();
    private final Map<ReportRelease, ReportModule<ReportProgram>> modules = new HashMap<>();
    private final Map<ReportRelease, ReportModule<ReportCoverMotion>> coverModules = new HashMap<>();
    private final Set<ReportRelease> rendering = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean progressRequested = new AtomicBoolean();
    private final CompletableFuture<ZoneId> catalogZone = new CompletableFuture<>();
    private volatile Collection collection = Collection.EMPTY;
    private volatile long nextCheck = NEVER;
    private volatile boolean preparing;
    private final Map<String, ReportEdition> editions = new LinkedHashMap<>();

    ReportService(Path root, Clock clock) {
        this(root, clock, new ReportResources(root));
    }

    ReportService(Path root, Clock clock, ReportResources resources) {
        this(root, clock, resources, id -> CompletableFuture.completedFuture(null), () -> "local");
    }

    ReportService(Path root, Clock clock, ReportResources resources, Function<String, CompletionStage<byte[]>> covers,
                  Supplier<String> portraitSource) {
        this(root, clock, resources, covers, portraitSource, UNLOCKED_PREVIEW);
    }

    ReportService(Path root, Clock clock, ReportResources resources, Function<String, CompletionStage<byte[]>> covers,
                  Supplier<String> portraitSource, boolean unlockedPreview) {
        this.root = root.toAbsolutePath().normalize();
        directory = this.root.resolve("reports");
        this.clock = clock;
        this.resources = resources;
        pictures = new ReportPictures(this.root, covers, portraitSource);
        this.unlockedPreview = unlockedPreview;
    }

    public Collection collection() {
        return collection;
    }

    public boolean unlockedPreview() {
        return unlockedPreview;
    }

    public CompletableFuture<ReportAssets> requestAssets(ReportRelease release) {
        var request = resources.requestCurrent(release, false);
        if (!unlockedPreview && !release.coverOnly()) {
            request.thenAccept(assets -> {
                if (assets.hasBody()) submit(() -> pinLegacy(release));
            });
        }
        return request;
    }

    public CompletableFuture<PreviewBody> requestPreview(PreviewEdition edition) {
        var release = edition.release();
        if (!unlockedPreview || release == null || release.coverOnly() || !collection.previews().contains(edition)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("No Echo report body to preview"));
        }
        return catalogZone.thenCompose(zone -> resources.requestCurrent(release, false).thenComposeAsync(assets -> {
            try {
                var program = assets.hasProgram() ? module(release).provider().get() : null;
                return CompletableFuture.supplyAsync(() -> previewBody(edition, zone, assets, program), pageWorker);
            } catch (IOException | RuntimeException | LinkageError | ServiceConfigurationError | AssertionError failure) {
                return CompletableFuture.failedFuture(failure);
            }
        }, worker));
    }

    private PreviewBody previewBody(PreviewEdition edition, ZoneId zone, ReportAssets assets, ReportProgram program) {
        try {
            var store = new WeekStore(root, zone);
            var files = store.committedFiles();
            var period = ReportEdition.create(edition.id(), "", edition.release());
            var history = scan(period, store, editionFiles(period, store, files));
            var now = clock.instant();
            var statistics = history.stats().finish(now, history.damage(), history.tier());
            if (statistics == null) {
                statistics = new ListeningReport(period.id(), period.start(), period.end(), zone, now,
                        0, 0, 0, 0, 0, history.damage(), CoverTier.NONE, edition.release());
            }
            if (program == null) return new PreviewBody(statistics, assets, List.of());
            var result = program.calculate(ReportHistory.capture(files, root).input(statistics, root));
            var artwork = pictures.forPreview(edition.id());
            return new PreviewBody(statistics, assets, pages(program, statistics.withResult(result), artwork));
        } catch (IOException failure) {
            throw new CompletionException(failure);
        }
    }

    public CompletableFuture<List<ReportPage>> requestPages(String id) {
        var report = collection.reports().stream().filter(item -> item.id().equals(id)).findFirst().orElse(null);
        if (report == null || report.release() == null || report.programResult() == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("No saved Echo report program result"));
        }
        rendering.add(report.release());
        return resources.requestCurrent(report.release(), false).thenApplyAsync(ignored -> {
            try {
                return module(report.release()).provider().get();
            } catch (IOException | RuntimeException | LinkageError | ServiceConfigurationError | AssertionError failure) {
                LOG.log(System.Logger.Level.WARNING, "Could not prepare Echo report pages for " + id, failure);
                throw new CompletionException(failure);
            }
        }, worker).thenApplyAsync(program -> {
            try {
                return pages(program, report, pictures.forEdition(id));
            } catch (RuntimeException | LinkageError | ServiceConfigurationError | AssertionError failure) {
                LOG.log(System.Logger.Level.WARNING, "Could not render Echo report pages for " + id, failure);
                throw new CompletionException(failure);
            }
        }, pageWorker);
    }

    public CompletableFuture<ReportCoverMotion> requestCoverMotion(ReportRelease release) {
        rendering.add(release);
        return resources.requestCurrent(release, false).thenApplyAsync(assets -> {
            if (!assets.hasCoverProgram()) return null;
            try {
                var module = coverModules.get(release);
                if (module == null) {
                    module = ReportModule.open(resources.coverJar(release), ReportCoverMotion.class);
                    coverModules.put(release, module);
                }
                return module.provider().get();
            } catch (IOException | RuntimeException | LinkageError | ServiceConfigurationError | AssertionError failure) {
                LOG.log(System.Logger.Level.WARNING, "Could not prepare Echo report cover for " + release.id(), failure);
                throw new CompletionException(failure);
            }
        }, worker);
    }

    private static List<ReportPage> pages(ReportProgram program, ListeningReport report, ReportArtwork artwork) {
        var result = report.resultBytes();
        return List.copyOf(program instanceof ReportArtworkProgram illustrated
                ? illustrated.pages(result, artwork) : program.pages(result));
    }

    private ReportModule<ReportProgram> module(ReportRelease release) throws IOException {
        var existing = modules.get(release);
        if (existing != null) return existing;
        var loaded = ReportModule.open(resources.programJar(release));
        modules.put(release, loaded);
        return loaded;
    }

    public void refreshProgress() {
        if (collection.locked().stream().anyMatch(LockedEdition::needsProgress)) {
            progressRequested.set(true);
        }
    }

    public CompletableFuture<ResourceUpdate> refreshResources(IntConsumer progress) {
        return catalogZone.thenCompose(zone -> resources.refreshIndex().thenComposeAsync(ignored -> {
            var releases = shelfResources(clock.millis());
            progress.accept(15);
            return downloadShelfResources(releases, progress).thenApplyAsync(assets -> {
                boolean complete = (unlockedPreview || finishResourceUpdate(zone, assets))
                        && assets.size() == releases.size();
                return new ResourceUpdate(Map.copyOf(assets), complete);
            }, worker);
        }, worker));
    }

    private Set<ReportRelease> shelfResources(long time) {
        var releases = new LinkedHashSet<ReportRelease>();
        if (unlockedPreview) {
            for (var edition : collection.previews()) {
                if (edition.release() != null) releases.add(edition.release());
            }
            return releases;
        }
        for (var report : collection.reports()) {
            var release = latestRelease(report, time);
            if (release != null) releases.add(release);
        }
        for (var locked : collection.locked()) {
            var ready = settled.get(locked.id());
            var official = ready == null ? null : latestRelease(ready.report(), time);
            var release = official != null ? official : locked.cover();
            if (release != null) releases.add(release);
        }
        return releases;
    }

    private ReportRelease latestRelease(ListeningReport report, long time) {
        var edition = editions.get(report.id());
        return edition != null && time >= edition.releaseMillis(report.calendarZone()) ? edition.resources() : null;
    }

    private CompletableFuture<Map<ReportRelease, ReportAssets>> downloadShelfResources(
            Set<ReportRelease> releases, IntConsumer progress) {
        Map<ReportRelease, ReportAssets> assets = new LinkedHashMap<>();
        CompletableFuture<Map<ReportRelease, ReportAssets>> downloads = CompletableFuture.completedFuture(assets);
        int count = 0;
        for (var release : releases) {
            int percent = 15 + 75 * ++count / releases.size();
            downloads = downloads.thenCompose(result -> resources.requestCurrent(release, true).handle((bundle, failure) -> {
                if (bundle != null && (release.coverOnly() || bundle.hasBody())) result.put(release, bundle);
                progress.accept(percent);
                return result;
            }));
        }
        return downloads;
    }

    private boolean finishResourceUpdate(ZoneId zone, Map<ReportRelease, ReportAssets> assets) {
        long time = clock.millis();
        boolean complete = true;
        for (var ready : List.copyOf(settled.values())) {
            var id = ready.report().id();
            if (assets.containsKey(latestRelease(ready.report(), time))) {
                retry.remove(id);
                publishIfReady(ready, time);
                if (settled.containsKey(id)) complete = false;
            }
        }
        for (var entry : assets.entrySet()) {
            var release = entry.getKey();
            if (release.coverOnly()) {
                var edition = editions.get(release.id());
                if (edition != null && release.equals(edition.cover())) {
                    resources.recycleSuperseded(release, Set.copyOf(rendering));
                }
            } else {
                var report = published.get(release.id());
                if (report != null && release.equals(latestRelease(report, time))) {
                    if (updateCollectedResource(report, release, entry.getValue())) {
                        resources.recycleSuperseded(release, Set.copyOf(rendering));
                    } else {
                        complete = false;
                    }
                }
            }
        }
        updateShelf(zone, time);
        return complete;
    }

    private boolean updateCollectedResource(ListeningReport report, ReportRelease release, ReportAssets assets) {
        if (release.equals(report.release())) return true;
        try {
            if (report.programResult() != null) {
                if (!assets.hasProgram()) throw new IOException("Updated Echo report cannot read the saved result");
                try (var replacement = ReportModule.open(resources.programJar(release))) {
                    pages(replacement.provider().get(), report, ReportArtwork.NONE);
                }
            }
            var updated = report.withRelease(release);
            save(new Saved(updated, null), REPORT_SUFFIX);
            published.put(report.id(), updated);
            return true;
        } catch (IOException | RuntimeException | LinkageError | ServiceConfigurationError | AssertionError failure) {
            LOG.log(System.Logger.Level.WARNING, "Could not update collected Echo report resources for " + report.id(), failure);
            return false;
        }
    }

    void start(ZoneId zone) {
        submit(() -> {
            loadCollection();
            updateShelf(zone, clock.millis());
        });
        resources.followIndex(latest -> CompletableFuture.runAsync(() -> updateCatalog(latest, zone), worker));
        catalogZone.complete(zone);
    }

    interface Catalog {
        List<ReportEdition> read() throws IOException;
    }

    void start(ZoneId zone, Catalog catalog) {
        submit(() -> {
            loadCollection();
            try {
                updateCatalog(catalog.read(), zone);
            } catch (IOException failure) {
                LOG.log(System.Logger.Level.WARNING, "Could not load Echo report catalog", failure);
            }
        });
    }

    private void updateCatalog(List<ReportEdition> latest, ZoneId zone) {
        for (var edition : latest) {
            var previous = editions.get(edition.id());
            if (settled.containsKey(edition.id()) && (previous == null
                    || !Objects.equals(edition.resources(), previous.resources()) || !edition.release().equals(previous.release()))) {
                retry.remove(edition.id());
            }
        }
        editions.clear();
        for (var edition : latest) editions.put(edition.id(), edition);
        updateShelf(zone, clock.millis());
    }

    boolean due(long time) {
        return !unlockedPreview && !preparing && (time >= nextCheck || progressRequested.get());
    }

    // Called by the history writer directly after flushing the last observations.
    void prepare(WeekStore store, long time) {
        preparing = true;
        boolean refresh = progressRequested.getAndSet(false);
        try {
            var files = store.committedFiles();
            submit(() -> {
                try {
                    for (var ready : List.copyOf(settled.values())) publishIfReady(ready, time);
                    for (var edition : editions.values()) {
                        if (Thread.currentThread().isInterrupted()) return;
                        if (archived.contains(edition.id()) || settled.containsKey(edition.id())) continue;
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
        if (unlockedPreview || shown.isEmpty()) return;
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
        catalogZone.cancel(false);
        resources.close();
        pageWorker.shutdownNow();
        worker.shutdownNow();
        worker.close();
        pageWorker.close();
        closeModules(modules);
        closeModules(coverModules);
    }

    private static void closeModules(Map<ReportRelease, ? extends ReportModule<?>> modules) {
        for (var module : modules.values()) {
            try {
                module.close();
            } catch (IOException failure) {
                LOG.log(System.Logger.Level.WARNING, "Could not close Echo report JAR", failure);
            }
        }
        modules.clear();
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
        for (var edition : editions.values()) {
            if (archived.contains(edition.id())) continue;
            var id = edition.id();
            var ready = settled.get(id);
            if (ready == null) {
                next = Math.min(next, eligibleAt(edition, zone, time));
                if (inProgress(edition, zone, time)) {
                    long listeningMs = progress.getOrDefault(id, 0L);
                    locked.add(locked(edition, edition.coverTier(listeningMs), listeningMs, false));
                }
            }
        }
        for (var ready : settled.values()) {
            var report = ready.report();
            next = Math.min(next, publicationAt(ready));
            var edition = editions.get(report.id());
            if (edition == null) edition = ReportEdition.create(report.id(), "", null);
            locked.add(locked(edition, report.coverTier(), report.listeningMs(), true));
        }
        locked.sort(Comparator.comparing(LockedEdition::start).reversed());
        publishCollection(List.copyOf(locked));
        nextCheck = next;
    }

    private static LockedEdition locked(ReportEdition edition, CoverTier attained, long listeningMs, boolean settled) {
        return new LockedEdition(edition.id(), edition.start(), edition.staticHours(), edition.dynamicHours(),
                edition.yearly(), attained, listeningMs, settled, edition.cover());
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
        return Math.max(edition.settlementMillis(zone), retry.getOrDefault(edition.id(), Long.MIN_VALUE));
    }

    private void updateProgress(ReportEdition edition, WeekStore store, List<WeekStore.CommittedFile> files) {
        var id = edition.id();
        if (edition.coverTier(progress.getOrDefault(id, 0L)) == CoverTier.DYNAMIC) return;
        var relevant = editionFiles(edition, store, files);
        var reader = progressReaders.get(id);
        if (reader == null || !reader.stillValid(relevant)) {
            reader = new ReportProgress(edition, store.calendarZone);
            progressReaders.put(id, reader);
        }
        try {
            long listeningMs = reader.read(relevant);
            progress.put(id, listeningMs);
            if (edition.coverTier(listeningMs) == CoverTier.DYNAMIC) progressReaders.remove(id);
        } catch (IOException | RuntimeException failure) {
            progressReaders.remove(id);
            if (!Thread.currentThread().isInterrupted()) {
                LOG.log(System.Logger.Level.WARNING, "Could not check Echo listening progress for " + id, failure);
            }
        }
    }

    private void settle(ReportEdition edition, WeekStore store, List<WeekStore.CommittedFile> files, long time) {
        var id = edition.id();
        try {
            var history = scan(edition, store, editionFiles(edition, store, files));
            if (Thread.currentThread().isInterrupted()) return;
            if (history.tier() == CoverTier.NONE) {
                markMissed(id);
                finish(id);
                return;
            }
            var ready = new Saved(history.stats().finish(clock.instant(), history.damage(), history.tier()),
                    ReportHistory.capture(files, root));
            save(ready, READY_SUFFIX);
            settled.put(id, ready);
            progress.remove(id);
            progressReaders.remove(id);
            retry.remove(id);
            publishIfReady(ready, time);
        } catch (IOException | RuntimeException failure) {
            if (Thread.currentThread().isInterrupted()) return;
            retry.put(id, time + ERROR_RETRY);
            LOG.log(System.Logger.Level.WARNING, "Could not settle Echo report " + id, failure);
        }
    }

    private long publicationAt(Saved ready) {
        var report = ready.report();
        var edition = editions.get(report.id());
        long retryAt = retry.getOrDefault(report.id(), Long.MIN_VALUE);
        if (report.release() != null) return retryAt;
        if (edition == null || edition.resources() == null) return NEVER;
        return Math.max(retryAt, edition.releaseMillis(report.calendarZone()));
    }

    private void publishIfReady(Saved ready, long time) {
        var report = ready.report();
        var id = report.id();
        if (time < publicationAt(ready)) return;
        try {
            if (report.release() == null) {
                var release = editions.get(id).resources();
                var assets = resources.verified(release);
                if (assets == null) {
                    fetchForPublication(ready, release, time);
                    return;
                }
                if (!assets.hasBody()) throw new IOException("Official Echo report has no body");
                report = report.withRelease(release);
                if (assets.hasProgram()) {
                    if (ready.history() == null) throw new IOException("Missing the original settled Echo history");
                    var input = ready.history().input(report, root);
                    var program = module(release).provider().get();
                    var result = program.calculate(input);
                    if (program instanceof ReportArtworkProgram illustrated) {
                        illustrated.prepareArtwork(result, pictures.forEdition(id));
                    }
                    report = report.withResult(result);
                }
                var completed = new Saved(report, null);
                save(completed, READY_SUFFIX);
                settled.put(id, completed);
            }
            Files.move(directory.resolve(id + READY_SUFFIX), directory.resolve(id + REPORT_SUFFIX),
                    StandardCopyOption.ATOMIC_MOVE);
            published.put(id, report);
            if (!Files.isRegularFile(directory.resolve(id + ".seen"), LinkOption.NOFOLLOW_LINKS)) unread.add(id);
            finish(id);
        } catch (IOException | RuntimeException | LinkageError | ServiceConfigurationError | AssertionError failure) {
            retry.put(id, time + ERROR_RETRY);
            LOG.log(System.Logger.Level.WARNING, "Could not publish Echo report " + id, failure);
        }
    }

    private void fetchForPublication(Saved ready, ReportRelease release, long time) {
        var id = release.id();
        retry.put(id, time + ERROR_RETRY);
        resources.request(release).thenAccept(ignored -> submit(() -> {
            var edition = editions.get(id);
            if (settled.get(id) != ready || edition == null || !release.equals(edition.resources())) return;
            retry.remove(id);
            long now = Math.max(time, clock.millis());
            publishIfReady(ready, now);
            updateShelf(ready.report().calendarZone(), now);
        }));
    }

    private void pinLegacy(ReportRelease release) {
        var report = published.get(release.id());
        var edition = editions.get(release.id());
        if (report == null || report.release() != null || edition == null || !release.equals(edition.resources())
                || clock.millis() < edition.releaseMillis(report.calendarZone())) return;
        var pinned = report.withRelease(release);
        try {
            save(new Saved(pinned, null), REPORT_SUFFIX);
            published.put(report.id(), pinned);
            publishCollection(collection.locked());
        } catch (IOException failure) {
            LOG.log(System.Logger.Level.WARNING, "Could not pin legacy Echo report " + report.id(), failure);
        }
    }

    private static List<WeekStore.CommittedFile> editionFiles(ReportEdition edition, WeekStore store,
                                                              List<WeekStore.CommittedFile> files) {
        var start = store.week(startsAt(edition, store.calendarZone));
        var end = store.week(edition.end().atStartOfDay(store.calendarZone).toInstant().toEpochMilli());
        return files.stream().filter(file -> {
            var week = LocalDate.parse(file.path().getFileName().toString().substring(0, 10));
            return !week.isBefore(start) && !week.isAfter(end);
        }).toList();
    }

    private record History(ReportStatistics stats, int damage, CoverTier tier) {}

    private static ReportAudio readAudio(Properties data, long listeningMs) {
        try {
            var audio = JSON.fromJson(data.getProperty("audioV1"), ReportAudio.class);
            if (audio != null && audio.listeningMs() == listeningMs) return audio;
        } catch (RuntimeException malformed) {
            // Optional analysis must never make an existing collectible unreadable.
        }
        return ReportAudio.empty(listeningMs);
    }

    private static History scan(ReportEdition edition, WeekStore store, List<WeekStore.CommittedFile> files) throws IOException {
        var eligibility = new ReportStatistics(edition, store.calendarZone);
        var audio = AudioMeasurements.load(store.root);
        var stats = new ReportStatistics(edition, store.calendarZone, audio);
        long until = edition.end().atStartOfDay(store.calendarZone).toInstant().toEpochMilli();
        var seen = new HashSet<String>();
        int[] damage = {0};
        var input = ReportHistory.capture(files, store.root).input(edition, store.calendarZone, store.root);
        input.readEvents(event -> {
            if (event.type().equals("track.snapshot") && event.utcMillis() < until) audio.snapshot(event);
            if (event.type().equals("play.interval") && seen.add(event.id())) eligibility.accept(event);
        }, ignored -> {});
        seen.clear();
        input.readStatisticsEvents(event -> {
            if (event.type().startsWith("play.") && seen.add(event.id())) stats.accept(event);
        }, ignored -> damage[0]++);
        return new History(stats, damage[0], eligibility.coverTier());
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
        progress.remove(id);
        settled.remove(id);
        progressReaders.remove(id);
    }

    private void publishCollection(List<LockedEdition> locked) {
        var sorted = published.values().stream()
                .sorted(Comparator.comparing(ListeningReport::start).reversed().thenComparing(ListeningReport::id))
                .toList();
        var releases = new HashMap<String, ReportRelease>();
        for (var edition : editions.values()) {
            if (edition.resources() != null) releases.put(edition.id(), edition.resources());
        }
        List<PreviewEdition> previews = unlockedPreview ? editions.values().stream()
                .filter(edition -> !published.containsKey(edition.id()))
                .sorted(Comparator.comparing(ReportEdition::start).reversed())
                .map(edition -> new PreviewEdition(edition.id(), edition.start(), edition.yearly(),
                        edition.resources() != null ? edition.resources() : edition.cover()))
                .toList() : List.of();
        collection = new Collection(sorted, Set.copyOf(unread), locked, Map.copyOf(releases), previews);
    }

    private void loadCollection() {
        try (var files = Files.list(directory)) {
            for (var file : files.filter(path -> path.getFileName().toString().matches("[0-9]{4}(-[0-9]{2})?\\.(report|missed|ready)"))
                    .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).toList()) {
                var name = file.getFileName().toString();
                var id = name.substring(0, name.lastIndexOf('.'));
                boolean ready = name.endsWith(READY_SUFFIX);
                if (!ready) archived.add(id);
                if (name.endsWith(MISSED_SUFFIX)) continue;
                try {
                    var report = read(file, id, ready);
                    if (ready) {
                        settled.put(id, report);
                    } else {
                        published.put(id, report.report());
                        if (!Files.isRegularFile(directory.resolve(id + ".seen"), LinkOption.NOFOLLOW_LINKS)) unread.add(id);
                    }
                } catch (IOException | RuntimeException failure) {
                    LOG.log(System.Logger.Level.WARNING, "Could not read Echo report " + file, failure);
                }
            }
            settled.keySet().removeAll(archived);
            publishCollection(List.of());
        } catch (NoSuchFileException ignored) {
            // The collection directory is created with the first report.
        } catch (IOException failure) {
            LOG.log(System.Logger.Level.WARNING, "Could not read the Echo report collection", failure);
        }
    }

    private void save(Saved snapshot, String suffix) throws IOException {
        var report = snapshot.report();
        var data = new Properties();
        data.setProperty("schema", "5");
        data.setProperty("audioV1", JSON.toJson(report.audio()));
        data.setProperty("coverTier", report.coverTier().name());
        if (report.release() != null) {
            data.setProperty("resourceVersion", report.release().version());
            data.setProperty("resourceSha256", report.release().sha256());
        }
        if (snapshot.history() != null) data.setProperty("history", snapshot.history().encode());
        if (report.programResult() != null) data.setProperty("programResult", report.programResult());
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
        Files.move(pending, directory.resolve(report.id() + suffix),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static Saved read(Path file, String id, boolean ready) throws IOException {
        var data = new Properties();
        try (var in = Files.newInputStream(file)) {
            data.load(in);
        }
        var schema = data.getProperty("schema", "");
        var tier = switch (schema) {
            case "1" -> CoverTier.STATIC;
            case "2", "3", "4", "5" -> CoverTier.valueOf(data.getProperty("coverTier", ""));
            default -> throw new IOException("Unsupported Echo report schema");
        };
        if (tier == CoverTier.NONE) throw new IOException("Uncollectible Echo report");
        // Earlier pending reports could point at the cover-only bundle available at settlement.
        boolean pinned = !ready || "5".equals(schema) || data.containsKey("programResult");
        var resource = pinned && data.containsKey("resourceVersion")
                ? new ReportRelease(id, data.getProperty("resourceVersion"), data.getProperty("resourceSha256", "")) : null;
        long listeningMs = Long.parseLong(data.getProperty("listeningMs"));
        var report = new ListeningReport(id, LocalDate.parse(data.getProperty("start")), LocalDate.parse(data.getProperty("end")),
                ZoneId.of(data.getProperty("zone")), Instant.parse(data.getProperty("generatedAt")),
                listeningMs, Long.parseLong(data.getProperty("playerActivityMs")),
                Long.parseLong(data.getProperty("playsStarted")), Integer.parseInt(data.getProperty("activeDays")),
                Integer.parseInt(data.getProperty("tracksHeard")), Integer.parseInt(data.getProperty("damagedFrames")),
                tier, resource, data.getProperty("programResult"), readAudio(data, listeningMs));
        var history = data.getProperty("history");
        return new Saved(report, history == null ? null : ReportHistory.decode(history));
    }
}
