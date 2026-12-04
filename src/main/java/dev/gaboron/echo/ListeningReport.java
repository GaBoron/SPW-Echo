package dev.gaboron.echo;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** The immutable statistics available to a report edition. */
public record ListeningReport(
        String id, LocalDate start, LocalDate end, ZoneId calendarZone, Instant generatedAt,
        long listeningMs, long playerActivityMs, long playsStarted, int activeDays, int tracksHeard,
        int damagedFrames, CoverTier coverTier, ReportRelease release
) {
    public boolean yearly() {
        return id.length() == 4;
    }
}
