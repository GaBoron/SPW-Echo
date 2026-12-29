package dev.gaboron.echo;

import dev.gaboron.echo.reportapi.ReportAudio;
import dev.gaboron.echo.reportapi.ReportDamage;
import dev.gaboron.echo.reportapi.ReportEvent;
import dev.gaboron.echo.reportapi.ReportInput;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Stores relative weekly paths and byte boundaries so delayed downloads can use the original history. */
record ReportHistory(List<Prefix> files) {
    private record Prefix(String name, long size) {
        Prefix {
            if (!name.matches("(?:history/(?:legacy/)?)?[0-9]{4}-[0-9]{2}-[0-9]{2}\\.echo") || size < 0) {
                throw new IllegalArgumentException("Invalid Echo report history prefix");
            }
        }
    }

    static ReportHistory capture(List<WeekStore.CommittedFile> files, Path root) {
        return new ReportHistory(files.stream()
                .map(file -> new Prefix(root.relativize(file.path()).toString().replace('\\', '/'), file.size())).toList());
    }

    static ReportHistory decode(String value) {
        if (value.isEmpty()) return new ReportHistory(List.of());
        return new ReportHistory(Arrays.stream(value.split(",", -1)).map(pair -> {
            var parts = pair.split(":", -1);
            if (parts.length != 2) throw new IllegalArgumentException("Invalid Echo report history");
            return new Prefix(parts[0], Long.parseLong(parts[1]));
        }).toList());
    }

    String encode() {
        return files.stream().map(file -> file.name() + ":" + file.size()).collect(Collectors.joining(","));
    }

    ReportInput input(ListeningReport report, Path root) {
        return new Input(report.id(), report.start(), report.end(), report.calendarZone(), root, files, report.audio());
    }

    ReportInput input(ReportEdition edition, ZoneId zone, Path root) {
        return new Input(edition.id(), edition.start(), edition.end(), zone, root, files, ReportAudio.empty(0));
    }

    static ReportEvent decoded(EchoEvent event) {
        var time = event.time();
        return new ReportEvent(time.utc(), time.nanos(), time.zone(), time.offset(), event.session(),
                event.sequence(), event.type(), event.source(), event.play(), event.resource(), event.related(),
                event.data(), event.intervalStart(), event.importBatch());
    }

    private record Input(String id, LocalDate start, LocalDate end, ZoneId calendarZone,
                         Path root, List<Prefix> files, ReportAudio audio) implements ReportInput {
        @Override public void readEvents(Consumer<ReportEvent> events, Consumer<ReportDamage> damage) throws IOException {
            for (var file : files) {
                var committed = new WeekStore.CommittedFile(WeekStore.snapshotFile(root, file.name()), file.size());
                WeekStore.read(committed, event -> events.accept(decoded(event)),
                        error -> damage.accept(new ReportDamage(file.name(), error.offset(), error.reason())));
            }
        }
    }
}
