package dev.gaboron.echo;

import java.time.LocalDate;
import java.util.*;

/** Records the optional observations without changing the playback interval state machine. */
final class ObservationJournal {
    private static final int QUEUE_PART = 64;
    private static final String QUEUE_SOURCE = "spw.internal.queue";
    private final PlaybackRecorder recorder;
    private final WeekStore store;
    private final Map<Key, Map<String, String>> previous = new HashMap<>();
    private LocalDate week;
    private HostObservation.Queue queue;

    private record Key(String type, String source, String resource, String capability) {}

    ObservationJournal(PlaybackRecorder recorder, WeekStore store) {
        this.recorder = recorder;
        this.store = store;
    }

    void reset() {
        previous.clear();
        queue = null;
    }

    void record(Moment time, HostObservation fact) {
        checkWeek(time);
        if (fact.snapshot()) {
            var key = new Key(fact.type(), fact.source(), fact.resource(), fact.fields().get("capability"));
            if (fact.fields().equals(previous.put(key, fact.fields()))) return;
        }
        recorder.rawObservation(time, fact);
    }

    void sample(Moment time, HostObservation.Sample sample) {
        checkWeek(time);
        for (var fact : sample.facts()) record(time, fact);
        var value = sample.queue();
        if (value == null || value.equals(queue)) return;
        if (queue == null || !value.normal().equals(queue.normal())) {
            patch(time, "normal", queue == null ? null : queue.normal(), value.normal());
        }
        if (queue == null || !value.random().equals(queue.random())) {
            patch(time, "random", queue == null ? null : queue.random(), value.random());
        }
        var active = active(value);
        var former = queue == null ? null : active(queue);
        var fields = new LinkedHashMap<>(Map.of("mode", value.mode(), "normalIndex", Integer.toString(value.normalIndex()),
                "randomIndex", Integer.toString(value.randomIndex()), "readyToSave", Boolean.toString(value.ready())));
        if (active != null) fields.put("entryId", Integer.toString(active.id()));
        if (former != null) fields.put("previousEntryId", Integer.toString(former.id()));
        recorder.rawObservation(time, HostObservation.action("queue.state", QUEUE_SOURCE,
                active == null ? null : active.resource(), former == null ? null : former.resource(), fields));
        queue = value;
    }

    private void checkWeek(Moment time) {
        var next = store.week(time.utc());
        if (!next.equals(week)) {
            reset();
            week = next;
        }
    }

    private static HostObservation.Entry active(HostObservation.Queue state) {
        boolean random = "Random".equals(state.mode());
        var order = random ? state.random() : state.normal();
        int index = random ? state.randomIndex() : state.normalIndex();
        return index >= 0 && index < order.size() ? order.get(index) : null;
    }

    private void patch(Moment time, String lane, List<HostObservation.Entry> before, List<HostObservation.Entry> after) {
        boolean reset = before == null;
        if (reset) before = List.of();
        int common = Math.min(before.size(), after.size());
        int start = 0;
        while (start < common && before.get(start).equals(after.get(start))) start++;
        int suffix = 0;
        while (suffix < common - start
                && before.get(before.size() - suffix - 1).equals(after.get(after.size() - suffix - 1))) suffix++;

        int inserted = after.size() - start - suffix;
        int removed = before.size() - start - suffix;
        String batch = UUID.randomUUID().toString();
        recorder.rawObservation(time, HostObservation.action("queue.patch", QUEUE_SOURCE, null, batch, Map.of(
                "lane", lane, "reset", Boolean.toString(reset), "start", Integer.toString(start),
                "removed", Integer.toString(removed), "inserted", Integer.toString(inserted),
                "size", Integer.toString(after.size()))));
        for (int offset = 0; offset < inserted; offset += QUEUE_PART) {
            var rows = new StringJoiner("\n");
            for (int i = offset; i < Math.min(inserted, offset + QUEUE_PART); i++) {
                var entry = after.get(start + i);
                rows.add(entry.id() + "\t" + (entry.resource() == null ? "" : entry.resource()));
            }
            recorder.rawObservation(time, HostObservation.action("queue.entries", QUEUE_SOURCE, null, batch,
                    Map.of("offset", Integer.toString(offset), "rows", rows.toString())));
        }
        recorder.rawObservation(time, HostObservation.action("queue.complete", QUEUE_SOURCE, null, batch, Map.of()));
    }
}
