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
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

public class ReportWorkflowTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Instant NEW_YEAR = Instant.parse("2026-12-31T16:00:00Z");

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

    @Test public void overdueReportsAreCollectedOnceAndReadReceiptsSurviveRestart() throws Exception {
        var store = store();
        store.append(List.of(interval(1, -1_000, 1_000, "2000,2000,0", 2_000)));
        var editions = catalog("2026-12\n2026\n2027-01\n");
        var clock = Clock.fixed(NEW_YEAR.plusSeconds(15), ZONE);
        long now = clock.millis();
        var first = new ReportService(store.root, clock);
        try {
            first.start(ZONE, () -> editions);
            await(() -> first.due(now));
            assertFalse(first.due(NEW_YEAR.toEpochMilli() - 1));
            assertTrue(first.collection().reports().isEmpty());
            first.prepare(store, now);
            await(() -> first.collection().unread().equals(Set.of("2026", "2026-12")));
            assertEquals(List.of(1_000L, 1_000L),
                    first.collection().reports().stream().map(ListeningReport::listeningMs).toList());
            first.acknowledge(Set.of("2026-12"));
            await(() -> first.collection().unread().equals(Set.of("2026")));
        } finally {
            first.close();
        }
        var restarted = new ReportService(store.root, Clock.offset(clock, Duration.ofDays(1)));
        try {
            restarted.start(ZONE, () -> editions);
            await(() -> restarted.collection().reports().size() == 2);
            assertEquals(Set.of("2026"), restarted.collection().unread());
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
        var reports = new ReportService(store.root, clock);
        try {
            reports.start(ZONE, () -> editions);
            await(() -> reports.due(clock.millis()));
            reports.prepare(store, clock.millis());
            await(() -> reports.due(clock.millis() + Duration.ofHours(6).toMillis()));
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

    private static List<ReportEdition> catalog(String value) throws IOException {
        return ReportEdition.read(new StringReader(value));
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

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(15);
        assertTrue(condition.getAsBoolean());
    }
}
