package dev.gaboron.echo;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.LinkedHashMap;
import java.util.List;

record ReportEdition(String id, LocalDate start, LocalDate end, LocalDateTime release) {
    static List<ReportEdition> bundled() throws IOException {
        try (var stream = ReportEdition.class.getResourceAsStream("reports/editions.tsv")) {
            if (stream == null) throw new IOException("Missing bundled Echo report catalog");
            return read(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
    }

    static List<ReportEdition> read(Reader source) throws IOException {
        var lines = new BufferedReader(source);
        var editions = new LinkedHashMap<String, ReportEdition>();
        for (String line; (line = lines.readLine()) != null;) {
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            try {
                var fields = line.strip().split("\t", -1);
                if (fields.length > 2) throw new IllegalArgumentException("Too many fields");
                String id = fields[0];
                var start = id.matches("[0-9]{4}") ? Year.parse(id).atDay(1) : YearMonth.parse(id).atDay(1);
                var end = id.length() == 4 ? start.plusYears(1) : start.plusMonths(1);
                if (!id.matches("[0-9]{4}(-[0-9]{2})?")) throw new IllegalArgumentException("Invalid period ID");
                var release = fields.length == 1 ? end.atStartOfDay() : LocalDateTime.parse(fields[1]);
                if (release.isBefore(end.atStartOfDay())) throw new IllegalArgumentException("Release before period end");
                if (editions.putIfAbsent(id, new ReportEdition(id, start, end, release)) != null) {
                    throw new IllegalArgumentException("Duplicate period");
                }
            } catch (IllegalArgumentException | DateTimeException invalid) {
                throw new IOException("Invalid Echo report catalog entry: " + line, invalid);
            }
        }
        return List.copyOf(editions.values());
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

    int requiredHours() {
        return yearly() ? 12 : 1;
    }

    long requiredListeningMillis() {
        return Duration.ofHours(requiredHours()).toMillis();
    }
}
