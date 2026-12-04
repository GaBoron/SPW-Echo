package dev.gaboron.echo;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class ObservationJournalTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final long MONDAY = Instant.parse("2026-12-06T16:00:00Z").toEpochMilli();

    @Test public void queueBaselinesAndPatchesRetainBothOrdersAndDuplicateTracks() throws Exception {
        var store = store();
        var events = new ArrayList<EchoEvent>();
        var journal = new ObservationJournal(new PlaybackRecorder(store, events::add), store);
        var a = new HostObservation.Entry(7, "spw:same");
        var b = new HostObservation.Entry(8, "spw:same");
        var c = new HostObservation.Entry(9, "spw:another");
        var first = new HostObservation.Queue("Random", 0, 1, true, List.of(a, b, c), List.of(c, a, b));
        journal.sample(at(0), sample(first));
        journal.sample(at(2_000), sample(first));
        journal.sample(at(4_000), sample(new HostObservation.Queue("Random", 0, 2, true, first.normal(), first.random())));
        journal.sample(at(6_000), sample(new HostObservation.Queue("Circle", 1, -1, true, List.of(a, c), List.of())));
        store.append(events);
        var roundTrip = new ArrayList<EchoEvent>();
        WeekStore.read(store.files().getFirst(), roundTrip::add, damage -> fail(damage.toString()));
        var states = roundTrip.stream().filter(event -> event.type().equals("queue.state")).toList();
        assertEquals(List.of("7", "8", "9"), states.stream().map(event -> event.data().get("entryId")).toList());
        var patches = roundTrip.stream().filter(event -> event.type().equals("queue.patch")).toList();
        assertEquals(4, patches.size());
        assertEquals(Map.of("lane", "normal", "reset", "false", "start", "1", "removed", "1", "inserted", "0", "size", "2"),
                patches.get(2).data());
        assertEquals("7\tspw:same\n8\tspw:same\n9\tspw:another", roundTrip.stream()
                .filter(event -> event.type().equals("queue.entries") && event.related().equals(patches.getFirst().related()))
                .findFirst().orElseThrow().data().get("rows"));
        assertEquals(4, roundTrip.stream().filter(event -> event.type().equals("queue.complete")).count());
    }

    @Test public void supplementaryLossResendsBaselinesWithoutClosingPlayback() throws Exception {
        var store = store();
        var events = new ArrayList<EchoEvent>();
        var recorder = new PlaybackRecorder(store, events::add);
        var journal = new ObservationJournal(recorder, store);
        recorder.open(at(-2_000), true, Map.of());
        recorder.playing(at(-2_000), true, "spw.callback");
        recorder.position(at(-1_000), 8_000);
        var queue = sample(new HostObservation.Queue("RepeatOne", 0, -1, true,
                List.of(new HostObservation.Entry(1, "spw:track")), List.of()));
        journal.sample(at(-1_000), queue);
        var settings = HostObservation.snapshot("settings.state", "spw.internal", null, Map.of("volume", "0.4"));
        journal.record(at(-1_000), settings);
        journal.record(at(-900), settings);
        journal.reset();
        journal.sample(at(-800), queue);
        journal.sample(at(0), queue);
        recorder.position(at(1_000), 10_000);
        recorder.close(at(1_100));
        assertEquals(1, events.stream().filter(event -> event.type().equals("settings.state")).count());
        assertEquals(6, events.stream().filter(event -> event.type().equals("queue.patch")
                && event.data().get("reset").equals("true")).count());
        assertEquals(1, events.stream().filter(event -> event.type().equals("play.open")).count());
        assertEquals(List.of("2000"), events.stream().filter(event -> event.type().equals("play.interval"))
                .map(event -> event.data().get("elapsedMs")).toList());
    }

    @Test public void resourceAndTagNormalizationRejectSensitivePayloads() {
        var path = "C:\\Users\\Someone\\Music\\secret.flac";
        assertEquals("spw:library-id_1", Track.reference("library-id_1"));
        assertEquals("spw-digest:" + Track.fingerprint(path), Track.reference(path));
        assertFalse(AudioFileFacts.allowedTag("languageTag", path));
        assertFalse(AudioFileFacts.allowedTag("isrc", "some account data"));
        assertTrue(AudioFileFacts.allowedTag("bpmTag", "138.5"));
        assertTrue(AudioFileFacts.allowedTag("musicalKeyTag", "F♯ minor"));
        assertTrue(AudioFileFacts.allowedTag("languageTag", "zh-Hant"));
        assertTrue(AudioFileFacts.allowedTag("originalReleaseDateTag", "2019-07-13"));
    }

    private static HostObservation.Sample sample(HostObservation.Queue queue) {
        return new HostObservation.Sample(List.of(), queue);
    }

    private static Moment at(long offset) {
        return new Moment(MONDAY + offset, (offset + 10_000) * 1_000_000, ZONE.getId(), 8 * 3_600);
    }

    private static WeekStore store() throws Exception {
        var fixtures = Files.createDirectories(Path.of("build", "test-fixtures"));
        var store = new WeekStore(Files.createTempDirectory(fixtures, "supplement-"), ZONE);
        store.initialize();
        return store;
    }
}
