package dev.gaboron.echo;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;

record EchoEvent(
        Moment time, String session, long sequence, String type, String source,
        String play, String resource, String related, Map<String, String> data,
        Long intervalStart, String importBatch
) {
    EchoEvent {
        data = Map.copyOf(data);
    }

    String id() {
        return session + ":" + sequence;
    }

    EchoEvent imported(String batch) {
        var payload = new java.util.HashMap<>(data);
        if (importBatch != null) payload.put("previousImportBatch", importBatch);
        return new EchoEvent(time, session, sequence, type, source, play, resource, related, payload,
                intervalStart, batch);
    }
}

record Moment(long utc, long nanos, String zone, int offset) {
    static Moment now() {
        long nanos = System.nanoTime();
        var time = Instant.now();
        var zone = ZoneId.systemDefault();
        return new Moment(time.toEpochMilli(), nanos, zone.getId(), zone.getRules().getOffset(time).getTotalSeconds());
    }

    long elapsed(Moment until) {
        return (until.nanos - nanos) / 1_000_000;
    }
}
