package dev.gaboron.echo;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.time.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;

record ReportEdition(String id, LocalDate start, LocalDate end, LocalDateTime release, ReportRelease resources) {
    static List<ReportEdition> read(Reader source) throws IOException {
        var lines = new BufferedReader(source);
        if (!"echo-reports-v1".equals(lines.readLine())) throw new IOException("Unsupported Echo report index schema");
        var editions = new LinkedHashMap<String, ReportEdition>();
        for (String line; (line = lines.readLine()) != null;) {
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            try {
                var fields = line.strip().split("\t", -1);
                if (fields.length < 3 || fields.length > 4) throw new IllegalArgumentException("Invalid index fields");
                var resources = new ReportRelease(fields[0], fields[1], fields[2]);
                var edition = create(fields[0], fields.length == 4 ? fields[3] : "", resources);
                if (editions.putIfAbsent(edition.id(), edition) != null) {
                    throw new IllegalArgumentException("Duplicate period");
                }
            } catch (IllegalArgumentException | DateTimeException invalid) {
                throw new IOException("Invalid Echo report catalog entry: " + line, invalid);
            }
        }
        return List.copyOf(editions.values());
    }

    static ReportEdition create(String id, String releaseTime, ReportRelease resources) {
        if (!id.matches("[0-9]{4}(-(0[1-9]|1[0-2]))?")) throw new IllegalArgumentException("Invalid period ID");
        var start = id.length() == 4 ? Year.parse(id).atDay(1) : YearMonth.parse(id).atDay(1);
        var end = id.length() == 4 ? start.plusYears(1) : start.plusMonths(1);
        var release = releaseTime.isEmpty() ? end.atStartOfDay() : LocalDateTime.parse(releaseTime);
        if (release.isBefore(end.atStartOfDay())) throw new IllegalArgumentException("Release before period end");
        return new ReportEdition(id, start, end, release, resources);
    }

    long releaseMillis(ZoneId zone) {
        return Math.max(release.atZone(zone).toInstant().toEpochMilli(), settlementMillis(zone));
    }

    long settlementMillis(ZoneId zone) {
        // One bounded position sample may arrive across the boundary before the recording is sealed.
        return end.atStartOfDay(zone).toInstant().toEpochMilli() + PlaybackRecorder.MAX_SAMPLE_GAP;
    }

    boolean yearly() {
        return id.length() == 4;
    }

    int staticHours() {
        return yearly() ? 12 : 1;
    }

    int dynamicHours() {
        return yearly() ? 180 : 15;
    }

    CoverTier coverTier(long listeningMs) {
        long fullHours = TimeUnit.MILLISECONDS.toHours(listeningMs);
        if (fullHours >= dynamicHours()) return CoverTier.DYNAMIC;
        if (fullHours >= staticHours()) return CoverTier.STATIC;
        return CoverTier.NONE;
    }
}
