package dev.gaboron.echo;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;

/** The immutable statistics available to a report edition. */
public record ListeningReport(
        String id, LocalDate start, LocalDate end, ZoneId calendarZone, Instant generatedAt,
        long listeningMs, long playerActivityMs, long playsStarted, int activeDays, int tracksHeard,
        int damagedFrames, CoverTier coverTier, ReportRelease release, String programResult
) {
    ListeningReport(String id, LocalDate start, LocalDate end, ZoneId zone, Instant generatedAt,
                    long listeningMs, long playerActivityMs, long playsStarted, int activeDays, int tracksHeard,
                    int damagedFrames, CoverTier coverTier, ReportRelease release) {
        this(id, start, end, zone, generatedAt, listeningMs, playerActivityMs, playsStarted, activeDays, tracksHeard,
                damagedFrames, coverTier, release, null);
    }

    ListeningReport withResult(byte[] result) {
        return new ListeningReport(id, start, end, calendarZone, generatedAt, listeningMs, playerActivityMs,
                playsStarted, activeDays, tracksHeard, damagedFrames, coverTier, release,
                Base64.getEncoder().encodeToString(result));
    }

    ListeningReport withRelease(ReportRelease release) {
        return new ListeningReport(id, start, end, calendarZone, generatedAt, listeningMs, playerActivityMs,
                playsStarted, activeDays, tracksHeard, damagedFrames, coverTier, release, programResult);
    }

    byte[] resultBytes() {
        return Base64.getDecoder().decode(programResult);
    }

    public boolean yearly() {
        return id.length() == 4;
    }
}
