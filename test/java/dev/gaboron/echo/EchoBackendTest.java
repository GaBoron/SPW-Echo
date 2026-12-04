package dev.gaboron.echo;

import org.junit.Test;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

public class EchoBackendTest {
    private static final long START = Instant.parse("2026-12-06T15:59:54Z").toEpochMilli();

    @Test public void playbackSplitsAtSeekAndBufferingAndLinksSuccessivePlays() throws Exception {
        var events = new ArrayList<EchoEvent>();
        var recorder = new PlaybackRecorder(store(), events::add);
        recorder.open(at(0), true, Map.of());
        recorder.track(at(0), track("one", false), "spw.snapshot");
        recorder.playing(at(0), true, "spw.callback");
        recorder.position(at(1_000), 400L);
        recorder.position(at(2_000), 1_400L);
        recorder.seek(at(2_100), 50_000L);
        recorder.position(at(3_000), 50_900L);
        recorder.position(at(4_000), 51_900L);
        recorder.state(at(4_100), "Buffering");
        recorder.position(at(5_000), 51_900L);
        recorder.state(at(6_000), "Ready");
        recorder.position(at(7_000), 52_500L);
        recorder.position(at(8_000), 53_500L);
        recorder.state(at(8_100), "Ended");
        recorder.track(at(8_200), track("two", true), "spw.snapshot");
        recorder.state(at(8_300), "Ready");
        recorder.playing(at(8_400), false, "spw.callback");
        recorder.close(at(9_000));

        var spans = events.stream().filter(event -> event.type().equals("play.interval")).toList();
        assertEquals(3, spans.size());
        assertEquals(List.of("400", "50900", "52500"),
                spans.stream().map(event -> event.data().get("fromPositionMs")).toList());
        assertTrue(spans.stream().allMatch(event -> "1000".equals(event.data().get("elapsedMs"))));
        assertEquals(List.of("seek", "state_Buffering", "state_Ended"),
                spans.stream().map(event -> event.data().get("reason")).toList());
        var starts = events.stream().filter(event -> event.type().equals("play.open")).toList();
        assertEquals(2, starts.size());
        assertEquals(starts.getFirst().play(), starts.getLast().related());
        assertEquals("spw:two", starts.getLast().resource());
        assertEquals("1400", events.stream().filter(event -> event.type().equals("player.seek"))
                .findFirst().orElseThrow().data().get("previousObservedMs"));
    }

    @Test public void stalledSamplesAndWallClockRollbackNeverExtendIntervals() throws Exception {
        var events = new ArrayList<EchoEvent>();
        var recorder = new PlaybackRecorder(store(), events::add);
        recorder.open(at(0), true, Map.of());
        recorder.playing(at(0), true, "spw.snapshot");
        recorder.position(at(1_000), 1_000);
        recorder.position(at(2_000), 2_000);
        recorder.position(at(3_000), 2_000);
        recorder.tick(at(3_000));
        var rollback = new Moment(START + 500, 4_000_000_000L, "Asia/Shanghai", 28_800);
        recorder.clock(rollback);
        recorder.position(rollback, 3_000);
        recorder.tick(new Moment(START + 5_500, 9_000_000_000L, "Asia/Shanghai", 28_800));
        recorder.close(at(10_000));
        assertEquals(1, events.stream().filter(event -> event.type().equals("play.interval")).count());
        assertTrue(events.stream().anyMatch(event -> event.type().equals("clock.discontinuity")));
        assertTrue(events.stream().anyMatch(event -> event.type().equals("player.position_discontinuity")));
    }

    @Test public void mondayPartitionsRespectTheCalendarAndQueryReturnsOverlappingSpans() throws Exception {
        var store = store();
        assertEquals(LocalDate.parse("2026-11-30"), store.week(START + 5_999));
        assertEquals(LocalDate.parse("2026-12-07"), store.week(START + 6_000));
        store.append(List.of(event(1, 4_000, null), event(2, 9_000, START + 4_000), event(3, 12_000, null)));
        assertEquals(2, store.files().size());
        var read = new EchoHistory(store).query(Instant.ofEpochMilli(START + 5_000), Instant.ofEpochMilli(START + 6_000));
        assertEquals(List.of("test:2"), read.events().stream().map(EchoEvent::id).toList());
        assertTrue(read.damage().isEmpty());
    }

    @Test public void appendAfterTruncatedBatchRetainsTheEarlierAndLaterRecords() throws Exception {
        var store = store();
        store.append(List.of(event(1, 0, null)));
        var file = store.files().getFirst();
        long goodSize = Files.size(file);
        store.append(List.of(event(2, 1_000, null)));
        try (var channel = java.nio.channels.FileChannel.open(file, StandardOpenOption.WRITE)) {
            // Simulate the storage left behind by an interrupted append to a fixture.
            channel.truncate(goodSize + 28);
        }
        store.append(List.of(event(3, 2_000, null)));
        var result = all(store);
        assertEquals(List.of("test:1", "test:3"), result.events().stream().map(EchoEvent::id).toList());
        assertEquals(1, result.damage().size());
        assertEquals(goodSize, result.damage().getFirst().offset());
    }

    @Test public void backupAndRepeatImportPreserveIdentityAndProvenance() throws Exception {
        var origin = store();
        origin.append(List.of(event(1, 0, null), event(2, 10_000, START)));
        Path backupDir = origin.root.resolve("backup");
        new EchoHistory(origin).backup(backupDir);
        var backup = new WeekStore(backupDir);
        assertEquals(all(origin).events(), all(backup).events());

        var target = store();
        var history = new EchoHistory(target);
        var first = history.merge(backup);
        var second = history.merge(backup);
        assertEquals(2, first.imported());
        assertEquals(0, second.imported());
        assertEquals(2, second.duplicates());
        assertEquals(2, all(target).events().stream().filter(event -> first.batchId().equals(event.importBatch())).count());
        String link = history.linkIdentity("resource-recording", "spw:one", "recording:one");
        String revoke = history.revokeIdentity(link);
        assertEquals(link, all(target).events().stream().filter(event -> revoke.equals(event.id()))
                .findFirst().orElseThrow().related());
    }

    @Test public void missingTerminalRecordProducesAnExplicitUnknownCoverageMarker() throws Exception {
        var store = store();
        var interrupted = new EchoEvent(at(0), "terminated", 1, "session.open", "echo", null, null, null, Map.of(), null, null);
        store.append(List.of(interrupted));
        var recovered = new ArrayList<EchoEvent>();
        var recorder = new PlaybackRecorder(store, recovered::add);
        recorder.open(at(6_000), true, Map.of());
        Recovery.inspect(store).record(recorder, at(6_000));
        var loss = recovered.stream().filter(event -> event.type().equals("capture.interrupted")).findFirst().orElseThrow();
        assertEquals("terminated", loss.related());
        assertEquals("terminated:1", loss.data().get("lastEvent"));
        assertEquals("unknown_after_last_durable_event", loss.data().get("precision"));
    }

    @Test public void collectorUsesASeparateWriterAndStoresLibraryBaselineWithoutActions() throws Exception {
        var store = store();
        var probe = new CountDownLatch(1);
        var runtime = new EchoRuntime(store.root, Map.of("fixture", "true"), new EchoRuntime.Host() {
            @Override public boolean playing() { return true; }
            @Override public Track current() { return track("one", true); }
            @Override public CompletionStage<List<Track>> library() {
                probe.countDown();
                return CompletableFuture.completedFuture(List.of(track("one", true), track("two", false)));
            }
            @Override public CompletionStage<String> artwork(String id) {
                return CompletableFuture.completedFuture("fixture-artwork");
            }
        });
        runtime.start();
        try {
            assertTrue(probe.await(5, TimeUnit.SECONDS));
            await(() -> contains(store, "library.complete"));
            Files.writeString(store.root.resolve("capture-paused"), "1");
            await(() -> contains(store, "capture.paused"));
            runtime.offer((recorder, time) -> recorder.seek(time, 999));
        } finally {
            runtime.stop().get(5, TimeUnit.SECONDS);
        }
        var events = all(store).events();
        assertEquals(2, events.stream().filter(event -> event.type().equals("library.present")).count());
        assertTrue(events.stream().noneMatch(event -> event.type().equals("library.observed_added")
                || event.type().equals("player.seek")));
        assertTrue(events.stream().anyMatch(event -> event.type().equals("session.close")));
        assertTrue(events.stream().anyMatch(event -> event.type().equals("track.embedded_artwork")));
    }

    @Test public void oneHourOfPositionSamplesUsesCompactIndependentBatches() throws Exception {
        var store = store();
        var pending = new ArrayList<EchoEvent>();
        var recorder = new PlaybackRecorder(store, pending::add);
        recorder.open(at(0), true, Map.of());
        recorder.playing(at(0), true, "spw.snapshot");
        for (int second = 0; second < 3_600; second++) {
            var time = at(second * 1_000L);
            recorder.clock(time);
            if (second % 180 == 0) {
                recorder.track(time, track("track-" + second, false), "spw.snapshot");
            }
            recorder.position(time, second % 180 * 1_000L);
            if (second % 3 == 0 && !pending.isEmpty()) {
                if (second > 0) recorder.notice(time, "storage.commit_anchor", "echo", null,
                        Map.of("previousForceUtc", Long.toString(time.utc() - 3_000)));
                store.append(pending);
                pending.clear();
            }
        }
        recorder.close(at(3_600_000));
        store.append(pending);
        var observed = all(store).events().stream().filter(event -> event.type().equals("play.interval"))
                .mapToLong(event -> Long.parseLong(event.data().get("elapsedMs"))).sum();
        assertEquals(3_580_000L, observed);
        long bytes = 0;
        for (var file : store.files()) bytes += Files.size(file);
        System.out.println("Simulated one hour of listening: " + bytes + " bytes in week files");
        assertTrue("week files: " + bytes + " bytes", bytes < 96 * 1024);
    }

    private static void await(BooleanSupplier ready) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(9);
        while (!ready.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(30);
        assertTrue(ready.getAsBoolean());
    }

    private static boolean contains(WeekStore store, String type) {
        try {
            return all(store).events().stream().anyMatch(event -> event.type().equals(type));
        } catch (java.io.IOException transientRead) {
            return false;
        }
    }

    private static Moment at(long millis) {
        return new Moment(START + millis, millis * 1_000_000, "Asia/Shanghai", 28_800);
    }

    private static Track track(String id, boolean favorite) {
        return new Track(id, "", Map.of("title", id, "favorite", Boolean.toString(favorite)));
    }

    private static EchoEvent event(long id, long millis, Long from) {
        return new EchoEvent(at(millis), "test", id, from == null ? "fixture" : "play.interval", "echo",
                null, "spw:one", null, Map.of("title", "测试\n\"曲目\""), from, null);
    }

    private static WeekStore store() throws Exception {
        Path fixtures = Files.createDirectories(Path.of("build", "test-fixtures"));
        var store = new WeekStore(Files.createTempDirectory(fixtures, "echo-"), ZoneId.of("Asia/Shanghai"));
        store.initialize();
        return store;
    }

    private static EchoHistory.Query all(WeekStore store) throws java.io.IOException {
        return new EchoHistory(store).query(Instant.parse("2000-01-01T00:00:00Z"), Instant.parse("2100-01-01T00:00:00Z"));
    }
}
