package dev.gaboron.echo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.function.Consumer;

/** Converts observed platform signals into raw events and position-backed playback intervals. */
final class PlaybackRecorder {
    static final long MAX_SAMPLE_GAP = 3_500;
    private static final long CHECKPOINT_PERIOD = 15_000;
    private static final int MAX_CHECKPOINT_SAMPLES = 64;
    private static final long ACTIVITY_CHECKPOINT_PERIOD = 60_000;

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
    private final ArrayList<Sample> segment = new ArrayList<>();
    private boolean stationarySegment;
    private Sample persistedEndpoint;
    private Sample observed;
    private Moment activity;
    private String anchoredPlay;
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
        previousTime = null;
        heartbeat = time;
        emit(time, enabled ? "capture.enabled" : "capture.paused", "echo", null, Map.of());
    }

    void close(Moment time) {
        endPlay(time, "collector_closed");
        emit(time, "session.close", "echo", null, Map.of());
    }

    void tick(Moment time) {
        if (!enabled) return;
        clock(time);
        if (last != null && last.time.elapsed(time) > MAX_SAMPLE_GAP) {
            Sample beforeGap = last;
            breakSegment("observation_gap");
            finishActivity(beforeGap.time, "observation_gap");
            emitFor(time, "coverage.gap", "echo", play, resource(), null, Map.of("reason", "position_silent",
                    "elapsedMs", value(beforeGap.time.elapsed(time))), beforeGap.time.utc());
            observed = null;
        }
        if (activity != null && activity.elapsed(time) >= ACTIVITY_CHECKPOINT_PERIOD) {
            finishActivity(time, "checkpoint");
            activity = time;
        }
        if (heartbeat.elapsed(time) >= 300_000) {
            emit(time, "capture.heartbeat", "echo", null, Map.of());
            heartbeat = time;
        }
    }

    void clock(Moment time) {
        if (!enabled) return;
        if (previousTime != null) {
            long elapsed = previousTime.elapsed(time);
            long wall = time.utc() - previousTime.utc();
            if (wall < 0 || Math.abs(wall - elapsed) > 2_000 || elapsed > 5_000) {
                breakSegment("clock_or_observation_gap");
                finishActivity(previousTime, "clock_or_observation_gap");
                emit(time, "clock.discontinuity", "echo", null, Map.of("previousUtc", value(previousTime.utc()),
                        "wallDeltaMs", value(wall), "monotonicDeltaMs", value(elapsed)));
                observed = null;
            }
            if (!previousTime.zone().equals(time.zone()) || previousTime.offset() != time.offset()) {
                breakSegment("zone_changed");
                finishActivity(previousTime, "zone_changed");
                observed = null;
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
        observed = null;
        timedLyrics = null;
        last = null;
    }

    void playing(Moment time, boolean value, String source) {
        if (Objects.equals(playing, value)) return;
        playing = value;
        if (!value) {
            breakSegment("is_playing_false");
            finishActivity(time, "is_playing_false");
        }
        emit(time, "player.is_playing", source, null, Map.of("value", Boolean.toString(value)));
        startIfActive(time);
    }

    void state(Moment time, String value) {
        if (Objects.equals(state, value)) return;
        state = value;
        if (!"Ready".equals(state)) {
            breakSegment("state_" + value);
            finishActivity(time, "state_" + value);
        }
        emit(time, "player.state", "spw.callback", null, Map.of("value", value));
        if (terminal()) {
            endPlay(time, "state_" + value);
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

    void rawObservation(Moment time, HostObservation observation) {
        emitFor(time, observation.type(), observation.source(), null, observation.resource(), observation.related(),
                observation.fields(), null);
    }

    void track(Moment time, Track track, String source) {
        String old = resource();
        String next = track == null ? null : track.resource();
        if (!Objects.equals(old, next)) {
            if (old != null) endPlay(time, "media_changed");
            // Keep the same play, but close unattributed activity before assigning a resource.
            else finishActivity(time, "media_observed");
            observed = null;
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
        breakSegment("seek");
        var fields = new HashMap<String, String>();
        fields.put("targetMs", value(target));
        if (observed != null) {
            fields.put("previousObservedMs", value(observed.position));
            fields.put("previousObservedUtcMs", value(observed.time.utc()));
            fields.put("previousObservedAgeMs", value(observed.time.elapsed(time)));
            addPositionPattern(fields, observed, time, target);
        }
        emit(time, "player.seek", "spw.callback", null, fields);
        observed = null;
    }

    void position(Moment time, long target) {
        if (target < 0) return;
        boolean active = active();
        if (active) startIfActive(time);
        var sample = new Sample(time, target, play, state, playing);
        Sample previous = observed;
        observed = sample;
        if (!active) {
            if (previous == null || target != previous.position) {
                positionAnchor(sample, "outside_playing_signal");
                if (previous != null && target < previous.position) discontinuity(previous, sample, "backward");
            }
            return;
        }
        if (current != null) snapshot(time, current,
                current.fields().containsKey("favorite") ? "spw.snapshot" : "spw.lyrics_callback");
        if (!Objects.equals(anchoredPlay, sample.play)) {
            positionAnchor(sample, "first_playing_sample");
            persistedEndpoint = sample;
            anchoredPlay = sample.play;
        }
        if (last != null) {
            extendTrajectory(sample);
        } else if (previous != null && target < previous.position) {
            discontinuity(previous, sample, "backward");
        }
        segment.add(sample);
        last = sample;
        if (segment.getFirst().time.elapsed(time) >= CHECKPOINT_PERIOD || segment.size() >= MAX_CHECKPOINT_SAMPLES) {
            checkpointTrajectory("checkpoint");
        }
    }

    void checkpointForReport(Moment time) {
        if (last != null) checkpointTrajectory("report_boundary");
        if (activity != null) {
            finishActivity(time, "report_boundary");
            activity = time;
        }
    }

    private void checkpointTrajectory(String reason) {
        if (segment.size() < 2) return;
        finishSegment(reason);
        segment.add(last);
    }

    private void extendTrajectory(Sample sample) {
        String boundary = boundary(last, sample);
        if ("unchanged".equals(boundary)) {
            if (stationarySegment) return;
            finishSegment("position_discontinuity");
            stationarySegment = true;
            segment.add(last);
            discontinuity(last, sample, boundary);
        } else if (boundary != null) {
            finishSegment("position_discontinuity");
            stationarySegment = false;
            if (boundary.equals("sample_gap")) finishActivity(last.time, "observation_gap");
            discontinuity(last, sample, boundary);
            startIfActive(sample.time);
        } else if (stationarySegment && sample.position != last.position) {
            finishSegment("position_resumed");
            stationarySegment = false;
            segment.add(last);
        }
    }

    private static String boundary(Sample before, Sample after) {
        long elapsed = before.time.elapsed(after.time);
        long progress = after.position - before.position;
        if (elapsed < 0 || elapsed > MAX_SAMPLE_GAP) return "sample_gap";
        if (progress < 0) return "backward";
        if (progress > elapsed * 3 + 1_500) return "forward_jump";
        if (progress == 0 && elapsed >= 500) return "unchanged";
        return null;
    }

    private void discontinuity(Sample before, Sample after, String kind) {
        var fields = new HashMap<String, String>();
        fields.put("kind", kind);
        fields.put("fromMs", value(before.position));
        fields.put("toMs", value(after.position));
        fields.put("fromUtcMs", value(before.time.utc()));
        fields.put("fromMonotonicNs", value(before.time.nanos()));
        fields.put("elapsedMs", value(before.time.elapsed(after.time)));
        if (before.play != null) fields.put("previousPlay", before.play);
        addPositionPattern(fields, before, after.time, after.position);
        emit(after.time, "player.position_discontinuity", "spw.callback", null, fields);
    }

    private void addPositionPattern(Map<String, String> data, Sample before, Moment time, long target) {
        if (current == null || target < 0 || target >= before.position || before.time.elapsed(time) > MAX_SAMPLE_GAP) return;
        var length = current.fields().get("durationMs");
        if (length == null) return;
        long duration = Long.parseLong(length);
        long tolerance = Math.min(2_000, duration / 4);
        if (target <= tolerance && before.position >= duration - tolerance && before.position <= duration + tolerance) {
            data.put("positionPattern", "near_end_to_near_start");
            data.put("durationMs", length);
        }
    }

    private boolean terminal() {
        return "Idle".equals(state) || "Ended".equals(state);
    }

    private boolean active() {
        return enabled && Boolean.TRUE.equals(playing) && !terminal() && !"Buffering".equals(state);
    }

    private void startIfActive(Moment time) {
        if (!active()) return;
        if (activity == null) activity = time;
        if (play != null) return;
        play = session + "/" + (sequence + 1);
        var fields = new HashMap<String, String>();
        if (observed != null) {
            fields.put("priorObservedPositionMs", value(observed.position));
            fields.put("priorObservedUtcMs", value(observed.time.utc()));
        }
        emit(time, "play.open", "echo", previousPlay, fields);
    }

    private void endPlay(Moment time, String reason) {
        breakSegment(reason);
        finishActivity(time, reason);
        if (play == null) return;
        var data = new HashMap<String, String>();
        data.put("reason", reason);
        if (observed != null) data.put("lastObservedMs", value(observed.position));
        emit(time, "play.close", "echo", null, data);
        previousPlay = play;
        play = null;
    }

    private void breakSegment(String reason) {
        finishSegment(reason);
        last = null;
        stationarySegment = false;
    }

    private void finishSegment(String reason) {
        if (segment.isEmpty()) return;
        var first = segment.getFirst();
        if (segment.size() >= 2) {
            String type = stationarySegment ? "play.stationary" : "play.interval";
            String precision = stationarySegment ? "unchanged_position_samples" : "bounded_by_position_samples";
            emitFor(last.time, type, "echo", play, resource(), null, Map.of(
                    "fromPositionMs", value(first.position), "toPositionMs", value(last.position),
                    "fromMonotonicNs", value(first.time.nanos()), "elapsedMs", value(first.time.elapsed(last.time)),
                    "reason", reason, "precision", precision,
                    "sampleDeltasMs", sampleDeltas(first)), first.time.utc());
            persistedEndpoint = last;
        } else if (first != persistedEndpoint) {
            positionAnchor(first, reason);
        }
        segment.clear();
    }

    private String sampleDeltas(Sample first) {
        var deltas = new StringJoiner(";");
        var before = first;
        for (int i = 1; i < segment.size(); i++) {
            var sample = segment.get(i);
            long monotonic = first.time.elapsed(sample.time) - first.time.elapsed(before.time);
            long wallCorrection = sample.time.utc() - before.time.utc() - monotonic;
            deltas.add(monotonic + "," + (sample.position - before.position) + "," + wallCorrection);
            before = sample;
        }
        return deltas.toString();
    }

    private void positionAnchor(Sample sample, String reason) {
        emitFor(sample.time, "play.position_anchor", "spw.callback", sample.play, resource(), null,
                Map.of("positionMs", value(sample.position), "reason", reason,
                        "playerState", Objects.toString(sample.state, "unknown"),
                        "isPlayingSignal", Objects.toString(sample.playing, "unknown")), null);
    }

    private void finishActivity(Moment time, String reason) {
        if (activity == null) return;
        long elapsed = activity.elapsed(time);
        if (elapsed > 0) {
            emitFor(time, "play.activity", "echo", play, resource(), null, Map.of(
                    "elapsedMs", value(elapsed), "fromMonotonicNs", value(activity.nanos()),
                    "reason", reason, "precision", "player_state_only"), activity.utc());
        }
        activity = null;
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

    private record Sample(Moment time, long position, String play, String state, Boolean playing) {}
}
