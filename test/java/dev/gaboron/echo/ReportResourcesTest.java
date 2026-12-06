package dev.gaboron.echo;

import org.junit.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.time.*;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.tools.ToolProvider;

import static org.junit.Assert.*;

public class ReportResourcesTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Instant BOUNDARY = Instant.parse("2026-12-31T16:00:00Z");
    private static final Clock CLOCK = Clock.fixed(BOUNDARY.plusSeconds(15), ZONE);

    @Test public void historicalHostListeningAppearsInPreviewWithoutCreatingACollection() throws Exception {
        var root = root();
        var store = new WeekStore(root, ZONE);
        store.initialize();
        long start = BOUNDARY.minus(Duration.ofHours(26)).toEpochMilli();
        var time = new Moment(start, 0, ZONE.getId(), 8 * 3_600);
        long duration = Duration.ofHours(20).toMillis();
        store.append(List.of(new EchoEvent(time, "host-listen", 1, HostListeningCapture.BACKFILL, "spw.listen",
                null, "spw:track", "one-listen", Map.of("elapsedMs", Long.toString(duration)), null, null)));
        var bytes = bundle("封面");
        var release = release("v1", bytes);
        ReportResources.Source source = (name, limit) -> name.equals("index.tsv") ? index(release) : bytes;
        var preview = new ReportService(root, CLOCK, new ReportResources(root, source),
                id -> CompletableFuture.completedFuture(null), () -> "local", true);
        try {
            preview.start(ZONE);
            await(() -> preview.collection().previews().size() == 1);
            var statistics = preview.requestPreview(preview.collection().previews().getFirst()).get(5, TimeUnit.SECONDS).statistics();
            assertEquals(duration, statistics.listeningMs());
            assertEquals(1, statistics.tracksHeard());
            assertEquals(CoverTier.NONE, statistics.coverTier());
        } finally {
            preview.close();
        }
        var standard = new ReportService(root, CLOCK, new ReportResources(root, source));
        try {
            standard.start(ZONE);
            await(() -> standard.due(CLOCK.millis()));
            standard.prepare(store, CLOCK.millis());
            await(() -> Files.isRegularFile(root.resolve("reports/2026-12.missed")));
            assertTrue(standard.collection().reports().isEmpty());
            assertTrue(standard.collection().unread().isEmpty());
            assertFalse(Files.exists(root.resolve("reports/2026-12.ready")));
        } finally {
            standard.close();
        }
    }

    @Test public void movesExistingReportCacheForOfflineReading() throws Exception {
        var root = root();
        var bytes = bundle("封面");
        var release = release("v1", bytes);
        var legacy = Files.createDirectories(root.resolve("report-resources").resolve(release.id()));
        Files.write(legacy.resolve(release.version() + "-" + release.sha256() + ".zip"), bytes);
        var resources = new ReportResources(root, (name, limit) -> { throw new IOException("offline"); });
        try {
            var saved = resources.request(release).get(5, TimeUnit.SECONDS);
            assertNotNull(saved);
            assertTrue(saved.archive().startsWith(root.toAbsolutePath().resolve("cache/report-resources")));
            assertFalse(Files.exists(root.resolve("report-resources")));
        } finally {
            resources.close();
        }
    }

    @Test public void unlockedBuildResolvesArtworkForPreviewAndCollectedPages() throws Exception {
        var root = root();
        var store = new WeekStore(root, ZONE);
        store.initialize();
        appendListening(store);
        var portrait = Files.createDirectories(root.resolve("artist-portraits")).resolve("Test Artist.jpg");
        ImageIO.write(new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "jpg", portrait.toFile());
        var artwork = Files.readAllBytes(portrait);
        var bundle = bundle("Artwork", artworkProgram(root));
        var release = release("v1", bundle);
        ReportResources.Source source = (name, limit) -> {
            if (name.equals("index.tsv")) return index(release);
            if (name.equals(release.bundleName())) return bundle;
            throw new IOException("Unexpected resource " + name);
        };
        Function<String, CompletionStage<byte[]>> covers = id -> {
            assertEquals("test-track", id);
            return CompletableFuture.completedFuture(artwork);
        };
        var reports = root.resolve("reports");
        var preview = new ReportService(root, CLOCK, new ReportResources(root, source), covers, () -> "local", true);
        try {
            preview.start(ZONE);
            await(() -> preview.collection().previews().size() == 1);
            preview.requestPreview(preview.collection().previews().getFirst()).get(5, TimeUnit.SECONDS);
            assertTrue(Files.isDirectory(root.resolve("cache/preview-artwork").resolve(release.id() + ".artwork")));
            assertFalse(Files.exists(reports.resolve(release.id() + ".artwork")));
            assertFalse(Files.exists(reports.resolve(release.id() + ".report")));
        } finally {
            preview.close();
        }

        var standard = new ReportService(root, CLOCK, new ReportResources(root, source));
        try {
            standard.start(ZONE);
            await(() -> standard.due(CLOCK.millis()));
            standard.prepare(store, CLOCK.millis());
            await(() -> standard.collection().reports().size() == 1);
        } finally {
            standard.close();
        }

        var unlocked = new ReportService(root, CLOCK, new ReportResources(root, source), covers, () -> "local", true);
        try {
            unlocked.start(ZONE);
            await(() -> unlocked.collection().reports().size() == 1);
            unlocked.requestPages(release.id()).get(5, TimeUnit.SECONDS);
            assertTrue(Files.isDirectory(reports.resolve(release.id() + ".artwork")));
        } finally {
            unlocked.close();
        }
    }

    @Test public void coverMetadataSelectsOneOptionalMotionSource() throws IOException {
        var archive = root().resolve("artwork.zip");
        String frames = "motion.frames=2\nmotion.columns=2\nmotion.frameMillis=100\n";

        writeArtwork(archive, "", false, null);
        assertFalse(ReportAssets.read(archive).hasMotion());

        writeArtwork(archive, "", false, new byte[]{1});
        var programmed = ReportAssets.read(archive);
        assertTrue(programmed.hasMotion());
        assertTrue(programmed.hasCoverProgram());
        assertNull(programmed.motion());

        writeArtwork(archive, frames, true, null);
        var legacy = ReportAssets.read(archive);
        assertFalse(legacy.hasCoverProgram());
        assertEquals(new ReportAssets.Motion(2, 2, 100), legacy.motion());

        writeArtwork(archive, frames, true, new byte[]{1});
        assertThrows(IOException.class, () -> ReportAssets.read(archive));
    }

    @Test public void previewCoverProgramIsExtractedOnlyFromAnIntactVerifiedBundle() throws Exception {
        var root = root();
        var source = root.resolve("source.zip");
        byte[] coverProgram = {1, 2, 3};
        writeArtwork(source, "", false, coverProgram);
        byte[] download = Files.readAllBytes(source);
        var release = new ReportRelease("2026-12", "v1", release("v1", download).sha256(), true);
        var resources = new ReportResources(root, (name, limit) -> download);
        try {
            assertThrows(IOException.class, () -> resources.coverJar(release));
            var assets = resources.request(release).get(3, TimeUnit.SECONDS);
            assertFalse(assets.hasBody());
            assertArrayEquals(coverProgram, Files.readAllBytes(resources.coverJar(release)));
            writeArtwork(assets.archive(), "", false, new byte[]{4, 5, 6});
            assertThrows(IOException.class, () -> resources.coverJar(release));
        } finally {
            resources.close();
        }
    }

    @Test public void aCollectedBundleIsPinnedAcrossIndexUpdatesAndAvailableOffline() throws Exception {
        var root = root();
        var store = new WeekStore(root, ZONE);
        store.initialize();
        appendListening(store);
        var firstBundle = bundle("首版");
        var first = release("v1", firstBundle);
        var initial = new ReportResources(root, (name, limit) -> switch (name) {
            case "index.tsv" -> index(first);
            default -> {
                if (!name.equals(first.bundleName())) throw new IOException("Unexpected resource");
                yield firstBundle;
            }
        });
        var service = new ReportService(root, CLOCK, initial);
        try {
            service.start(ZONE);
            await(() -> service.due(CLOCK.millis()));
            service.prepare(store, CLOCK.millis());
            await(() -> service.collection().reports().size() == 1);
            var report = service.collection().reports().getFirst();
            assertEquals(first, report.release());
            assertEquals(CoverTier.DYNAMIC, report.coverTier());
            var assets = service.requestAssets(first).get(3, TimeUnit.SECONDS);
            assertEquals("首版", assets.title());
            assertEquals("每期正文", assets.pages().getFirst().title());
            assertTrue(Files.isRegularFile(assets.archive()));
        } finally {
            service.close();
        }

        var newer = release("v2", bundle("次版"));
        var reopened = new ReportResources(root, (name, limit) -> {
            if (name.equals("index.tsv")) return index(newer);
            throw new IOException("This version is no longer online");
        });
        var offline = new ReportService(root, CLOCK, reopened);
        try {
            offline.start(ZONE);
            await(() -> newer.equals(offline.collection().releases().get("2026-12")));
            assertEquals(first, offline.collection().reports().getFirst().release());
            assertEquals("首版", offline.requestAssets(first).get(3, TimeUnit.SECONDS).title());
        } finally {
            offline.close();
        }
    }

    @Test public void aCompatibleUpdateRecyclesTheOldBundleAndReusesSavedStatistics() throws Exception {
        var root = root();
        var store = new WeekStore(root, ZONE);
        store.initialize();
        appendListening(store);
        var time = new Moment(BOUNDARY.toEpochMilli() - 1_000, 1, ZONE.getId(), 8 * 3_600);
        store.append(List.of(new EchoEvent(time, "fixture", 42, "test.fact", "host", "p", "r", "parent",
                Map.of("example", "retained"), time.utc() - 100, null)));
        var firstBytes = bundle("首版", program(root));
        var incompatibleBytes = bundle("无兼容程序");
        var updatedBytes = bundle("新版", program(root, true));
        var first = release("v1", firstBytes);
        var incompatible = release("v2", incompatibleBytes);
        var updated = release("v3", updatedBytes);
        var manifest = new AtomicReference<>(index(first));
        var bundles = Map.of(first.bundleName(), firstBytes, incompatible.bundleName(), incompatibleBytes,
                updated.bundleName(), updatedBytes);
        var requests = new CopyOnWriteArrayList<String>();
        var trash = Files.createDirectory(root.resolve("recycled"));
        ReportResources.Source source = (name, limit) -> {
            requests.add(name);
            if (name.equals("index.tsv")) return manifest.get();
            var bytes = bundles.get(name);
            if (bytes == null) throw new IOException("Unexpected resource " + name);
            return bytes;
        };
        var files = new ReportResources(root, () -> List.of(source), file -> {
            try {
                Files.move(file, trash.resolve(file.getFileName()));
                return true;
            } catch (IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        });
        var service = new ReportService(root, CLOCK, files);
        ListeningReport saved;
        try {
            service.start(ZONE);
            await(() -> service.due(CLOCK.millis()));
            service.prepare(store, CLOCK.millis());
            await(() -> service.collection().reports().size() == 1);
            saved = service.collection().reports().getFirst();
            assertEquals(first, saved.release());
            var oldArchive = service.requestAssets(first).get(3, TimeUnit.SECONDS).archive();

            requests.clear();
            assertTrue(service.refreshResources(ignored -> {}).get(3, TimeUnit.SECONDS).complete());
            assertEquals(List.of("index.tsv"), requests);

            manifest.set(index(incompatible));
            requests.clear();
            assertFalse(service.refreshResources(ignored -> {}).get(3, TimeUnit.SECONDS).complete());
            assertEquals(List.of("index.tsv", incompatible.bundleName()), requests);
            assertEquals(saved, service.collection().reports().getFirst());
            assertTrue(Files.isRegularFile(oldArchive));

            manifest.set(index(updated));
            requests.clear();
            assertTrue(service.refreshResources(ignored -> {}).get(3, TimeUnit.SECONDS).complete());
            assertEquals(List.of("index.tsv", updated.bundleName()), requests);
            assertEquals(saved.withRelease(updated), service.collection().reports().getFirst());
            await(() -> Files.isRegularFile(trash.resolve(oldArchive.getFileName())));
            assertFalse(Files.exists(oldArchive));
            assertThrows(ExecutionException.class, () -> service.requestAssets(first).get(3, TimeUnit.SECONDS));
            assertTrue(service.requestPages(first.id()).get(3, TimeUnit.SECONDS).isEmpty());
            assertEquals(List.of("index.tsv", updated.bundleName()), requests);
        } finally {
            service.close();
        }

        var offline = new ReportService(root, CLOCK, new ReportResources(root, (name, limit) -> {
            throw new IOException("Offline");
        }));
        try {
            offline.start(ZONE, List::of);
            await(() -> offline.collection().reports().size() == 1);
            assertEquals(saved.withRelease(updated), offline.collection().reports().getFirst());
            assertTrue(offline.requestPages(first.id()).get(3, TimeUnit.SECONDS).isEmpty());
        } finally {
            offline.close();
        }
    }

    @Test public void mismatchedDigestsAndIncompleteBundlesNeverBecomeAvailable() throws Exception {
        var root = root();
        var valid = bundle("封面");
        var damaged = "invalid zip".getBytes(StandardCharsets.UTF_8);
        var resources = new ReportResources(root, (name, limit) -> damaged);
        try {
            assertRejected(resources, release("v1", valid));
            assertRejected(resources, release("v2", damaged));
            var directory = root.resolve("cache/report-resources").resolve("2026-12");
            try (var files = Files.list(directory)) {
                assertFalse(files.anyMatch(file -> file.getFileName().toString().endsWith(".zip")));
            }
        } finally {
            resources.close();
        }
    }

    @Test public void triesEachSourceUntilTheCatalogAndBundleAreValid() throws Exception {
        var root = root();
        var bytes = bundle("备用资源");
        var release = release("v1", bytes);
        var resources = new ReportResources(root, List.of(
                (name, limit) -> { throw new IOException("HTTP 403"); },
                (name, limit) -> "<html>upstream error</html>".getBytes(StandardCharsets.UTF_8),
                (name, limit) -> name.equals("index.tsv") ? index(release) : bytes));
        try {
            var editions = new CompletableFuture<List<ReportEdition>>();
            resources.followIndex(latest -> {
                editions.complete(latest);
                return CompletableFuture.completedFuture(null);
            });
            assertEquals(release, editions.get(3, TimeUnit.SECONDS).getFirst().resources());
            assertEquals("备用资源", resources.request(release).get(3, TimeUnit.SECONDS).title());
        } finally {
            resources.close();
        }
    }

    @Test public void openingTheShelfSharesStartupCheckAndRetriesOnlyUncachedAccessibleResources() throws Exception {
        var root = root();
        var coverBytes = coverBundle();
        var hash = release("v1", coverBytes).sha256();
        var month = new ReportRelease("2027-01", "v1", hash, true);
        var year = new ReportRelease("2027", "v1", hash, true);
        var old = release("v1", bundle("旧报告"));
        var future = new ReportRelease("2027-02", "v1", hash, true);
        var checkStarted = new CountDownLatch(1);
        var finishCheck = new CountDownLatch(1);
        var catalogAvailable = new AtomicBoolean(true);
        var yearAvailable = new AtomicBoolean();
        var requests = new CopyOnWriteArrayList<String>();
        var resources = new ReportResources(root, (name, limit) -> {
            requests.add(name);
            if (name.equals("index.tsv")) {
                if (!catalogAvailable.get()) throw new IOException("Unavailable catalog");
                checkStarted.countDown();
                try {
                    if (!finishCheck.await(5, TimeUnit.SECONDS)) throw new IOException("Test catalog check timed out");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException(interrupted);
                }
                return index(month, year, old, future);
            }
            if (name.equals(month.bundleName()) || name.equals(year.bundleName()) && yearAvailable.get()) return coverBytes;
            throw new IOException("Unavailable resource " + name);
        });
        var service = new ReportService(root, CLOCK, resources);
        try {
            service.start(ZONE);
            assertTrue(checkStarted.await(3, TimeUnit.SECONDS));
            var progress = new ArrayList<Integer>();
            var opening = service.refreshResources(progress::add);
            finishCheck.countDown();
            var first = opening.get(3, TimeUnit.SECONDS);
            assertFalse(first.complete());
            assertEquals(List.of(month), List.copyOf(first.assets().keySet()));
            assertEquals(List.of(15, 52, 90), progress);
            assertEquals(List.of("index.tsv", month.bundleName(), year.bundleName()), requests);

            requests.clear();
            catalogAvailable.set(false);
            var unavailable = service.refreshResources(ignored -> {});
            assertThrows(ExecutionException.class, () -> unavailable.get(3, TimeUnit.SECONDS));
            assertEquals(List.of("index.tsv"), requests);
            assertEquals(2, service.collection().locked().size());

            requests.clear();
            catalogAvailable.set(true);
            yearAvailable.set(true);
            var second = service.refreshResources(ignored -> {}).get(3, TimeUnit.SECONDS);
            assertTrue(second.complete());
            assertTrue(second.assets().keySet().containsAll(List.of(month, year)));
            assertEquals(List.of("index.tsv", year.bundleName()), requests);
            assertEquals(List.of(month.id(), year.id()), service.collection().locked().stream()
                    .map(ReportService.LockedEdition::id).toList());
        } finally {
            finishCheck.countDown();
            service.close();
        }
    }

    @Test public void openingTheShelfPublishesAnEligibleReportBeforeReturningComplete() throws Exception {
        var root = root();
        var store = new WeekStore(root, ZONE);
        store.initialize();
        appendListening(store);
        var bytes = bundle("已发行");
        var release = release("v1", bytes);
        var preview = new ReportRelease(release.id(), "v1", release("v1", coverBundle()).sha256(), true);
        var catalog = new AtomicReference<>(index(preview));
        var requests = new CopyOnWriteArrayList<String>();
        var service = new ReportService(root, CLOCK, new ReportResources(root, (name, limit) -> {
            requests.add(name);
            if (name.equals("index.tsv")) return catalog.get();
            if (name.equals(release.bundleName())) return bytes;
            throw new IOException("Unexpected resource " + name);
        }));
        try {
            service.start(ZONE);
            await(() -> service.due(CLOCK.millis()));
            service.prepare(store, CLOCK.millis());
            await(() -> service.collection().locked().stream().anyMatch(ReportService.LockedEdition::settled));
            catalog.set(index(release, preview));
            requests.clear();

            var updated = service.refreshResources(ignored -> {}).get(3, TimeUnit.SECONDS);
            assertTrue(updated.complete());
            assertEquals(List.of("index.tsv", release.bundleName()), requests);
            assertEquals(release, service.collection().reports().getFirst().release());
            assertTrue(service.collection().locked().isEmpty());
        } finally {
            service.close();
        }
    }

    @Test public void resolvesResourcesUnderAnExplicitHttpsMirror() {
        var mirror = ReportDownloads.mirror(" https://reports.example.org/echo ");
        assertEquals("https://reports.example.org/echo/index.tsv", mirror.resolve("index.tsv").toString());
        assertNull(ReportDownloads.mirror("http://reports.example.org/echo"));
        assertNull(ReportDownloads.mirror("https://username:password@reports.example.org/echo"));
    }

    @Test public void cdnCatalogMustBeSignedByThePublisher() throws IOException {
        byte[] signed = Base64.getDecoder().decode(
                "j1Help1VSuRjtdx9HLoD3F7PQKVXdfoemUGsWG/5vXWEFbKfq4HoAsNYI2UyhAenTCSIVKyoCvTwJPnBzJFrB"
                + "mVjaG8tcmVwb3J0cy12MQ0KI3BlcmlvZAkyMDI3LTAxDQojcGVyaW9kCTIwMjcNCg==");
        assertEquals("echo-reports-v1\r\n#period\t2027-01\r\n#period\t2027\r\n",
                new String(ReportDownloads.verifyIndex(signed), StandardCharsets.UTF_8));
        signed[signed.length - 4] ^= 1;
        assertThrows(IOException.class, () -> ReportDownloads.verifyIndex(signed));
    }

    @Test public void aProgramReadsFrozenRawHistoryAndReopensWithSavedResults() throws Exception {
        var root = root();
        var store = new WeekStore(root, ZONE);
        store.initialize();
        appendListening(store);
        long prior = BOUNDARY.minus(Duration.ofDays(45)).toEpochMilli();
        var moment = new Moment(prior, 73, ZONE.getId(), 8 * 3_600);
        store.append(List.of(new EchoEvent(moment, "history", 42, "test.fact", "host", "p", "r", "parent",
                Map.of("example", "retained"), prior - 12, "batch")));
        var bundle = bundle("示例", program(root));
        var release = release("v2", bundle);
        var coverBundle = coverBundle();
        var cover = new ReportRelease("2026-12", "v1", release("v1", coverBundle).sha256(), true);
        var archive = root.resolve("reports").resolve("2026-12.report");
        var snapshot = root.resolve("reports").resolve("2026-12.ready");
        var waiting = new ReportService(root, CLOCK, new ReportResources(root, (name, limit) -> {
            if (name.equals("index.tsv")) return index(cover);
            if (name.equals(cover.bundleName())) return coverBundle;
            throw new IOException("No official release yet");
        }));
        try {
            waiting.start(ZONE);
            await(() -> waiting.due(CLOCK.millis()));
            waiting.prepare(store, CLOCK.millis());
            await(() -> waiting.collection().locked().stream().anyMatch(ReportService.LockedEdition::settled));
            assertEquals(cover, waiting.collection().locked().getFirst().cover());
            assertEquals("预发行封面", waiting.requestAssets(cover).get(3, TimeUnit.SECONDS).title());
            var saved = new Properties();
            try (var input = Files.newInputStream(snapshot)) { saved.load(input); }
            assertTrue(saved.containsKey("history"));
            assertFalse(saved.containsKey("resourceVersion"));
            assertFalse(Files.exists(archive));
            assertTrue(waiting.collection().unread().isEmpty());
            assertFalse(waiting.due(CLOCK.millis()));
        } finally {
            waiting.close();
        }

        // A pending snapshot from the previous plugin may have already pinned the cover bundle.
        var oldSnapshot = new Properties();
        try (var input = Files.newInputStream(snapshot)) { oldSnapshot.load(input); }
        oldSnapshot.setProperty("schema", "4");
        oldSnapshot.setProperty("resourceVersion", cover.version());
        oldSnapshot.setProperty("resourceSha256", cover.sha256());
        try (var output = Files.newOutputStream(snapshot)) { oldSnapshot.store(output, null); }

        store.append(List.of(new EchoEvent(moment, "late", 1, "test.fact", "echo", null, null, null,
                Map.of("example", "late"), null, null)));
        var service = new ReportService(root, CLOCK, new ReportResources(root, (name, limit) -> {
            if (!name.equals(release.bundleName())) throw new IOException("Unexpected resource " + name);
            return bundle;
        }));
        Path extracted;
        String expected = "2026-12|Asia/Shanghai|history:42|73|28800|host|p|r|parent|batch|" + (prior - 12) + "|retained";
        try {
            long releaseAt = Instant.parse("2027-01-02T01:00:00Z").toEpochMilli();
            var catalog = new String(index(cover), StandardCharsets.UTF_8)
                    + release.id() + "\t" + release.version() + "\t" + release.sha256() + "\t2027-01-02T09:00\n";
            service.start(ZONE, () -> ReportEdition.read(new StringReader(catalog)));
            await(() -> service.due(releaseAt));
            assertFalse(service.due(releaseAt - 1));
            assertFalse(Files.exists(archive));
            assertEquals(cover, service.collection().locked().getFirst().cover());
            service.prepare(store, releaseAt);
            await(() -> service.collection().reports().size() == 1);
            var report = service.collection().reports().getFirst();
            assertEquals(release, report.release());
            assertEquals(CoverTier.DYNAMIC, report.coverTier());
            assertEquals(expected, new String(report.resultBytes(), StandardCharsets.UTF_8));
            assertTrue(service.collection().unread().contains(report.id()));
            assertTrue(service.requestPages(report.id()).get(3, TimeUnit.SECONDS).isEmpty());
            var verified = service.requestAssets(release).get(3, TimeUnit.SECONDS).archive();
            extracted = verified.resolveSibling(verified.getFileName() + ".jar");
        } finally {
            service.close();
        }

        Files.writeString(extracted, "An extracted JAR replacement must never be loaded");
        var offline = new ReportService(root, CLOCK, new ReportResources(root, (name, limit) -> {
            throw new IOException("Edition has been removed from the server");
        }));
        try {
            offline.start(ZONE, List::of);
            await(() -> offline.collection().reports().size() == 1);
            var report = offline.collection().reports().getFirst();
            assertEquals(expected, new String(report.resultBytes(), StandardCharsets.UTF_8));
            assertTrue(offline.requestPages(report.id()).get(3, TimeUnit.SECONDS).isEmpty());
        } finally {
            offline.close();
        }
    }

    @Test public void aCoverOnlyLegacyIndexEntryCannotBeCollected() throws Exception {
        var root = root();
        var store = new WeekStore(root, ZONE);
        store.initialize();
        appendListening(store);
        var bundle = coverBundle();
        var advertisedAsFull = release("v1", bundle);
        var resources = new ReportResources(root, (name, limit) -> bundle);
        var service = new ReportService(root, CLOCK, resources);
        try {
            resources.request(advertisedAsFull).get(3, TimeUnit.SECONDS);
            service.start(ZONE, () -> List.of(edition(advertisedAsFull)));
            await(() -> service.due(CLOCK.millis()));
            service.prepare(store, CLOCK.millis());
            await(() -> service.collection().locked().stream().anyMatch(ReportService.LockedEdition::settled));
            assertTrue(service.collection().reports().isEmpty());
            assertTrue(service.collection().unread().isEmpty());
            assertFalse(Files.exists(root.resolve("reports/2026-12.report")));
            var saved = new Properties();
            try (var input = Files.newInputStream(root.resolve("reports/2026-12.ready"))) { saved.load(input); }
            assertFalse(saved.containsKey("resourceVersion"));
        } finally {
            service.close();
        }
    }

    @Test public void anAnnouncedPeriodSettlesBeforeEitherBundleExists() throws Exception {
        var root = root();
        var store = new WeekStore(root, ZONE);
        store.initialize();
        appendListening(store);
        var service = new ReportService(root, CLOCK, new ReportResources(root, (name, limit) -> {
            throw new IOException("No bundles have been announced");
        }));
        try {
            service.start(ZONE, () -> ReportEdition.read(new StringReader("echo-reports-v1\n#period\t2026-12\n")));
            await(() -> service.due(CLOCK.millis()));
            service.prepare(store, CLOCK.millis());
            await(() -> service.collection().locked().stream().anyMatch(ReportService.LockedEdition::settled));
            var locked = service.collection().locked().getFirst();
            assertNull(locked.cover());
            assertEquals(CoverTier.DYNAMIC, locked.attained());
            assertTrue(service.collection().reports().isEmpty());
            assertFalse(service.due(CLOCK.millis()));
        } finally {
            service.close();
        }
    }

    @Test public void aBrokenProgramDoesNotPreventOtherEditionsFromSettling() throws Exception {
        var root = root();
        var store = new WeekStore(root, ZONE);
        store.initialize();
        appendListening(store);
        var invalid = bundle("坏 JAR", new byte[]{1});
        var month = release("v1", invalid);
        var artOnly = bundle("年报");
        var year = new ReportRelease("2026", "v1", release("v1", artOnly).sha256());
        var service = new ReportService(root, CLOCK, new ReportResources(root, (name, limit) -> {
            if (month.bundleName().equals(name)) return invalid;
            if (year.bundleName().equals(name)) return artOnly;
            throw new IOException("Unexpected resource " + name);
        }));
        try {
            service.start(ZONE, () -> List.of(edition(month), edition(year)));
            await(() -> service.due(CLOCK.millis()));
            service.prepare(store, CLOCK.millis());
            await(() -> service.collection().unread().contains(year.id()));
            assertEquals(List.of(year.id()), service.collection().reports().stream().map(ListeningReport::id).toList());
            assertTrue(Files.isRegularFile(root.resolve("reports").resolve("2026-12.ready")));
        } finally {
            service.close();
        }
    }

    private static ReportEdition edition(ReportRelease release) {
        return ReportEdition.create(release.id(), "", release);
    }

    private static void appendListening(WeekStore store) throws IOException {
        long end = BOUNDARY.toEpochMilli() - 1_000;
        long listening = Duration.ofHours(15).toMillis();
        var time = new Moment(end, 1, ZONE.getId(), 8 * 3_600);
        store.append(List.of(new EchoEvent(time, "fixture", 1, "play.interval", "echo", "play", "track",
                null, Map.of("elapsedMs", Long.toString(listening)), end - listening, null)));
    }

    private static byte[] program(Path root) throws Exception {
        return program(root, false);
    }

    private static byte[] program(Path root, boolean renderOnly) throws Exception {
        return compileProgram(root, """
                package fixture;

                import dev.gaboron.echo.reportapi.*;
                import java.io.IOException;
                import java.util.*;
                import static java.nio.charset.StandardCharsets.UTF_8;

                public class TestEdition implements ReportProgram {
                    public byte[] calculate(ReportInput input) throws IOException {
                        if (%s) throw new AssertionError("Saved statistics must be reused");
                        var facts = new StringJoiner(",");
                        input.readEvents(event -> {
                            if (!event.type().equals("test.fact")) return;
                            facts.add(String.join("|", event.id(), Long.toString(event.monotonicNanos()),
                                    Integer.toString(event.offsetSeconds()), event.source(), event.play(),
                                    event.resource(), event.related(), event.importBatch(),
                                    Long.toString(event.intervalStart()), event.data().get("example")));
                        }, damage -> { throw new AssertionError(damage); });
                        return (input.id() + "|" + input.calendarZone() + "|" + facts).getBytes(UTF_8);
                    }

                    public List<ReportPage> pages(byte[] result) {
                        if (!new String(result, UTF_8).endsWith("|retained")) throw new AssertionError("Wrong result");
                        return List.of();
                    }
                }
                """.formatted(renderOnly));
    }

    private static byte[] artworkProgram(Path root) throws Exception {
        return compileProgram(root, """
                package fixture;

                import dev.gaboron.echo.reportapi.*;
                import java.util.List;

                public class TestEdition implements ReportArtworkProgram {
                    public byte[] calculate(ReportInput input) {
                        return new byte[]{1};
                    }

                    public void prepareArtwork(byte[] result, ReportArtwork artwork) {}

                    public List<ReportPage> pages(byte[] result) {
                        throw new AssertionError("Expected artwork-aware pages");
                    }

                    public List<ReportPage> pages(byte[] result, ReportArtwork artwork) {
                        if (artwork.trackCover("spw:test-track") == null) throw new AssertionError("Cover missing");
                        if (artwork.artistPortrait(new ReportArtwork.Artist("Test Artist", "Song", "")) == null) {
                            throw new AssertionError("Portrait missing");
                        }
                        return List.of();
                    }
                }
                """);
    }

    private static byte[] compileProgram(Path root, String code) throws Exception {
        var source = Files.writeString(root.resolve("TestEdition.java"), code);
        var api = dev.gaboron.echo.reportapi.ReportProgram.class;
        var kotlin = Path.of(api.getProtectionDomain().getCodeSource().getLocation().toURI());
        var javaClasses = Path.of(dev.gaboron.echo.reportapi.ReportInput.class.getProtectionDomain().getCodeSource()
                .getLocation().toURI());
        int status = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", root.toString(),
                "-classpath", kotlin + java.io.File.pathSeparator + javaClasses, source.toString());
        assertEquals(0, status);
        var bytes = new ByteArrayOutputStream();
        try (var jar = new ZipOutputStream(bytes)) {
            addEntry(jar, "fixture/TestEdition.class", Files.readAllBytes(root.resolve("fixture/TestEdition.class")));
            addEntry(jar, "META-INF/services/" + api.getName(), "fixture.TestEdition\n".getBytes(StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }

    private static void assertRejected(ReportResources resources, ReportRelease release) {
        assertThrows(ExecutionException.class, () -> resources.request(release).get(3, TimeUnit.SECONDS));
        assertNull(resources.verified(release));
    }

    static byte[] bundle(String title) throws IOException {
        return bundle(title, null);
    }

    private static byte[] coverBundle() throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            addEntry(zip, "edition.properties", "schema=1\ncover.title=预发行封面\n".getBytes(StandardCharsets.UTF_8));
            addEntry(zip, "cover.webp", new byte[]{1});
        }
        return bytes.toByteArray();
    }

    private static byte[] bundle(String title, byte[] jar) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            addEntry(zip, "edition.properties",
                    ("schema=1\ncover.title=" + title + "\npages.count=1\npage.1.title=每期正文\n").getBytes(StandardCharsets.UTF_8));
            addEntry(zip, "cover.webp", new byte[]{1});
            if (jar != null) addEntry(zip, "program.jar", jar);
        }
        return bytes.toByteArray();
    }

    private static void addEntry(ZipOutputStream zip, String name, byte[] data) throws IOException {
        var entry = new ZipEntry(name);
        entry.setTime(0);
        zip.putNextEntry(entry);
        zip.write(data);
        zip.closeEntry();
    }

    private static void writeArtwork(Path path, String motion, boolean sheet, byte[] coverProgram) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            addEntry(zip, "edition.properties", ("schema=1\n" + motion).getBytes(StandardCharsets.UTF_8));
            addEntry(zip, "cover.webp", new byte[]{1});
            if (sheet) addEntry(zip, "motion.webp", new byte[]{1});
            if (coverProgram != null) addEntry(zip, "cover.jar", coverProgram);
        }
    }

    static ReportRelease release(String version, byte[] bundle) throws Exception {
        return new ReportRelease("2026-12", version, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bundle)));
    }

    private static byte[] index(ReportRelease... releases) {
        var index = new StringBuilder("echo-reports-v1\n");
        for (var release : releases) {
            if (release.coverOnly()) index.append("#cover\t");
            index.append(release.id()).append('\t').append(release.version()).append('\t').append(release.sha256()).append('\n');
        }
        return index.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static Path root() throws IOException {
        return Files.createTempDirectory(Files.createDirectories(Path.of("build", "test-fixtures")), "release-");
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(15);
        assertTrue(condition.getAsBoolean());
    }
}
