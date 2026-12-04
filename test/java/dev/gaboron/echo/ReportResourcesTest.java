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
import javax.tools.ToolProvider;

import static org.junit.Assert.*;

public class ReportResourcesTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Instant BOUNDARY = Instant.parse("2026-12-31T16:00:00Z");
    private static final Clock CLOCK = Clock.fixed(BOUNDARY.plusSeconds(15), ZONE);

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
        var release = release("v1", bundle);
        var archive = root.resolve("reports").resolve("2026-12.report");
        var waiting = new ReportService(root, CLOCK, new ReportResources(root, (name, limit) -> {
            throw new IOException("Offline until next run");
        }));
        try {
            waiting.start(ZONE, () -> List.of(edition(release)));
            await(() -> waiting.due(CLOCK.millis()));
            waiting.prepare(store, CLOCK.millis());
            await(() -> Files.isRegularFile(root.resolve("reports").resolve("2026-12.ready")));
            assertFalse(Files.exists(archive));
        } finally {
            waiting.close();
        }

        store.append(List.of(new EchoEvent(moment, "late", 1, "test.fact", "echo", null, null, null,
                Map.of("example", "late"), null, null)));
        var newer = release("v2", bundle("新版本"));
        var service = new ReportService(root, CLOCK, new ReportResources(root, (name, limit) -> {
            if (!name.equals(release.bundleName())) throw new IOException("Unexpected resource " + name);
            return bundle;
        }));
        Path extracted;
        String expected = "2026-12|Asia/Shanghai|history:42|73|28800|host|p|r|parent|batch|" + (prior - 12) + "|retained";
        try {
            service.start(ZONE, () -> List.of(edition(newer)));
            await(() -> service.due(CLOCK.millis()));
            service.prepare(store, CLOCK.millis());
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
        var source = Files.writeString(root.resolve("TestEdition.java"), """
                package fixture;

                import dev.gaboron.echo.reportapi.*;
                import java.io.IOException;
                import java.util.*;
                import static java.nio.charset.StandardCharsets.UTF_8;

                public class TestEdition implements ReportProgram {
                    public byte[] calculate(ReportInput input) throws IOException {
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
                """);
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

    private static byte[] bundle(String title) throws IOException {
        return bundle(title, null);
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
        zip.putNextEntry(new ZipEntry(name));
        zip.write(data);
        zip.closeEntry();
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
