package dev.gaboron.echo;

import org.junit.Test;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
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

    @Test public void replayingTheMiddleRetainsEachPassAndItsOriginalInBetweenSamples() throws Exception {
        var store = store();
        var events = new ArrayList<EchoEvent>();
        var recorder = new PlaybackRecorder(store, events::add);
        recorder.open(at(0), true, Map.of());
        recorder.track(at(0), new Track("long", "", Map.of("durationMs", "300000")), "spw.snapshot");
        recorder.playing(at(0), true, "spw.callback");
        recorder.position(at(1_000), 92_000);
        recorder.position(at(2_030), 92_900);
        recorder.position(new Moment(START + 3_010, 3_000_000_000L, "Asia/Shanghai", 28_800), 94_000);
        recorder.seek(at(3_100), 92_000);
        recorder.position(at(4_000), 92_250);
        recorder.position(at(5_000), 93_250);
        recorder.position(at(6_000), 92_050);
        recorder.position(at(7_000), 93_050);
        recorder.close(at(7_100));
        store.append(events);

        var saved = all(store).events();
        var spans = saved.stream().filter(event -> event.type().equals("play.interval")).toList();
        assertEquals(List.of("92000", "92250", "92050"),
                spans.stream().map(event -> event.data().get("fromPositionMs")).toList());
        assertEquals(4_000L, spans.stream().mapToLong(event -> Long.parseLong(event.data().get("elapsedMs"))).sum());
        assertEquals("1030,900,0;970,1100,10", spans.getFirst().data().get("sampleDeltasMs"));
        var rewind = saved.stream().filter(event -> event.type().equals("player.position_discontinuity"))
                .findFirst().orElseThrow();
        assertEquals("backward", rewind.data().get("kind"));
        assertFalse(rewind.data().containsKey("positionPattern"));
        assertEquals("7100", saved.stream().filter(event -> event.type().equals("play.activity"))
                .findFirst().orElseThrow().data().get("elapsedMs"));
    }

    @Test public void loopingOneSongPreservesTailToHeadEvidenceWithAndWithoutEnded() throws Exception {
        var events = new ArrayList<EchoEvent>();
        var recorder = new PlaybackRecorder(store(), events::add);
        recorder.open(at(0), true, Map.of());
        recorder.track(at(0), new Track("loop", "", Map.of("durationMs", "10000")), "spw.snapshot");
        recorder.state(at(0), "Ready");
        recorder.playing(at(0), true, "spw.callback");
        for (int second = 0; second <= 20; second++) {
            if (second == 19) {
                recorder.state(at(18_600), "Ended");
                recorder.state(at(18_800), "Ready");
            }
            recorder.position(at(second * 1_000L), ((second + 1) % 10) * 1_000L);
        }
        recorder.close(at(20_500));

        var loops = events.stream().filter(event -> "near_end_to_near_start".equals(event.data().get("positionPattern"))).toList();
        assertEquals(2, loops.size());
        assertEquals(List.of("9000", "9000"), loops.stream().map(event -> event.data().get("fromMs")).toList());
        assertEquals(List.of("0", "0"), loops.stream().map(event -> event.data().get("toMs")).toList());
        assertEquals(loops.getFirst().data().get("previousPlay"), loops.getFirst().play());
        assertNotEquals(loops.getLast().data().get("previousPlay"), loops.getLast().play());
        assertTrue(loops.stream().allMatch(event -> event.resource().equals("spw:loop")));
    }

    @Test public void shortAndPausedPlaybackPreservesEvidenceWithoutInventingListeningTime() throws Exception {
        var events = new ArrayList<EchoEvent>();
        var recorder = new PlaybackRecorder(store(), events::add);
        recorder.open(at(0), true, Map.of());
        recorder.track(at(0), track("brief", false), "spw.snapshot");
        recorder.playing(at(100), true, "spw.callback");
        recorder.position(at(200), 0);
        recorder.playing(at(400), false, "spw.callback");
        recorder.position(at(1_000), 120);
        recorder.seek(at(1_100), 8_000);
        recorder.position(at(1_200), 8_000);
        recorder.playing(at(1_400), true, "spw.callback");
        recorder.close(at(1_650));
        assertFalse(events.stream().anyMatch(event -> event.type().equals("play.interval")));
        var anchors = events.stream().filter(event -> event.type().equals("play.position_anchor")).toList();
        assertEquals(List.of("0", "120", "8000"), anchors.stream().map(event -> event.data().get("positionMs")).toList());
        assertEquals(List.of("true", "false", "false"), anchors.stream().map(event -> event.data().get("isPlayingSignal")).toList());
        assertEquals(List.of("300", "250"), events.stream().filter(event -> event.type().equals("play.activity"))
                .map(event -> event.data().get("elapsedMs")).toList());
    }

    @Test public void prolongedStationaryPositionRetainsTimingWithoutCountingAsListening() throws Exception {
        var events = new ArrayList<EchoEvent>();
        var recorder = new PlaybackRecorder(store(), events::add);
        recorder.open(at(0), true, Map.of());
        recorder.playing(at(0), true, "spw.callback");
        for (int i = 0; i <= 120; i++) {
            recorder.position(at(i * 1_000L), 15_000);
        }
        recorder.position(at(121_000), 16_000);
        recorder.position(at(122_000), 17_000);
        recorder.close(at(123_000));
        var stalled = events.stream().filter(event -> event.type().equals("play.stationary")).toList();
        assertEquals(8, stalled.size());
        assertEquals(120_000L, stalled.stream().mapToLong(event -> Long.parseLong(event.data().get("elapsedMs"))).sum());
        assertEquals(120, stalled.stream().mapToInt(event -> event.data().get("sampleDeltasMs").split(";").length).sum());
        assertEquals(1, events.stream().filter(event -> event.type().equals("player.position_discontinuity")).count());
        assertEquals(2_000L, events.stream().filter(event -> event.type().equals("play.interval"))
                .mapToLong(event -> Long.parseLong(event.data().get("elapsedMs"))).sum());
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

    @Test public void oneContinuousListenSurvivesAWeekChangeWithoutDuplicatingTime() throws Exception {
        var store = store();
        var events = new ArrayList<EchoEvent>();
        var recorder = new PlaybackRecorder(store, events::add);
        recorder.open(at(0), true, Map.of());
        recorder.track(at(0), track("overnight", false), "spw.snapshot");
        recorder.playing(at(0), true, "spw.callback");
        for (int second = 1; second <= 32; second++) {
            recorder.position(at(second * 1_000L), 20_000 + second * 1_000L);
        }
        recorder.close(at(32_200));
        store.append(events);

        var from = Instant.ofEpochMilli(START + 4_000);
        var to = Instant.ofEpochMilli(START + 6_000);
        var result = new EchoHistory(store).query(from, to);
        var spans = result.events().stream().filter(event -> event.type().equals("play.interval")).toList();
        assertEquals(1, spans.size());
        assertEquals(START + 1_000, spans.getFirst().intervalStart().longValue());
        assertEquals(START + 16_000, spans.getFirst().time().utc());
        assertEquals(31_000L, all(store).events().stream().filter(event -> event.type().equals("play.interval"))
                .mapToLong(event -> Long.parseLong(event.data().get("elapsedMs"))).sum());
    }

    @Test public void historyPreservesMixedUtf8FieldsAcrossFramesAndSnapshotBoundaries() throws Exception {
        var store = store();
        var events = new ArrayList<EchoEvent>();
        for (int i = 0; i <= WeekStore.BATCH_SIZE; i++) {
            String title = switch (i % 4) {
                case 0 -> "歌".repeat(3000);
                case 1 -> "";
                case 2 -> "a".repeat(1024);
                default -> "短曲🎵";
            };
            events.add(new EchoEvent(at(i), "test", i, "track", "local", null, "id-" + i,
                    null, Map.of("title", title), null, null));
        }
        store.append(events);
        var snapshot = store.committedFiles().getFirst();
        store.append(List.of(event(200, 1000, null)));
        var actual = new ArrayList<EchoEvent>();
        WeekStore.read(snapshot, actual::add, damage -> fail(damage.toString()));
        assertEquals(events, actual);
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
            @Override public HostObservation.Sample observation() {
                throw new IllegalStateException("synthetic-private-diagnostic");
            }
        });
        runtime.start();
        try {
            assertTrue(probe.await(5, TimeUnit.SECONDS));
            await(() -> contains(store, "library.complete"));
            await(() -> contains(store, "capture.unavailable"));
            assertEquals(CaptureStatus.RECORDING, runtime.status());
            Files.writeString(store.root.resolve("capture-paused"), "1");
            await(() -> contains(store, "capture.paused"));
            assertEquals(CaptureStatus.PAUSED, runtime.status());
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
        assertTrue(events.stream().anyMatch(event -> event.type().equals("capture.unavailable")
                && "host_snapshot".equals(event.data().get("capability"))));
        assertTrue(events.stream().noneMatch(event -> event.data().containsValue("synthetic-private-diagnostic")));
        assertEquals(CaptureStatus.STOPPED, runtime.status());
    }

    @Test public void reportsFailedCaptureWhenTheWriterCannotOpen() throws Exception {
        var store = store();
        try (var existingWriter = store.lock()) {
            var runtime = new EchoRuntime(store.root, Map.of(), null);
            runtime.start();
            await(() -> runtime.status() == CaptureStatus.FAILED);
            var failure = assertThrows(ExecutionException.class, () -> runtime.stop().get(5, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof java.io.IOException);
            assertEquals(CaptureStatus.FAILED, runtime.status());
        }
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

    private static class PlaybackHost implements EchoRuntime.Host {
        @Override public boolean playing() { return true; }
        @Override public Track current() { return null; }
        @Override public CompletionStage<List<Track>> library() {
            return CompletableFuture.completedFuture(List.of());
        }
        @Override public CompletionStage<String> artwork(String id) {
            return CompletableFuture.completedFuture(null);
        }
    }

    @Test public void playbackSnapshotsRecoverWithoutCallbacks() throws Exception {
        var store = store();
        var states = new AtomicInteger();
        var tracks = new AtomicInteger();
        var runtime = new EchoRuntime(store.root, Map.of(), new PlaybackHost() {
            @Override public boolean playing() {
                if (states.incrementAndGet() == 1) throw new IllegalStateException();
                return true;
            }
            @Override public Track current() {
                if (tracks.incrementAndGet() <= 2) throw new LinkageError();
                return track("recovered", false);
            }
        });
        runtime.start();
        try {
            await(() -> contains(store, "player.media"));
        } finally {
            runtime.stop().get(5, TimeUnit.SECONDS);
        }
        var events = all(store).events();
        assertEquals(2, states.get());
        assertEquals(3, tracks.get());
        assertEquals(2, events.stream().filter(e -> e.type().equals("capture.unavailable")).count());
        assertEquals(1, events.stream().filter(e -> e.type().equals("play.open")).count());
        assertTrue(events.stream().anyMatch(e -> e.type().equals("player.media")
                && "spw:recovered".equals(e.resource())));
    }

    @Test public void callbacksSupersedeInFlightSnapshotsAndEmptyMediaIsFinal() throws Exception {
        var store = store();
        var stateRead = new CountDownLatch(1);
        var mediaRead = new CountDownLatch(1);
        var paused = new CompletableFuture<Void>();
        var switched = new CompletableFuture<Void>();
        var tracks = new AtomicInteger();
        var runtime = new EchoRuntime(store.root, Map.of(), new PlaybackHost() {
            @Override public boolean playing() {
                stateRead.countDown();
                paused.orTimeout(5, TimeUnit.SECONDS).join();
                return true;
            }
            @Override public Track current() {
                if (tracks.incrementAndGet() > 1) return null;
                mediaRead.countDown();
                switched.orTimeout(5, TimeUnit.SECONDS).join();
                return track("stale", false);
            }
        });
        runtime.start();
        try {
            assertTrue(stateRead.await(5, TimeUnit.SECONDS));
            runtime.onPlaying(false);
            paused.complete(null);
            assertTrue(mediaRead.await(5, TimeUnit.SECONDS));
            runtime.onMedia(() -> track("next", false));
            switched.complete(null);
            await(() -> tracks.get() >= 2);
            await(() -> contains(store, "player.is_playing"));
        } finally {
            paused.complete(null);
            switched.complete(null);
            runtime.stop().get(5, TimeUnit.SECONDS);
        }
        assertEquals(2, tracks.get());
        assertTrue(all(store).events().stream().noneMatch(e -> e.type().equals("play.open")
                || e.type().equals("capture.unavailable") || "spw:stale".equals(e.resource())));
    }

    @Test public void failedReadyRefreshLeavesGapBeforeNewTrack() throws Exception {
        var store = store();
        var tracks = new AtomicInteger();
        var confirmed = new LinkedBlockingQueue<String>();
        var runtime = new EchoRuntime(store.root, Map.of(), new PlaybackHost() {
            @Override public CompletionStage<String> artwork(String id) {
                confirmed.add(id);
                return super.artwork(id);
            }
            @Override public Track current() {
                return switch (tracks.incrementAndGet()) {
                    case 1 -> track("old", false);
                    case 2 -> throw new IllegalStateException();
                    default -> track("new", false);
                };
            }
        });
        runtime.start();
        try {
            assertEquals("old", confirmed.poll(5, TimeUnit.SECONDS));
            runtime.onState("Ready");
            assertEquals("new", confirmed.poll(5, TimeUnit.SECONDS));
        } finally {
            runtime.stop().get(5, TimeUnit.SECONDS);
        }
        var events = all(store).events();
        assertEquals(Arrays.asList("spw:old", null, "spw:new"), events.stream()
                .filter(e -> e.type().equals("player.media")).map(EchoEvent::resource).toList());
        assertTrue(events.stream().anyMatch(e -> e.type().equals("play.activity") && e.resource() == null
                && Long.parseLong(e.data().get("elapsedMs")) > 0));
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
