package dev.gaboron.echo;

import dev.gaboron.echo.reportapi.ReportEvent;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.Set;

final class ReportStatistics {
    private final ReportEdition edition;
    private final AudioMeasurements audio;
    private final ZoneId zone;
    private final long from;
    private final long until;
    private final Set<LocalDate> activeDays = new HashSet<>();
    private final Set<String> tracks = new HashSet<>();
    private long listening;
    private long playerActivity;
    private long playsStarted;
    private boolean hasPlayback;

    ReportStatistics(ReportEdition edition, ZoneId zone) {
        this(edition, zone, new AudioMeasurements());
    }

    ReportStatistics(ReportEdition edition, ZoneId zone, AudioMeasurements audio) {
        this.audio = audio;
        this.edition = edition;
        this.zone = zone;
        from = edition.start().atStartOfDay(zone).toInstant().toEpochMilli();
        until = edition.end().atStartOfDay(zone).toInstant().toEpochMilli();
    }

    void accept(EchoEvent event) {
        accept(ReportHistory.decoded(event));
    }

    void accept(ReportEvent event) {
        long time = event.utcMillis();
        boolean inPeriod = time >= from && time < until;
        switch (event.type()) {
            case "play.interval" -> interval(event);
            case "play.activity" -> playerActivity += overlap(event.intervalStart(), time, elapsed(event));
            case "play.open" -> {
                if (inPeriod) playsStarted++;
            }
            case "play.position_anchor" -> {
                if (inPeriod && "true".equals(event.data().get("isPlayingSignal"))
                        && !"outside_playing_signal".equals(event.data().get("reason"))) {
                    observed(event.resource(), time, time);
                }
            }
        }
    }

    private void interval(ReportEvent event) {
        if (event.intervalStart() == null) return;
        long start = event.intervalStart();
        long end = event.utcMillis();
        if (end < from || start >= until) return;
        long duration;
        var trajectory = event.data().get("sampleDeltasMs");
        if (trajectory == null) {
            duration = overlap(start, end, elapsed(event));
        } else {
            duration = 0;
            long sample = start;
            for (String step : trajectory.split(";")) {
                var delta = step.split(",");
                long monotonic = Long.parseLong(delta[0]);
                long next = sample + monotonic + Long.parseLong(delta[2]);
                duration += overlap(sample, next, monotonic);
                sample = next;
            }
        }
        if (duration > 0) {
            listening += duration;
            audio.listen(event.resource(), duration);
            long first = Math.max(from, start);
            long last = Math.max(first, Math.min(end, until) - 1);
            observed(event.resource(), first, last);
        }
    }

    private static long elapsed(ReportEvent event) {
        return Long.parseLong(event.data().get("elapsedMs"));
    }

    private long overlap(Long start, long end, long duration) {
        if (start == null || duration <= 0) return 0;
        if (end == start) return end >= from && end < until ? duration : 0;
        if (end < start) return 0;
        long left = Math.max(start, from);
        long right = Math.min(end, until);
        if (right <= left) return 0;
        // Subtract rounded endpoints so adjacent periods partition the monotonic duration.
        return Math.round(duration * ((double) (right - start) / (end - start)))
                - Math.round(duration * ((double) (left - start) / (end - start)));
    }

    private void observed(String resource, long first, long last) {
        hasPlayback = true;
        if (resource != null) tracks.add(resource);
        var endDay = localDate(last);
        for (var day = localDate(first); !day.isAfter(endDay); day = day.plusDays(1)) {
            activeDays.add(day);
        }
    }

    private LocalDate localDate(long utc) {
        return Instant.ofEpochMilli(utc).atZone(zone).toLocalDate();
    }

    CoverTier coverTier() {
        return edition.coverTier(listening);
    }

    long listeningMs() {
        return listening;
    }

    ListeningReport finish(Instant generatedAt, int damage) {
        return finish(generatedAt, damage, coverTier());
    }

    ListeningReport finish(Instant generatedAt, int damage, CoverTier tier) {
        if (!hasPlayback && playerActivity == 0 && playsStarted == 0) return null;
        return new ListeningReport(edition.id(), edition.start(), edition.end(), zone, generatedAt,
                listening, playerActivity, playsStarted, activeDays.size(), tracks.size(), damage, tier, null, null, audio.summarize(listening));
    }
}
