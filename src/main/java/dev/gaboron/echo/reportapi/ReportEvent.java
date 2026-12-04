package dev.gaboron.echo.reportapi;

import java.util.Map;

/** A decoded .echo event. Field values and nulls match the stored event. */
public record ReportEvent(
        long utcMillis, long monotonicNanos, String zone, int offsetSeconds,
        String session, long sequence, String type, String source, String play, String resource,
        String related, Map<String, String> data, Long intervalStart, String importBatch
) {
    public ReportEvent {
        data = Map.copyOf(data);
    }

    public String id() {
        return session + ":" + sequence;
    }
}
