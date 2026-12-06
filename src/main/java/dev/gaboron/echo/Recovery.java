package dev.gaboron.echo;

import java.io.IOException;
import java.util.*;

record Recovery(boolean empty, List<WeekStore.Damage> damage, List<EchoEvent> interrupted) {
    static Recovery inspect(WeekStore store) throws IOException {
        var paths = store.files();
        var open = new HashMap<String, EchoEvent>();
        var closed = new HashSet<String>();
        var damage = new ArrayList<WeekStore.Damage>();
        // A session writes a durable open record before accepting playback, and heartbeats while enabled.
        for (var path : paths.subList(Math.max(0, paths.size() - 2), paths.size())) {
            WeekStore.read(path, event -> {
                if (event.importBatch() != null || event.source().equals("echo.maintenance")
                        || event.type().equals(HostListeningCapture.LIVE) || event.type().equals(HostListeningCapture.BACKFILL)) return;
                switch (event.type()) {
                    case "session.close" -> closed.add(event.session());
                    case "capture.interrupted" -> closed.add(event.related());
                    default -> {}
                }
                open.merge(event.session(), event, (a, b) -> a.sequence() > b.sequence() ? a : b);
            }, damage::add);
        }
        closed.forEach(open::remove);
        return new Recovery(paths.isEmpty(), damage, List.copyOf(open.values()));
    }

    void record(PlaybackRecorder recorder, Moment time) {
        if (empty) recorder.notice(time, "storage.initialized", "echo", null,
                Map.of("format", Integer.toString(WeekStore.FORMAT)));
        for (var issue : damage) {
            recorder.notice(time, "storage.damage", "echo", null, Map.of("file", issue.file().getFileName().toString(),
                    "offset", Long.toString(issue.offset()), "reason", Objects.toString(issue.reason(), "invalid_frame")));
        }
        for (var previous : interrupted) {
            recorder.notice(time, "capture.interrupted", "echo", previous.session(), Map.of(
                    "lastDurableUtc", Long.toString(previous.time().utc()), "lastEvent", previous.id(),
                    "precision", "unknown_after_last_durable_event"));
        }
    }
}
