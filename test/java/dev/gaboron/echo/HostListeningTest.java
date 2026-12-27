package dev.gaboron.echo;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class HostListeningTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final long START = Instant.parse("2026-12-04T09:00:00Z").toEpochMilli();

    @Test public void databaseUsesWalAndPreservesExplicitArtistCredits() throws Exception {
        var file = root().resolve("spw test.db");
        var connection = new org.sqlite.JDBC().connect("jdbc:sqlite:" + file, new Properties());
        try (connection; var sql = connection.createStatement()) {
            sql.execute("PRAGMA journal_mode=WAL");
            sql.execute("CREATE TABLE Listen (id TEXT, scopeId TEXT, syncId TEXT, startTime INTEGER, duration INTEGER, audioHash TEXT, trackId TEXT, syncTrackId TEXT)");
            sql.execute("CREATE TABLE Track (id TEXT, title TEXT, artist TEXT, album TEXT, albumArtist TEXT)");
            sql.execute("CREATE TABLE TrackArtist (trackId TEXT, artist TEXT, isPerformingArtist INTEGER)");
            sql.execute("CREATE TABLE SyncTrack (id TEXT, scopeId TEXT, playbackTrackId TEXT, primaryTrackId TEXT, title TEXT, artist TEXT, album TEXT, albumArtist TEXT)");
            sql.execute("INSERT INTO Track VALUES ('one', 'Current song', 'AC/DC', 'Album', 'Various')");
            sql.execute("INSERT INTO TrackArtist VALUES ('one', 'AC/DC', 1), ('one', 'Various', 0)");
            sql.execute("INSERT INTO SyncTrack VALUES ('gone', 'local', NULL, NULL, 'Archived song', 'Archived artist', '', '')");
            sql.execute("INSERT INTO Listen VALUES ('a', 'local', 'sync-a', 100, 60, '', 'one', NULL), ('b', 'local', 'sync-b', 110, 40, '', NULL, 'gone'), ('c', 'local', NULL, 120, 20, '', 'one', NULL)");
            var rows = SpwListeningHistory.read(file, 100, 120);
            assertEquals(2, rows.size());
            assertEquals("spw:one", rows.getFirst().resource());
            assertEquals("AC/DC", rows.getFirst().metadata().get("performingArtists"));
            assertEquals("Archived song", rows.getLast().metadata().get("title"));
            assertTrue(rows.getLast().resource().startsWith("spw-history:"));
            assertEquals(rows.getFirst().key(), SpwListeningHistory.read(file, 0, 111).getFirst().key());
            sql.execute("DROP TABLE Listen");
            assertThrows(SQLException.class, () -> SpwListeningHistory.read(file, 0, 120));
        }
    }

    @Test public void catchUpResumesFromTheCheckpointAndSkipsRecordedPauses() throws Exception {
        var store = store();
        store.append(List.of(event("capture.enabled", START, null, null, null, Map.of()),
                event("capture.paused", START + 5_000L, null, null, null, Map.of()),
                event("capture.enabled", START + 35_000L, null, null, null, Map.of())));
        var before = row("before", START - 60_000L, 20_000);
        var boundary = row("straddles-pause", START, 15_000);
        var pause = row("paused", START + 10_000L, 20_000);
        var later = row("live", START + 40_000L, 5_000);
        var closed = row("closed", START + 60_000L, 5_000);
        HostListeningCapture.Reader host = (from, until) -> List.of(before, boundary, pause, later, closed).stream()
                .filter(row -> row.start() >= from && row.start() < until).toList();
        collect(store, host, START + 35_000L, START + 55_000L);
        collect(store, host, START + 70_000L, START + 80_000L);
        collect(store, host, START + 90_000L, START + 100_000L);
        var captured = read(store).stream().filter(event -> event.type().startsWith("listen.host")).toList();
        assertEquals(List.of("before", "live", "closed"), captured.stream().map(EchoEvent::related).toList());
        assertEquals(List.of(HostListeningCapture.BACKFILL, HostListeningCapture.LIVE, HostListeningCapture.BACKFILL),
                captured.stream().map(EchoEvent::type).toList());
    }

    @Test public void deletedCurrentWeekIsNotRestoredByLookbackWhileLaterListensContinue() throws Exception {
        var store = store();
        var earlier = row("earlier", START - 3_600_000L, 20_000);
        var recent = row("recent", START + 10_000L, 15_000);
        var afterDelete = row("after-delete", START + 70_000L, 12_000);
        HostListeningCapture.Reader host = (from, until) -> List.of(earlier, recent, afterDelete).stream()
                .filter(row -> row.start() >= from && row.start() < until).toList();
        collect(store, host, START, START + 30_000L);
        assertEquals(List.of("earlier", "recent"),
                read(store).stream().map(EchoEvent::related).toList());

        var deleted = new EchoHistory(store).deleteWeek(LocalDate.parse("2026-11-30"), Files::deleteIfExists, START + 50_000L);
        assertEquals(1, deleted.size());
        assertTrue(store.files().isEmpty());

        collect(store, host, START + 60_000L, START + 80_000L);
        var captured = read(store).stream().filter(event -> event.type().startsWith("listen.host")).toList();
        assertEquals(List.of("after-delete"), captured.stream().map(EchoEvent::related).toList());
        assertEquals(List.of(HostListeningCapture.LIVE), captured.stream().map(EchoEvent::type).toList());
    }

    @Test public void deletedPreviousWeekWithinLookbackIsNotRestoredWhileCurrentWeekUpdates() throws Exception {
        var store = store();
        long sundayNight = Instant.parse("2026-12-06T15:00:00Z").toEpochMilli();
        long mondayMorning = Instant.parse("2026-12-07T01:00:00Z").toEpochMilli();
        var sunday = row("sunday", sundayNight, 20_000);
        var mondayInitial = row("monday", mondayMorning + 10_000L, 15_000);
        HostListeningCapture.Reader beforeDelete = (from, until) -> List.of(sunday, mondayInitial).stream()
                .filter(row -> row.start() >= from && row.start() < until).toList();
        collect(store, beforeDelete, mondayMorning, mondayMorning + 30_000L);
        assertEquals(2, store.files().size());

        new EchoHistory(store).deleteWeek(LocalDate.parse("2026-11-30"), Files::deleteIfExists, mondayMorning + 40_000L);
        assertEquals(List.of("2026-12-07.echo"),
                store.files().stream().map(path -> path.getFileName().toString()).toList());

        var mondayRevised = row("monday", mondayMorning + 10_000L, 25_000);
        var mondayLater = row("monday-later", mondayMorning + 70_000L, 10_000);
        HostListeningCapture.Reader afterDelete = (from, until) -> List.of(sunday, mondayRevised, mondayLater).stream()
                .filter(row -> row.start() >= from && row.start() < until).toList();
        collect(store, afterDelete, mondayMorning + 60_000L, mondayMorning + 80_000L);

        assertEquals(List.of("2026-12-07.echo"),
                store.files().stream().map(path -> path.getFileName().toString()).toList());
        var captured = read(store).stream().filter(event -> event.type().startsWith("listen.host")).toList();
        assertEquals(List.of("monday", "monday", "monday-later"), captured.stream().map(EchoEvent::related).toList());
        assertEquals("25000", captured.get(1).data().get("elapsedMs"));
    }

    @Test public void reportPrefersHostTotalsAndRetainsUnmatchedAndRawEvidence() throws Exception {
        var store = store();
        var events = List.of(
                event("play.open", START, "matched", null, null, Map.of()),
                event("play.interval", START + 50_000, "matched", "spw:one", START, Map.of("elapsedMs", "50000")),
                event("play.interval", START + 70_000, "fallback", "spw:two", START + 60_000, Map.of("elapsedMs", "10000")),
                event(HostListeningCapture.LIVE, START, null, "spw:one", null, Map.of("elapsedMs", "55000")),
                event(HostListeningCapture.LIVE, START, null, "spw:one", null, Map.of("elapsedMs", "59000")));
        store.append(events);
        var edition = ReportEdition.create("2026-12", "", null);
        var input = ReportHistory.capture(store.committedFiles(), store.root).input(edition, ZONE, store.root);
        var stats = new ReportStatistics(edition, ZONE);
        input.readStatisticsEvents(stats::accept, ignored -> fail("Unexpected history damage"));
        var result = stats.finish(Instant.ofEpochMilli(START), 0);
        assertEquals(69_000, result.listeningMs());
        assertEquals(1, result.playsStarted());
        assertEquals(2, result.tracksHeard());
        var raw = new ReportStatistics(edition, ZONE);
        input.readEvents(raw::accept, ignored -> fail("Unexpected history damage"));
        assertEquals(60_000, raw.listeningMs());
    }

    private static void collect(WeekStore store, HostListeningCapture.Reader reader, long from, long through) throws Exception {
        var checkpoint = store.root.resolve("spw-listens-through");
        try (var capture = new HostListeningCapture(store, reader)) {
            capture.enable(moment(from));
            capture.poll(moment(through));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            do {
                capture.poll(moment(through));
                if (Files.isRegularFile(checkpoint) && Files.readString(checkpoint).equals(Long.toString(through))) return;
                Thread.sleep(10);
            } while (System.nanoTime() < deadline);
            fail("Host listening was not persisted");
        }
    }

    private static List<EchoEvent> read(WeekStore store) throws Exception {
        var events = new ArrayList<EchoEvent>();
        for (var file : store.committedFiles()) WeekStore.read(file, events::add, ignored -> fail("Unexpected history damage"));
        return events;
    }

    private static EchoEvent event(String type, long time, String play, String resource, Long intervalStart, Map<String, String> data) {
        return new EchoEvent(moment(time), "test-" + type, time + data.hashCode(), type, "fixture", play, resource,
                type.startsWith("listen.host") ? "same-listen" : null, data, intervalStart, null);
    }

    private static Moment moment(long utc) {
        return new Moment(utc, System.nanoTime(), ZONE.getId(), 8 * 3600);
    }

    private static SpwListeningHistory.Row row(String key, long start, long duration) {
        return new SpwListeningHistory.Row(key, start, duration, "spw:test", Map.of());
    }

    private static WeekStore store() throws Exception {
        var store = new WeekStore(root(), ZONE);
        store.initialize();
        return store;
    }

    private static Path root() throws Exception {
        return Files.createTempDirectory(Files.createDirectories(Path.of("build", "test-fixtures")), "host-listens-");
    }
}
