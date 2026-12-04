package dev.gaboron.echo;

import java.io.IOException;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Accumulates progress from the append-only weekly frames already committed by the history writer. */
final class ReportProgress {
    private final Set<String> intervals = new HashSet<>();
    private final Map<Path, Long> offsets = new HashMap<>();
    private final ReportStatistics stats;

    ReportProgress(ReportEdition edition, ZoneId zone) {
        stats = new ReportStatistics(edition, zone);
    }

    boolean stillValid(List<WeekStore.CommittedFile> files) {
        long unchanged = files.stream()
                .filter(file -> offsets.containsKey(file.path()) && file.size() >= offsets.get(file.path()))
                .count();
        return unchanged == offsets.size();
    }

    CoverTier read(List<WeekStore.CommittedFile> files) throws IOException {
        for (var file : files) {
            long offset = offsets.getOrDefault(file.path(), 0L);
            if (offset == file.size()) continue;
            WeekStore.read(file, offset, event -> {
                if (event.type().equals("play.interval") && stats.coverTier() != CoverTier.DYNAMIC
                        && intervals.add(event.id())) {
                    stats.accept(event);
                }
            }, ignored -> {});
            if (stats.coverTier() == CoverTier.DYNAMIC) return CoverTier.DYNAMIC;
            offsets.put(file.path(), file.size());
        }
        return stats.coverTier();
    }
}
