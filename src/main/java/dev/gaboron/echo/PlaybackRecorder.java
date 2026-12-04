package dev.gaboron.echo;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/** Converts observed platform signals into raw events and position-backed playback intervals. */
final class PlaybackRecorder {
    private static final long MAX_SAMPLE_GAP = 3_500;
    private static final long CHECKPOINT_PERIOD = 15_000;

    private final Consumer<EchoEvent> records;
    private final WeekStore calendar;
    private final String session = UUID.randomUUID().toString();
    private final Map<String, Track> snapshots = new HashMap<>();
    private long sequence;
    private boolean enabled;
    private Boolean playing;
    private String state;
    private Boolean timedLyrics;
    private String play;
    private String previousPlay;
    private Track current;
    private Sample last;
    private Sample segment;
    private Long position;
    private Moment previousTime;
    private Moment heartbeat;
    private java.time.LocalDate snapshotWeek;

    PlaybackRecorder(WeekStore calendar, Consumer<EchoEvent> records) {
        this.calendar = calendar;
        this.records = records;
    }

    void open(Moment time, boolean enabled, Map<String, String> environment) {
        emit(time, "session.open", "echo", null, environment);
        coverage(time, enabled);
    }

    void coverage(Moment time, boolean enabled) {
        if (!enabled) {
            endPlay(time, "capture_paused");
            resetObservation();
        }
        this.enabled = enabled;
        heartbeat = time;
        emit(time, enabled ? "capture.enabled" : "capture.paused", "echo", null, Map.of());
    }

    void close(Moment time) {
        endPlay(time, "collector_closed");
        emit(time, "session.close", "echo", null, Map.of());
    }

    void tick(Moment time) {
        clock(time);
        if (last != null && last.time.elapsed(time) > MAX_SAMPLE_GAP) {
            finishSegment("observation_gap");
            emitFor(time, "coverage.gap", "echo", play, resource(), null, Map.of("reason", "position_silent",
                    "elapsedMs", value(last.time.elapsed(time))), last.time.utc());
            last = null;
            position = null;
        }
        if (enabled && heartbeat.elapsed(time) >= 300_000) {
            emit(time, "capture.heartbeat", "echo", null, Map.of());
            heartbeat = time;
        }
    }

    void clock(Moment time) {
        if (previousTime != null) {
            long elapsed = previousTime.elapsed(time);
            long wall = time.utc() - previousTime.utc();
            if (wall < 0 || Math.abs(wall - elapsed) > 2_000 || elapsed > 5_000) {
                finishSegment("clock_or_observation_gap");
                emit(time, "clock.discontinuity", "echo", null, Map.of("previousUtc", value(previousTime.utc()),
                        "wallDeltaMs", value(wall), "monotonicDeltaMs", value(elapsed)));
                last = null;
                position = null;
            }
            if (!previousTime.zone().equals(time.zone()) || previousTime.offset() != time.offset()) {
                finishSegment("zone_changed");
                last = null;
                emit(time, "clock.zone", "echo", null, Map.of("previousZone", previousTime.zone(),
                        "previousOffset", value(previousTime.offset())));
            }
        }
        previousTime = time;
    }

    void loss(Moment time, long count) {
        endPlay(time, "dropped_input");
        resetObservation();
        emit(time, "coverage.gap", "echo", null, Map.of("reason", "callback_queue_overflow", "dropped", value(count)));
    }

    private void resetObservation() {
        playing = null;
        state = null;
        current = null;
        position = null;
        timedLyrics = null;
        last = null;
    }

    void playing(Moment time, boolean value, String source) {
        if (Objects.equals(playing, value)) return;
        playing = value;
        if (!value) breakSegment("is_playing_false");
        emit(time, "player.is_playing", source, null, Map.of("value", Boolean.toString(value)));
        startIfActive(time);
    }

    void state(Moment time, String value) {
        if (Objects.equals(state, value)) return;
        state = value;
        if (!"Ready".equals(state)) breakSegment("state_" + value);
        emit(time, "player.state", "spw.callback", null, Map.of("value", value));
        if (terminal()) {
            endPlay(time, "state_" + value);
            position = null;
        }
        startIfActive(time);
    }

    void lyrics(Moment time, int lines, boolean wordTiming, boolean translation) {
        if (Objects.equals(timedLyrics, lines > 0) && lines == 0) return;
        timedLyrics = lines > 0;
        emit(time, "lyrics.timeline", "spw.callback", null, Map.of("lines", value(lines),
                "wordTiming", Boolean.toString(wordTiming), "translationPresent", Boolean.toString(translation)));
    }

    void lyricsMedia(Moment time, Track track) {
        snapshot(time, track, "spw.lyrics_callback");
        emitFor(time, "lyrics.media_observed", "spw.lyrics_callback", null, track.resource(), null, Map.of(), null);
    }

    void lyricsFallback(Moment time, Track track) {
        emitFor(time, "lyrics.native_fallback_requested", "spw.lyrics_callback", null, track.resource(),
                null, Map.of(), null);
    }

    void artwork(Moment time, Track item, String fingerprint) {
        var data = fingerprint == null ? Map.of("status", "not_returned") : Map.of("embeddedSha256", fingerprint);
        emitFor(time, "track.embedded_artwork", "spw.library", null, item.resource(), null, data, null);
    }

    void track(Moment time, Track track, String source) {
        String old = resource();
        String next = track == null ? null : track.resource();
        if (!Objects.equals(old, next)) {
            if (old != null) endPlay(time, "media_changed");
            position = null;
            breakSegment("media_observed");
            current = track;
            timedLyrics = null;
            emit(time, "player.media", source, null, old == null ? Map.of() : Map.of("previousResource", old));
        } else {
            current = track;
        }
        if (track != null) snapshot(time, track, source);
        startIfActive(time);
    }

    void snapshot(Moment time, Track track, String source) {
        String resource = track.resource();
        if (resource == null) return;
        var week = calendar.week(time.utc());
        if (!week.equals(snapshotWeek)) {
            snapshots.clear();
            snapshotWeek = week;
        }
        var previous = snapshots.get(resource);
        // The host supplies a lightweight item for lyrics. Preserve the richer snapshot as well.
        if (track.equals(previous)) return;
        if (!"spw.lyrics_callback".equals(source) || previous == null) snapshots.put(resource, track);
        var fields = new HashMap<>(track.snapshot());
        if (previous != null && !"spw.lyrics_callback".equals(source) && previous.fields().containsKey("favorite")) {
            fields.put("previousFavorite", previous.fields().get("favorite"));
        }
        emitFor(time, "track.snapshot", source, resource.equals(resource()) ? play : null, resource, null, fields, null);
    }

    void seek(Moment time, long target) {
        Long previous = position;
        breakSegment("seek");
        position = null;
        var fields = new HashMap<String, String>();
        fields.put("targetMs", value(target));
        if (previous != null) fields.put("previousObservedMs", value(previous));
        emit(time, "player.seek", "spw.callback", null, fields);
    }

    void position(Moment time, long target) {
        if (target < 0) return;
        position = target;
        if (!active()) return;
        startIfActive(time);
        if (current != null) snapshot(time, current,
                current.fields().containsKey("favorite") ? "spw.snapshot" : "spw.lyrics_callback");
        var sample = new Sample(time, target);
        if (last != null) {
            long elapsed = last.time.elapsed(time);
            long progress = target - last.position;
            if (elapsed < 0 || elapsed > MAX_SAMPLE_GAP || progress < 0 || progress > elapsed * 3 + 1_500
                    || progress == 0 && elapsed >= 500) {
                finishSegment("position_discontinuity");
                emit(time, "player.position_discontinuity", "spw.callback", null, Map.of(
                        "fromMs", value(last.position), "toMs", value(target), "elapsedMs", value(elapsed)));
            }
        }
        if (segment == null) segment = sample;
        last = sample;
        if (segment.time.elapsed(time) >= CHECKPOINT_PERIOD) {
            finishSegment("checkpoint");
            segment = sample;
        }
    }

    private boolean terminal() {
        return "Idle".equals(state) || "Ended".equals(state);
    }

    private boolean active() {
        return enabled && Boolean.TRUE.equals(playing) && !terminal() && !"Buffering".equals(state);
    }

    private void startIfActive(Moment time) {
        if (!active() || play != null) return;
        play = session + "/" + (sequence + 1);
        emit(time, "play.open", "echo", previousPlay, position == null ? Map.of() : Map.of("positionMs", value(position)));
    }

    private void endPlay(Moment time, String reason) {
        breakSegment(reason);
        if (play == null) return;
        var data = new HashMap<String, String>();
        data.put("reason", reason);
        if (position != null) data.put("lastObservedMs", value(position));
        emit(time, "play.close", "echo", null, data);
        previousPlay = play;
        play = null;
    }

    private void breakSegment(String reason) {
        finishSegment(reason);
        last = null;
    }

    private void finishSegment(String reason) {
        if (segment != null && last != null && segment != last) {
            long elapsed = segment.time.elapsed(last.time);
            emitFor(last.time, "play.interval", "echo", play, resource(), null, Map.of(
                    "fromPositionMs", value(segment.position), "toPositionMs", value(last.position),
                    "fromMonotonicNs", value(segment.time.nanos()), "elapsedMs", value(elapsed),
                    "reason", reason, "precision", "bounded_by_position_samples"), segment.time.utc());
        }
        segment = null;
    }

    String resource() {
        return current == null ? null : current.resource();
    }

    void notice(Moment time, String type, String source, String related, Map<String, String> fields) {
        emitFor(time, type, source, null, null, related, fields, null);
    }

    void libraryMembership(Moment time, String resource, String type, String snapshot) {
        emitFor(time, type, "spw.library", null, resource, snapshot, Map.of(), null);
    }

    private void emit(Moment time, String type, String source, String related, Map<String, String> data) {
        emitFor(time, type, source, play, resource(), related, data, null);
    }

    private void emitFor(Moment time, String type, String source, String play, String resource, String related,
                         Map<String, String> data, Long from) {
        records.accept(new EchoEvent(time, session, ++sequence, type, source, play, resource, related, data, from, null));
    }

    private static String value(long number) {
        return Long.toString(number);
    }

    private record Sample(Moment time, long position) {}
}
