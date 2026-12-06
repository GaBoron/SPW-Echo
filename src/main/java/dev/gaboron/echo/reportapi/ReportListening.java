package dev.gaboron.echo.reportapi;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Consumer;

/** Selects one source per listen while retaining independent raw events for other metrics. */
final class ReportListening {
    private static final long MATCH_WINDOW_MS = 15_000;
    private static final String HOST = "listen.host";
    private static final String BACKFILL = "listen.host_backfill";

    private record Play(String id, String track, long start, long end) {
        Play extend(ReportEvent interval) {
            var resource = Objects.equals(track, interval.resource()) ? track : null;
            return new Play(id, resource, Math.min(start, interval.intervalStart()), Math.max(end, interval.utcMillis()));
        }
    }

    private ReportListening() {}

    static void read(ReportInput input, Consumer<ReportEvent> events,
                     Consumer<ReportDamage> damage) throws IOException {
        var hostRows = new LinkedHashMap<String, ReportEvent>();
        var plays = new HashMap<String, Play>();
        var zone = input.calendarZone();
        var from = input.start().atStartOfDay(zone).toInstant().toEpochMilli();
        var until = input.end().atStartOfDay(zone).toInstant().toEpochMilli();
        input.readEvents(event -> {
            if ((event.type().equals(HOST) || event.type().equals(BACKFILL))
                    && event.related() != null && event.utcMillis() >= from - MATCH_WINDOW_MS && event.utcMillis() < until) {
                hostRows.put(event.related(), event);
            } else if (event.type().equals("play.interval") && event.play() != null && event.resource() != null
                    && event.intervalStart() != null && event.utcMillis() >= from - MATCH_WINDOW_MS
                    && event.intervalStart() < until + MATCH_WINDOW_MS) {
                plays.compute(event.play(), (id, prior) -> prior == null
                        ? new Play(id, event.resource(), event.intervalStart(), event.utcMillis()) : prior.extend(event));
            }
        }, ignored -> {});
        var byTrack = new HashMap<String, List<Play>>();
        for (var play : plays.values()) {
            if (play.track() != null) byTrack.computeIfAbsent(play.track(), ignored -> new ArrayList<>()).add(play);
        }
        var selected = new ArrayList<ReportEvent>();
        var proposed = new HashMap<String, List<ReportEvent>>();
        for (var row : hostRows.values()) {
            long duration = duration(row);
            if (duration <= 0 || row.utcMillis() < 0 || duration > Long.MAX_VALUE - row.utcMillis()) continue;
            long start = row.utcMillis();
            var candidates = byTrack.getOrDefault(row.resource(), List.of());
            var matching = candidates.stream().filter(play -> Math.abs(play.start() - start) <= MATCH_WINDOW_MS).toList();
            if (matching.size() == 1) {
                var play = matching.getFirst();
                // Preserve measured distribution when samples span multiple calendar buckets.
                if (play.start() >= from && play.end() < until && start >= from && sameHour(start, play, zone)) {
                    proposed.computeIfAbsent(play.id(), ignored -> new ArrayList<>()).add(row);
                }
            } else if (matching.isEmpty() && start >= from && candidates.stream().noneMatch(
                    play -> play.start() < start + duration && play.end() > start)) {
                selected.add(row);
            }
        }
        var replaced = new HashSet<String>();
        for (var entry : proposed.entrySet()) {
            if (entry.getValue().size() == 1) {
                replaced.add(entry.getKey());
                selected.add(entry.getValue().getFirst());
            }
        }
        var metadata = new HashSet<String>();
        input.readEvents(event -> {
            if (event.type().equals("track.snapshot") && event.resource() != null && event.utcMillis() < until) {
                metadata.add(event.resource());
            }
            if (!replaced.contains(event.play()) || !(event.type().equals("play.open") || event.type().equals("play.interval"))) {
                events.accept(event);
            }
        }, damage);
        selected.sort(Comparator.comparingLong(ReportEvent::utcMillis).thenComparing(ReportEvent::id));
        for (var row : selected) {
            String play = "spw-listen:" + row.related();
            if (row.resource() != null) {
                var trackData = new HashMap<>(row.data());
                trackData.remove("elapsedMs");
                if (metadata.contains(row.resource())) trackData.keySet().retainAll(Set.of("performingArtists"));
                if (!trackData.isEmpty()) events.accept(project(row, "track.snapshot", null, 0, trackData, null));
            }
            events.accept(project(row, "play.open", play, 1, Map.of(), null));
            events.accept(project(row, "play.interval", play, 2,
                    Map.of("elapsedMs", Long.toString(duration(row)), "precision", "host_total_at_start"), row.utcMillis()));
        }
    }

    private static boolean sameHour(long hostStart, Play play, ZoneId zone) {
        var hostHour = Instant.ofEpochMilli(hostStart).atZone(zone).truncatedTo(ChronoUnit.HOURS);
        return hostHour.equals(Instant.ofEpochMilli(play.start()).atZone(zone).truncatedTo(ChronoUnit.HOURS))
                && hostHour.equals(Instant.ofEpochMilli(play.end()).atZone(zone).truncatedTo(ChronoUnit.HOURS));
    }

    private static long duration(ReportEvent event) {
        try {
            return Long.parseLong(event.data().get("elapsedMs"));
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    private static ReportEvent project(ReportEvent row, String type, String play, long sequence,
                                       Map<String, String> data, Long start) {
        return new ReportEvent(row.utcMillis(), 0, row.zone(), row.offsetSeconds(), "stats-" + row.session(), sequence,
                type, row.source(), play, row.resource(), row.related(), data, start, row.importBatch());
    }
}
