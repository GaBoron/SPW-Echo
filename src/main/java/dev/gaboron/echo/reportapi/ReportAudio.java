package dev.gaboron.echo.reportapi;

import java.util.Map;

/** Duration-weighted track measurements. All coverage denominators are total listening milliseconds. */
public record ReportAudio(long listeningMs, long measuredMs, Metric bpm, Metric integratedLUFS,
                          Metric samplePeakDbFS, Metric crestFactorDb, Metric onsetsPerSecond,
                          Map<String, Long> musicalKeyMs) {
    public record Metric(long coveredMs, Double mean) {
        public Metric {
            if (coveredMs < 0 || (coveredMs == 0) != (mean == null) || mean != null && !Double.isFinite(mean)) {
                throw new IllegalArgumentException("Invalid audio metric");
            }
        }
    }

    public ReportAudio {
        musicalKeyMs = Map.copyOf(musicalKeyMs);
        if (measuredMs < 0 || measuredMs > listeningMs) throw new IllegalArgumentException("Invalid coverage");
        for (var metric : new Metric[]{bpm, integratedLUFS, samplePeakDbFS, crestFactorDb, onsetsPerSecond}) {
            if (metric.coveredMs() > measuredMs) throw new IllegalArgumentException("Invalid metric coverage");
        }
        long remaining = measuredMs;
        for (long duration : musicalKeyMs.values()) {
            if (duration <= 0 || duration > remaining) throw new IllegalArgumentException("Invalid key duration");
            remaining -= duration;
        }
    }

    public long musicalKeyCoveredMs() {
        return musicalKeyMs.values().stream().mapToLong(Long::longValue).sum();
    }

    public static ReportAudio empty(long listeningMs) {
        var missing = new Metric(0, null);
        return new ReportAudio(listeningMs, 0, missing, missing, missing, missing, missing, Map.of());
    }
}
