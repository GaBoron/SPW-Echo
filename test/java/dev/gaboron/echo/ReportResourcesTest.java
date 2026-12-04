package dev.gaboron.echo;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.*;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class ReportResourcesTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Instant BOUNDARY = Instant.parse("2026-12-31T16:00:00Z");
    private static final Clock CLOCK = Clock.fixed(BOUNDARY.plusSeconds(15), ZONE);

    @Test public void aCollectedBundleIsPinnedAcrossIndexUpdatesAndAvailableOffline() throws Exception {
        var root = root();
        var store = new WeekStore(root, ZONE);
        store.initialize();
        var end = BOUNDARY.toEpochMilli() - 1_000;
        long listening = Duration.ofHours(15).toMillis();
        var time = new Moment(end, 1, ZONE.getId(), 8 * 3_600);
        store.append(List.of(new EchoEvent(time, "fixture", 1, "play.interval", "echo", "play", "track",
                null, Map.of("elapsedMs", Long.toString(listening)), end - listening, null)));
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

    @Test public void mismatchedDigestsAndIncompleteBundlesNeverBecomeAvailable() throws Exception {
        var root = root();
        var valid = bundle("封面");
        var damaged = "invalid zip".getBytes(StandardCharsets.UTF_8);
        var resources = new ReportResources(root, (name, limit) -> damaged);
        try {
            assertRejected(resources, release("v1", valid));
            assertRejected(resources, release("v2", damaged));
            var directory = root.resolve("report-resources").resolve("2026-12");
            try (var files = Files.list(directory)) {
                assertFalse(files.anyMatch(file -> file.getFileName().toString().endsWith(".zip")));
            }
        } finally {
            resources.close();
        }
    }

    private static void assertRejected(ReportResources resources, ReportRelease release) {
        assertThrows(ExecutionException.class, () -> resources.request(release).get(3, TimeUnit.SECONDS));
        assertNull(resources.verified(release));
    }

    private static byte[] bundle(String title) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("edition.properties"));
            zip.write(("schema=1\ncover.title=" + title + "\npages.count=1\npage.1.title=每期正文\n")
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("cover.webp"));
            zip.write(1);
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private static ReportRelease release(String version, byte[] bundle) throws Exception {
        return new ReportRelease("2026-12", version, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bundle)));
    }

    private static byte[] index(ReportRelease release) {
        return ("echo-reports-v1\n" + release.id() + "\t" + release.version() + "\t" + release.sha256() + "\n")
                .getBytes(StandardCharsets.UTF_8);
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
