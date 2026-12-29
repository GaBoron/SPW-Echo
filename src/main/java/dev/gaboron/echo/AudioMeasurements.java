package dev.gaboron.echo;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.gaboron.echo.reportapi.ReportAudio;
import dev.gaboron.echo.reportapi.ReportEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Joins the last completed offline scan to the history used for settlement. */
final class AudioMeasurements {
    private record Entry(String location, JsonObject measured) {}
    private final Map<String, Entry> entries = new HashMap<>();
    private final Map<String, String> locations = new HashMap<>();
    private final Map<String, Long> durations = new HashMap<>();

    static AudioMeasurements load(Path root) {
        var result = new AudioMeasurements();
        var path = root.resolve("analysis.ndjson");
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 16 * 1024 * 1024) {
                return result;
            }
            try (var reader = Files.newBufferedReader(path)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.length() > 4096) continue;
                    try {
                        result.add(JsonParser.parseString(line).getAsJsonObject());
                    } catch (RuntimeException malformed) {
                        // A damaged row does not invalidate other tracks or the listening history.
                    }
                }
            }
        } catch (IOException unavailable) {
            return new AudioMeasurements();
        }
        return result;
    }

    private void add(JsonObject row) {
        var resource = string(row, "resource");
        var location = string(row, "locationFingerprint");
        var measured = row.getAsJsonObject("measured");
        if (resource.isEmpty() || !location.matches("[0-9a-f]{64}") || measured == null
                || !"echo-pcm-v1".equals(string(measured, "source"))
                || !"ok".equals(string(measured, "status"))
                || !string(measured, "sha256").matches("[0-9a-f]{64}")) return;
        var entry = new Entry(location, measured);
        // Conflicting content for one resource cannot be assigned to individual listens.
        entries.merge(resource, entry, (a, b) -> a.equals(b) ? a : new Entry("", null));
    }

    private static String string(JsonObject object, String name) {
        var field = object.get(name);
        return field != null && field.isJsonPrimitive() && field.getAsJsonPrimitive().isString()
                ? field.getAsString() : "";
    }

    void snapshot(ReportEvent event) {
        var resource = event.resource();
        var location = event.data().get("locationFingerprint");
        if (location != null && entries.containsKey(resource)) {
            locations.merge(resource, location, (a, b) -> a.equals(b) ? a : "");
        }
    }

    void listen(String resource, long duration) {
        if (entries.containsKey(resource)) durations.merge(resource, duration, Long::sum);
    }

    ReportAudio summarize(long listeningMs) {
        var bpm = new Average();
        var loudness = new Average();
        var peak = new Average();
        var crest = new Average();
        var onsets = new Average();
        var keys = new HashMap<String, Long>();
        long covered = 0;
        for (var item : durations.entrySet()) {
            var resource = item.getKey();
            var entry = entries.get(resource);
            var location = resource.startsWith("local:") ? resource.substring(6) : locations.get(resource);
            if (entry.measured == null || !entry.location.equals(location)) continue;
            var data = entry.measured;
            long ms = item.getValue();
            boolean valid = bpm.add(data, "bpm", ms, 60, 200);
            valid |= loudness.add(data, "integratedLUFS", ms, -70, 100);
            valid |= peak.add(data, "samplePeakDbFS", ms, -1000, 100);
            valid |= crest.add(data, "crestFactorDb", ms, 0, 100);
            valid |= onsets.add(data, "onsetsPerSecond", ms, 0, 100);
            var key = string(data, "musicalKey");
            if (key.matches("(?:[ACDFG]#?|[BE]) (?:major|minor)")) {
                keys.merge(key, ms, Long::sum);
                valid = true;
            }
            if (valid) covered += ms;
        }
        return new ReportAudio(listeningMs, covered, bpm.result(), loudness.result(),
                peak.result(), crest.result(), onsets.result(), keys);
    }

    private static final class Average {
        private long covered;
        private double sum;

        boolean add(JsonObject data, String name, long ms, double min, double max) {
            var field = data.get(name);
            if (field == null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isNumber()) return false;
            double value = field.getAsDouble();
            if (!Double.isFinite(value) || value < min || value > max) return false;
            sum += value * ms;
            covered += ms;
            return true;
        }

        ReportAudio.Metric result() {
            return new ReportAudio.Metric(covered, covered == 0 ? null : sum / covered);
        }
    }
}
