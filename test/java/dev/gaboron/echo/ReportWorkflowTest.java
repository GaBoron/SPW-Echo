package dev.gaboron.echo;

import org.junit.Test;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

public class ReportWorkflowTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Instant NEW_YEAR = Instant.parse("2026-12-31T16:00:00Z");

    @Test public void movesWeeklyFilesAndReopensSnapshotsMadeBeforeTheMove() throws Exception {
        var store = store();
        var old = listening(1, -15_000, -10_000);
        store.append(List.of(old));
        var grouped = store.files().getFirst();
        var flat = Files.move(grouped, store.root.resolve(grouped.getFileName()));
        var frozen = ReportHistory.decode(flat.getFileName() + ":" + Files.size(flat));
        assertEquals(List.of(old), new EchoHistory(store).query(NEW_YEAR.minusSeconds(60), NEW_YEAR).events());

        try (var lease = store.lock()) {
            store.initialize();
        }
        assertFalse(Files.exists(flat));
        assertTrue(Files.isRegularFile(grouped));
        assertEquals(List.of(grouped), store.files());
        var edition = catalog("2026-12\n").getFirst();
        var ids = new ArrayList<String>();
        frozen.input(edition, ZONE, store.root).readEvents(event -> ids.add(event.id()), ignored -> fail("Damaged history"));
        assertEquals(List.of(old.id()), ids);
    }

    @Test public void preservesBothWeeklyFilesWhenMigrationFindsAConflict() throws Exception {
        var store = store();
        var old = listening(1, -15_000, -10_000);
        var current = listening(2, -5_000, -4_000);
        store.append(List.of(old));
        var grouped = store.files().getFirst();
        var flat = Files.move(grouped, store.root.resolve(grouped.getFileName()));
        var frozen = ReportHistory.decode(flat.getFileName() + ":" + Files.size(flat));
        var separate = store();
        separate.append(List.of(current));
        Files.copy(separate.files().getFirst(), grouped);
        try (var lease = store.lock()) {
            store.initialize();
        }
        assertFalse(Files.exists(flat));
        assertTrue(Files.isRegularFile(store.root.resolve("history/legacy").resolve(grouped.getFileName())));
        assertEquals(2, store.files().size());
        var edition = catalog("2026-12\n").getFirst();
        var ids = new ArrayList<String>();
        frozen.input(edition, ZONE, store.root).readEvents(event -> ids.add(event.id()), ignored -> fail("Damaged history"));
        assertEquals(List.of(old.id()), ids);
        assertEquals(List.of(old, current), new EchoHistory(store).query(NEW_YEAR.minusSeconds(60), NEW_YEAR).events());
    }

    @Test public void releaseUsesTheSavedCalendarAndMayBeDelayed() throws Exception {
        var editions = catalog("2026-12\n2026\n2026-11\t2027-01-02T09:30\n");
        long settled = NEW_YEAR.toEpochMilli() + PlaybackRecorder.MAX_SAMPLE_GAP;
        assertEquals(settled, editions.get(0).releaseMillis(ZONE));
        assertEquals(settled, editions.get(1).releaseMillis(ZONE));
        assertEquals(Instant.parse("2027-01-02T01:30:00Z").toEpochMilli(), editions.get(2).releaseMillis(ZONE));
        assertThrows(IOException.class, () -> catalog("2026-12\t2026-12-31T23:59\n"));
        assertThrows(IOException.class, () -> catalog("2026-12\n2026-12\n"));
    }

    @Test public void trajectoryAtNewYearIsSplitBySampleTime() throws Exception {
        var edition = catalog("2026-12\n2027-01\n");
        var december = new ReportStatistics(edition.get(0), ZONE);
        var january = new ReportStatistics(edition.get(1), ZONE);
        var span = interval(1, -1_000, 2_000, "1000,900,-500;2000,2000,500", 3_000);
        december.accept(span);
        january.accept(span);
        var prior = december.finish(NEW_YEAR, 0);
        var next = january.finish(NEW_YEAR, 0);
        assertEquals(1_400, prior.listeningMs());
        assertEquals(1_600, next.listeningMs());
        assertEquals(1, prior.activeDays());
        assertEquals(1, next.tracksHeard());
    }

    @Test public void eachEditionUsesBothInclusiveListeningThresholds() throws Exception {
        var editions = catalog("2026-12\n2026\n");
        checkThresholds(editions.get(0), 1, 15);
        checkThresholds(editions.get(1), 12, 180);
    }

    private static void checkThresholds(ReportEdition edition, int staticHours, int dynamicHours) {
        long still = Duration.ofHours(staticHours).toMillis();
        long motion = Duration.ofHours(dynamicHours).toMillis();
        assertEquals(CoverTier.NONE, edition.coverTier(still - 1));
        assertEquals(CoverTier.STATIC, edition.coverTier(still));
        assertEquals(CoverTier.STATIC, edition.coverTier(motion - 1));
        assertEquals(CoverTier.DYNAMIC, edition.coverTier(motion));
    }

    @Test public void theBoundaryCheckpointKeepsPlaybackContinuousForTheNextReport() throws Exception {
        var store = store();
        var events = new ArrayList<EchoEvent>();
        var recorder = new PlaybackRecorder(store, events::add);
        recorder.open(moment(-2_000), true, Map.of());
        recorder.playing(moment(-2_000), true, "test");
        recorder.position(moment(-1_000), 20_000);
        recorder.position(moment(1_000), 22_000);
        recorder.checkpointForReport(moment(1_000));
        recorder.position(moment(2_000), 23_000);
        recorder.close(moment(2_200));
        var spans = events.stream().filter(event -> event.type().equals("play.interval")).toList();
        assertEquals(2, spans.size());
        assertEquals(spans.get(0).time().utc(), (long) spans.get(1).intervalStart());
        assertEquals(spans.get(0).play(), spans.get(1).play());
        assertEquals("1000", spans.get(1).data().get("elapsedMs"));
    }

    private static String measurement(String resource, String location, String fields) {
        return """
                {"resource":"%s","locationFingerprint":"%s","measured":{\
                "source":"echo-pcm-v1","status":"ok","sha256":"%s",%s}}
                """.formatted(resource, location, location, fields);
    }

    @Test public void audioWeightsRepeatedListeningAndExcludesUnknownValuesPerMetric() throws Exception {
        var store = store();
        var a = "a".repeat(64);
        var b = "b".repeat(64);
        var first = measurement("local:" + a, a, "\"bpm\":90,\"integratedLUFS\":-18,\"musicalKey\":\"C major\"");
        Files.writeString(store.root.resolve("analysis.ndjson"), first + first + "broken\n"
                + measurement("local:" + b, b, "\"bpm\":150,\"integratedLUFS\":null,\"crestFactorDb\":0")
                + measurement("spw:track", a, "\"bpm\":100")
                + measurement("local:" + "c".repeat(64), "c".repeat(64), "\"bpm\":120").replace("ok", "silence"));
        var audio = AudioMeasurements.load(store.root);
        audio.snapshot(ReportHistory.decoded(new EchoEvent(moment(-9000), "fixture", 0, "track.snapshot",
                "echo", null, "spw:track", null, Map.of("locationFingerprint", b), null, null)));
        var stats = new ReportStatistics(catalog("2026-12\n").getFirst(), ZONE, audio);
        int sequence = 0;
        for (var resource : List.of("local:" + a, "local:" + a, "local:" + b, "local:" + "c".repeat(64))) {
            long duration = sequence == 0 ? 2000 : 1000;
            stats.accept(new EchoEvent(moment(-1000), "fixture", ++sequence, "play.interval", "echo", "play",
                    resource, null, Map.of("elapsedMs", Long.toString(duration)), moment(-1000 - duration).utc(), null));
        }
        stats.accept(interval(5, -1000, 2000, "1000,900,-500;2000,2000,500", 3000));
        var result = stats.finish(NEW_YEAR, 0).audio();
        assertEquals(6400, result.listeningMs());
        assertEquals(4000, result.measuredMs());
        assertEquals(105, result.bpm().mean(), 0);
        assertEquals(3000, result.integratedLUFS().coveredMs());
        assertEquals(-18, result.integratedLUFS().mean(), 0);
        assertEquals(0, result.crestFactorDb().mean(), 0);
        assertNull(result.samplePeakDbFS().mean());
        assertEquals(Map.of("C major", 3000L), result.musicalKeyMs());
    }

    @Test public void overdueReportsAreCollectedOnceAndReadReceiptsSurviveRestart() throws Exception {
        var store = store();
        long twelveHours = Duration.ofHours(12).toMillis();
        var location = "a".repeat(64);
        var snapshot = store.root.resolve("analysis.ndjson");
        Files.writeString(snapshot, measurement("spw:track", location, "\"bpm\":120"));
        store.append(List.of(
                new EchoEvent(moment(-twelveHours), "fixture", 0, "track.snapshot", "echo", null, "spw:track",
                        null, Map.of("locationFingerprint", location), null, null),
                listening(1, -twelveHours, -1_000),
                interval(2, -1_000, 1_000, "2000,2000,0", 2_000)));
        var editions = catalog("2026-12\n2026\n2027-01\n");
        var clock = Clock.fixed(NEW_YEAR.plusSeconds(15), ZONE);
        long now = clock.millis();
        var first = service(store, clock);
        try {
            first.start(ZONE, () -> editions);
            await(() -> first.due(now));
            assertFalse(first.due(NEW_YEAR.toEpochMilli() - 1));
            assertTrue(first.collection().reports().isEmpty());
            first.prepare(store, now);
            await(() -> first.collection().unread().equals(Set.of("2026", "2026-12")));
            assertEquals(List.of(twelveHours, twelveHours),
                    first.collection().reports().stream().map(ListeningReport::listeningMs).toList());
            assertTrue(first.collection().reports().stream().allMatch(report -> report.coverTier() == CoverTier.STATIC));
            first.acknowledge(Set.of("2026-12"));
            await(() -> first.collection().unread().equals(Set.of("2026")));
        } finally {
            first.close();
        }
        Files.writeString(snapshot, "");
        var restarted = service(store, Clock.offset(clock, Duration.ofDays(1)));
        try {
            restarted.start(ZONE, () -> editions);
            await(() -> restarted.collection().reports().size() == 2);
            assertEquals(Set.of("2026"), restarted.collection().unread());
            for (var report : restarted.collection().reports()) {
                var input = ReportHistory.capture(store.committedFiles(), store.root).input(report, store.root);
                assertEquals(twelveHours, input.audio().bpm().coveredMs());
                assertEquals(120, input.audio().bpm().mean(), 0);
            }
            assertTrue(restarted.collection().reports().stream().allMatch(report -> report.generatedAt().equals(clock.instant())));
            assertFalse(restarted.due(now));
        } finally {
            restarted.close();
        }
    }

    @Test public void anEmptyEditionStaysAbsentAndReadsStopAtCommittedBytes() throws Exception {
        var store = store();
        var editions = catalog("2026-11\n");
        var clock = Clock.fixed(NEW_YEAR, ZONE);
        var reports = service(store, clock);
        try {
            reports.start(ZONE, () -> editions);
            await(() -> reports.due(clock.millis()));
            reports.prepare(store, clock.millis());
            await(() -> Files.exists(store.root.resolve("reports/2026-11.missed")));
            assertFalse(reports.due(clock.millis()));
            assertTrue(reports.collection().reports().isEmpty());
            assertTrue(reports.collection().unread().isEmpty());
            assertFalse(Files.exists(store.root.resolve("reports/2026-11.report")));
        } finally {
            reports.close();
        }
        store.append(List.of(interval(1, -2_000, -1_000, "1000,1000,0", 1_000)));
        var committed = store.committedFiles();
        store.append(List.of(interval(2, -1_000, 0, "1000,1000,0", 1_000)));
        var events = new ArrayList<EchoEvent>();
        WeekStore.read(committed.getFirst(), events::add, damage -> fail(damage.toString()));
        assertEquals(List.of("fixture:1"), events.stream().map(EchoEvent::id).toList());
    }

    @Test public void lockedCoversReflectListeningAndReplaceMissedEditionsAtRollover() throws Exception {
        var store = store();
        var editions = catalog("2026-12\t2027-01-02T00:00\n2026\n2027-01\n2027\n");
        long hour = Duration.ofHours(1).toMillis();
        var clock = Clock.fixed(NEW_YEAR.minusSeconds(1), ZONE);
        var reports = service(store, clock);
        try {
            reports.start(ZONE, () -> editions);
            await(() -> reports.collection().locked().size() == 2);
            assertEquals(List.of("2026-12", "2026"), lockedIds(reports));
            assertTrue(reports.collection().locked().stream().allMatch(edition -> edition.attained() == CoverTier.NONE));
            assertTrue(reports.collection().unread().isEmpty());

            store.append(List.of(listening(1, -hour - 1_000, -1_000)));
            reports.refreshProgress();
            assertTrue(reports.due(clock.millis()));
            reports.prepare(store, clock.millis());
            await(() -> reports.collection().locked().getFirst().attained() == CoverTier.STATIC);
            assertEquals(hour, reports.collection().locked().getFirst().listeningMs());
            assertTrue(reports.collection().locked().getFirst().needsProgress());
            assertEquals(CoverTier.NONE, reports.collection().locked().getLast().attained());
            assertTrue(reports.collection().reports().isEmpty());

            long settled = NEW_YEAR.toEpochMilli() + PlaybackRecorder.MAX_SAMPLE_GAP;
            await(() -> reports.due(settled));
            reports.prepare(store, settled);
            await(() -> lockedIds(reports).equals(List.of("2027-01", "2027", "2026-12")));
            assertEquals(CoverTier.STATIC, reports.collection().locked().getLast().attained());
            assertEquals(hour, reports.collection().locked().getLast().listeningMs());
            assertFalse(reports.collection().locked().getLast().needsProgress());
            assertTrue(Files.isRegularFile(store.root.resolve("reports/2026.missed")));
            assertTrue(reports.collection().unread().isEmpty());
        } finally {
            reports.close();
        }

        store.append(List.of(listening(2, -Duration.ofHours(200).toMillis(), -hour - 1_000)));
        var later = Clock.fixed(NEW_YEAR.plus(Duration.ofDays(1)), ZONE);
        var restarted = service(store, later);
        try {
            restarted.start(ZONE, () -> editions);
            await(() -> restarted.due(later.millis()));
            assertEquals(CoverTier.STATIC, restarted.collection().locked().getLast().attained());
            assertEquals(hour, restarted.collection().locked().getLast().listeningMs());
            assertTrue(restarted.collection().reports().isEmpty());
            restarted.prepare(store, later.millis());
            await(() -> restarted.collection().unread().equals(Set.of("2026-12")));
            assertEquals(List.of("2027-01", "2027"), lockedIds(restarted));
            assertFalse(restarted.due(later.millis()));
            var report = restarted.collection().reports().getFirst();
            assertEquals("2026-12", report.id());
            assertEquals(hour, report.listeningMs());
            assertEquals(CoverTier.STATIC, report.coverTier());
            assertFalse(Files.exists(store.root.resolve("reports/2026.report")));
        } finally {
            restarted.close();
        }
    }

    @Test public void liveProgressReachesDynamicAndSettlementStoresOneReportPerEdition() throws Exception {
        var store = store();
        var editions = catalog("2026-12\n2026\n");
        long hours = Duration.ofHours(180).toMillis();
        var clock = Clock.fixed(NEW_YEAR.minusSeconds(1), ZONE);
        var service = service(store, clock);
        try {
            service.start(ZONE, () -> editions);
            await(() -> service.collection().locked().size() == 2);
            long first = Duration.ofHours(12).toMillis();
            store.append(List.of(listening(1, -first - 2_000, -2_000)));
            service.refreshProgress();
            service.prepare(store, clock.millis());
            await(() -> service.collection().locked().stream()
                    .allMatch(edition -> edition.attained() == CoverTier.STATIC));
            long second = Duration.ofHours(14).toMillis();
            store.append(List.of(listening(2, -second - 2_000, -first - 2_000)));
            service.refreshProgress();
            await(() -> service.due(clock.millis()));
            service.prepare(store, clock.millis());
            await(() -> service.collection().locked().stream().allMatch(edition -> edition.listeningMs() == second));
            assertTrue(service.collection().locked().stream().allMatch(edition -> edition.attained() == CoverTier.STATIC));

            store.append(List.of(listening(1, -first - 2_000, -2_000),
                    listening(3, -hours - 2_000, -second - 2_000)));
            service.refreshProgress();
            await(() -> service.due(clock.millis()));
            service.prepare(store, clock.millis());
            await(() -> service.collection().locked().stream()
                    .allMatch(edition -> edition.attained() == CoverTier.DYNAMIC));
            assertTrue(service.collection().reports().isEmpty());
            assertTrue(service.collection().unread().isEmpty());
            long end = NEW_YEAR.toEpochMilli() + PlaybackRecorder.MAX_SAMPLE_GAP;
            await(() -> service.due(end));
            service.prepare(store, end);
            await(() -> service.collection().unread().equals(Set.of("2026-12", "2026")));
            assertTrue(service.collection().locked().isEmpty());
            assertEquals(2, service.collection().reports().size());
            assertTrue(service.collection().reports().stream().allMatch(report -> report.coverTier() == CoverTier.DYNAMIC));
            assertTrue(service.collection().reports().stream().allMatch(report -> report.listeningMs() == hours));
        } finally {
            service.close();
        }

        // Reopen the same archive with one legacy entry from before dynamic covers existed.
        var legacy = store.root.resolve("reports/2026-12.report");
        var data = new Properties();
        try (var input = Files.newInputStream(legacy)) {
            data.load(input);
        }
        data.setProperty("schema", "1");
        data.remove("coverTier");
        try (var output = Files.newOutputStream(legacy)) {
            data.store(output, null);
        }
        var restarted = service(store, Clock.fixed(NEW_YEAR.plusSeconds(15), ZONE));
        try {
            restarted.start(ZONE, () -> editions);
            await(() -> restarted.collection().reports().size() == 2);
            assertEquals(List.of(CoverTier.STATIC, CoverTier.DYNAMIC),
                    restarted.collection().reports().stream().map(ListeningReport::coverTier).toList());
        } finally {
            restarted.close();
        }
    }

    private static List<String> lockedIds(ReportService reports) {
        return reports.collection().locked().stream().map(ReportService.LockedEdition::id).toList();
    }

    private static List<ReportEdition> catalog(String value) throws Exception {
        var digest = ReportResourcesTest.release("v1", ReportResourcesTest.bundle("测试期号")).sha256();
        StringBuilder index = new StringBuilder("echo-reports-v1\n");
        for (String line : value.lines().toList()) {
            var fields = line.split("\\t", -1);
            index.append(fields[0]).append("\tv1\t").append(digest);
            if (fields.length == 2) index.append('\t').append(fields[1]);
            index.append('\n');
        }
        return ReportEdition.read(new StringReader(index.toString()));
    }

    private static ReportService service(WeekStore store, Clock clock) throws IOException {
        var bundle = ReportResourcesTest.bundle("测试期号");
        return new ReportService(store.root, clock, new ReportResources(store.root, (name, limit) -> bundle));
    }

    private static WeekStore store() throws IOException {
        var fixtures = Files.createDirectories(Path.of("build", "test-fixtures"));
        var store = new WeekStore(Files.createTempDirectory(fixtures, "reports-"), ZONE);
        store.initialize();
        return store;
    }

    private static Moment moment(long offset) {
        return new Moment(NEW_YEAR.toEpochMilli() + offset, TimeUnit.MILLISECONDS.toNanos(offset + 20_000),
                ZONE.getId(), ZONE.getRules().getOffset(NEW_YEAR).getTotalSeconds());
    }

    private static EchoEvent interval(long sequence, long from, long to, String trajectory, long elapsed) {
        return new EchoEvent(moment(to), "fixture", sequence, "play.interval", "echo", "play", "spw:track",
                null, Map.of("elapsedMs", Long.toString(elapsed), "sampleDeltasMs", trajectory), moment(from).utc(), null);
    }

    private static EchoEvent listening(long sequence, long from, long to) {
        return new EchoEvent(moment(to), "fixture", sequence, "play.interval", "echo", "play", "spw:track",
                null, Map.of("elapsedMs", Long.toString(to - from)), moment(from).utc(), null);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(15);
        assertTrue(condition.getAsBoolean());
    }
}
