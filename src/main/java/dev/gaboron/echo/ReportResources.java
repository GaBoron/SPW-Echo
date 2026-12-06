package dev.gaboron.echo;

import java.awt.Desktop;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.zip.ZipInputStream;

/** Fetches the release index and caches validated immutable bundles in the local Echo data directory. */
public final class ReportResources {
    private static final System.Logger LOG = System.getLogger(ReportResources.class.getName());
    private static final int MAX_INDEX = 128 * 1024;
    private static final int MAX_BUNDLE = 32 * 1024 * 1024;
    private static final long INDEX_REFRESH_MINUTES = 15;
    private static final long RETRY_MS = Duration.ofMinutes(2).toMillis();
    private static final String INDEX = "index.tsv";

    interface Source {
        byte[] read(String name, int limit) throws IOException;
    }

    private interface Validation {
        void check(byte[] bytes) throws IOException;
    }

    private final Path directory;
    private final Supplier<List<Source>> sources;
    private final Predicate<Path> recycle;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("echo-report-resources").factory());
    private final ConcurrentMap<ReportRelease, ReportAssets> verified = new ConcurrentHashMap<>();
    private final ConcurrentMap<ReportRelease, CompletableFuture<ReportAssets>> fetching = new ConcurrentHashMap<>();
    private final ConcurrentMap<ReportRelease, Long> failures = new ConcurrentHashMap<>();
    private volatile Set<ReportRelease> advertised = Set.of();
    private Function<List<ReportEdition>, CompletableFuture<Void>> applyIndex;
    private CompletableFuture<Void> indexRefresh;

    ReportResources(Path root) {
        this(root, () -> ReportDownloads.sources(""));
    }

    static ReportResources withMirror(Path root, Supplier<String> mirror) {
        return new ReportResources(root, () -> ReportDownloads.sources(mirror.get()));
    }

    ReportResources(Path root, Source source) {
        this(root, List.of(source));
    }

    ReportResources(Path root, List<Source> sources) {
        this(root, () -> sources);
    }

    private ReportResources(Path root, Supplier<List<Source>> sources) {
        this(root, sources, ReportResources::moveToTrash);
    }

    ReportResources(Path root, Supplier<List<Source>> sources, Predicate<Path> recycle) {
        var data = root.toAbsolutePath().normalize();
        directory = EchoCache.directory(data, "report-resources", data.resolve("report-resources"));
        this.sources = sources;
        this.recycle = recycle;
    }

    synchronized void followIndex(Function<List<ReportEdition>, CompletableFuture<Void>> apply) {
        applyIndex = apply;
        if (worker.isShutdown()) return;
        worker.execute(() -> {
            try (var input = Files.newInputStream(directory.resolve(INDEX))) {
                apply.apply(parseIndex(readBounded(input, MAX_INDEX)));
            } catch (NoSuchFileException ignored) {
                // Start with an empty shelf until the first index arrives.
            } catch (IOException failure) {
                LOG.log(System.Logger.Level.WARNING, "Could not read the cached Echo report index", failure);
            }
        });
        pollIndex();
    }

    private void pollIndex() {
        refreshIndex().whenComplete((ignored, failure) -> scheduleIndexPoll());
    }

    private synchronized void scheduleIndexPoll() {
        if (!worker.isShutdown()) worker.schedule(this::pollIndex, INDEX_REFRESH_MINUTES, TimeUnit.MINUTES);
    }

    synchronized CompletableFuture<Void> refreshIndex() {
        if (worker.isShutdown() || applyIndex == null) {
            return CompletableFuture.failedFuture(new IOException("Echo report index is unavailable"));
        }
        if (indexRefresh == null || indexRefresh.isDone()) {
            indexRefresh = CompletableFuture.supplyAsync(this::downloadIndex, worker)
                    .thenCompose(applyIndex)
                    .whenComplete((ignored, failure) -> {
                        if (failure != null) LOG.log(System.Logger.Level.WARNING, "Could not refresh the Echo report index", failure);
                    });
        }
        return indexRefresh.copy();
    }

    private List<ReportEdition> downloadIndex() {
        try {
            var bytes = fetch(INDEX, MAX_INDEX, ReportResources::parseIndex);
            var index = parseIndex(bytes);
            write(directory.resolve(INDEX), bytes);
            var online = new HashSet<ReportRelease>();
            for (var edition : index) {
                if (edition.resources() != null) online.add(edition.resources());
                if (edition.cover() != null) online.add(edition.cover());
            }
            advertised = Set.copyOf(online);
            LOG.log(System.Logger.Level.INFO,
                    "Refreshed Echo report resource index ({0} editions). Automatic refresh interval is {1} minutes.",
                    index.size(), INDEX_REFRESH_MINUTES);
            return index;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    public CompletableFuture<ReportAssets> request(ReportRelease release) {
        return request(release, false, false);
    }

    CompletableFuture<ReportAssets> requestCurrent(ReportRelease release, boolean retryNow) {
        var present = verified(release);
        if (present != null) return CompletableFuture.completedFuture(present);
        if (advertised.contains(release)) return request(release, retryNow, true);
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    var assets = loadCached(release);
                    if (assets != null) return assets;
                    throw new IOException("Saved Echo report resources are unavailable locally");
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }, worker);
        } catch (RejectedExecutionException closing) {
            return CompletableFuture.failedFuture(closing);
        }
    }

    private CompletableFuture<ReportAssets> request(ReportRelease release, boolean retryNow, boolean currentOnly) {
        var present = verified(release);
        if (present != null) return CompletableFuture.completedFuture(present);
        var retryAt = failures.get(release);
        if (!retryNow && retryAt != null && System.currentTimeMillis() < retryAt) {
            return CompletableFuture.failedFuture(new IOException("Echo report download will retry"));
        }
        if (retryNow) {
            fetching.computeIfPresent(release, (key, pending) -> pending.isCompletedExceptionally() ? null : pending);
        }
        if (worker.isShutdown()) return CompletableFuture.failedFuture(new IOException("Echo report downloads stopped"));
        var future = fetching.computeIfAbsent(release, key -> {
            try {
                return CompletableFuture.supplyAsync(() -> acquireUnchecked(key, currentOnly), worker);
            } catch (RejectedExecutionException closed) {
                return CompletableFuture.failedFuture(closed);
            }
        });
        future.whenComplete((assets, failure) -> fetching.remove(release, future));
        // Callers may cancel their own wait without interrupting another caller's shared download.
        return future.copy();
    }

    ReportAssets verified(ReportRelease release) {
        var assets = verified.get(release);
        if (assets != null && !Files.isRegularFile(assets.archive(), LinkOption.NOFOLLOW_LINKS)) {
            verified.remove(release, assets);
            return null;
        }
        return assets;
    }

    Path programJar(ReportRelease release) throws IOException {
        var assets = verified(release);
        if (assets == null || !assets.hasProgram()) throw new IOException("No verified Echo report program");
        return extractJar(release, assets.archive(), ReportAssets.PROGRAM, ".jar");
    }

    Path coverJar(ReportRelease release) throws IOException {
        var assets = verified(release);
        if (assets == null || !assets.hasCoverProgram()) throw new IOException("No verified Echo cover program");
        return extractJar(release, assets.archive(), ReportAssets.COVER_PROGRAM, ".cover.jar");
    }

    private Path extractJar(ReportRelease release, Path archive, String entryName, String suffix) throws IOException {
        byte[] bundle;
        try (var input = Files.newInputStream(archive)) {
            bundle = readBounded(input, MAX_BUNDLE);
        }
        if (!hash(bundle).equals(release.sha256())) throw new IOException("Echo report bundle checksum mismatch");
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bundle))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (!entry.isDirectory() && entry.getName().equals(entryName)) {
                    var jar = archive.resolveSibling(archive.getFileName() + suffix);
                    write(jar, readBounded(zip, ReportAssets.MAX_PROGRAM));
                    return jar;
                }
            }
        }
        throw new IOException("Missing Echo report resource " + entryName);
    }

    private Path archive(ReportRelease release) {
        var folder = release.coverOnly() ? directory.resolve("covers") : directory;
        return folder.resolve(release.id()).resolve(release.version() + "-" + release.sha256() + ".zip");
    }

    private ReportAssets loadCached(ReportRelease release) throws IOException {
        var known = verified(release);
        if (known != null) return known;
        var assets = local(archive(release), release);
        if (assets != null) verified.put(release, assets);
        return assets;
    }

    private ReportAssets acquireUnchecked(ReportRelease release, boolean currentOnly) {
        try {
            var file = archive(release);
            var assets = loadCached(release);
            if (assets == null) {
                if (currentOnly && !advertised.contains(release)) throw new IOException("Echo report release was superseded");
                byte[] bytes = fetch(release.bundleName(), MAX_BUNDLE, candidate -> {
                    if (!hash(candidate).equals(release.sha256())) throw new IOException("Echo report bundle checksum mismatch");
                });
                Files.createDirectories(file.getParent());
                var staged = stage(file, bytes);
                readAssets(staged, release);
                Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                assets = readAssets(file, release);
            }
            verified.put(release, assets);
            failures.remove(release);
            return assets;
        } catch (IOException failure) {
            failures.put(release, System.currentTimeMillis() + RETRY_MS);
            LOG.log(System.Logger.Level.WARNING, "Could not cache Echo report resources for " + release.id(), failure);
            throw new UncheckedIOException(failure);
        }
    }

    void recycleSuperseded(ReportRelease current, Set<ReportRelease> inUse) {
        try {
            worker.execute(() -> recycleOlderFiles(current, inUse));
        } catch (RejectedExecutionException closing) {
            if (!worker.isShutdown()) throw closing;
        }
    }

    private void recycleOlderFiles(ReportRelease current, Set<ReportRelease> inUse) {
        var keep = archive(current);
        var folder = keep.getParent();
        if (!advertised.contains(current) || verified(current) == null) return;
        try {
            if (!folder.equals(folder.toRealPath())) return;
            try (var files = Files.list(folder)) {
                for (var file : files.toList()) {
                    var name = file.getFileName().toString();
                    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                            || !name.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,31}-[0-9a-f]{64}\\.zip(?:\\.(?:cover\\.)?jar)?")) continue;
                    String bundle = name.substring(0, name.lastIndexOf(".zip") + 4);
                    var archive = folder.resolve(bundle);
                    if (archive.equals(keep) || inUse.stream().anyMatch(release -> archive(release).equals(archive))) continue;
                    if (recycle.test(file)) {
                        verified.entrySet().removeIf(entry -> entry.getValue().archive().equals(file));
                    } else {
                        LOG.log(System.Logger.Level.DEBUG, "Could not recycle superseded Echo resource " + file);
                    }
                }
            }
        } catch (IOException | SecurityException failure) {
            LOG.log(System.Logger.Level.WARNING, "Could not recycle superseded Echo report resources", failure);
        }
    }

    private static boolean moveToTrash(Path file) {
        if (!Desktop.isDesktopSupported()) return false;
        var desktop = Desktop.getDesktop();
        return desktop.isSupported(Desktop.Action.MOVE_TO_TRASH) && desktop.moveToTrash(file.toFile());
    }

    private static ReportAssets local(Path file, ReportRelease release) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        try (var input = Files.newInputStream(file)) {
            if (!hash(readBounded(input, MAX_BUNDLE)).equals(release.sha256())) return null;
        }
        return readAssets(file, release);
    }

    private static ReportAssets readAssets(Path file, ReportRelease release) throws IOException {
        var assets = ReportAssets.read(file);
        if (release.coverOnly() && (assets.hasProgram() || !assets.pages().isEmpty())) {
            throw new IOException("Pre-release cover contains report body resources");
        }
        return assets;
    }

    private static List<ReportEdition> parseIndex(byte[] bytes) throws IOException {
        return ReportEdition.read(new StringReader(new String(bytes, StandardCharsets.UTF_8)));
    }

    private byte[] fetch(String name, int limit, Validation validation) throws IOException {
        var unavailable = new IOException("No source supplied a valid Echo report resource: " + name);
        for (var source : sources.get()) {
            try {
                var bytes = source.read(name, limit);
                if (bytes == null) continue;
                validation.check(bytes);
                return bytes;
            } catch (IOException failure) {
                unavailable.addSuppressed(failure);
            }
        }
        throw unavailable;
    }

    static byte[] readBounded(InputStream input, int limit) throws IOException {
        var bytes = input.readNBytes(limit + 1);
        if (bytes.length > limit) throw new IOException("Echo report resource exceeds size limit");
        return bytes;
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Path stage(Path file, byte[] bytes) throws IOException {
        var staged = file.resolveSibling(file.getFileName() + ".part");
        try (var channel = FileChannel.open(staged, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE)) {
            var data = ByteBuffer.wrap(bytes);
            while (data.hasRemaining()) channel.write(data);
            channel.force(true);
        }
        return staged;
    }

    private static void write(Path file, byte[] bytes) throws IOException {
        Files.createDirectories(file.getParent());
        Files.move(stage(file, bytes), file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    synchronized void close() {
        worker.shutdownNow();
        if (indexRefresh != null) indexRefresh.cancel(false);
        fetching.values().forEach(future -> future.cancel(false));
    }
}
