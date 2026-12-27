package dev.gaboron.echo;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Predicate;

final class EchoHistory {
    private final WeekStore store;

    EchoHistory(WeekStore store) {
        this.store = store;
    }

    record Query(List<EchoEvent> events, List<WeekStore.Damage> damage) {}

    Query query(Instant from, Instant to) throws IOException {
        if (!from.isBefore(to)) throw new IllegalArgumentException("Expected FROM < TO");
        return scan(event -> {
            Instant end = Instant.ofEpochMilli(event.time().utc());
            if (!end.isBefore(from) && end.isBefore(to)) return true;
            if (event.intervalStart() == null) return false;
            Instant start = Instant.ofEpochMilli(event.intervalStart());
            return end.isAfter(from) && start.isBefore(to);
        });
    }

    private Query scan(Predicate<EchoEvent> include) throws IOException {
        var events = new LinkedHashMap<String, EchoEvent>();
        var damage = new ArrayList<WeekStore.Damage>();
        for (var path : store.files()) {
            WeekStore.read(path, event -> {
                if (include.test(event)) events.putIfAbsent(event.id(), event);
            }, damage::add);
        }
        var sorted = events.values().stream().sorted(Comparator.comparingLong((EchoEvent event) -> event.time().utc())
                .thenComparing(EchoEvent::session).thenComparingLong(EchoEvent::sequence)).toList();
        return new Query(sorted, List.copyOf(damage));
    }

    void backup(Path destination) throws IOException {
        // Creating the directory avoids merging an ongoing backup into unrelated data.
        var data = scan(event -> true);
        requireComplete(data);
        Files.createDirectory(destination);
        var backup = new WeekStore(destination, store.calendarZone);
        try (var lease = backup.lock()) {
            backup.initialize();
            backup.append(data.events());
        }
    }

    record ImportResult(String batchId, int imported, int duplicates) {}

    ImportResult merge(WeekStore origin) throws IOException {
        var incoming = new EchoHistory(origin).scan(event -> true);
        requireComplete(incoming);
        try (var lease = store.lock()) {
            store.initialize();
            var existing = scan(event -> true);
            requireComplete(existing);
            var ids = new HashSet<String>();
            existing.events().forEach(event -> ids.add(event.id()));
            String batch = UUID.randomUUID().toString();
            var additions = incoming.events().stream().filter(event -> ids.add(event.id()))
                    .map(event -> event.imported(batch)).toList();
            if (!additions.isEmpty()) {
                store.append(additions);
                appendMaintenance("storage.import", null, batch,
                        Map.of("records", Integer.toString(additions.size()), "duplicates",
                                Integer.toString(incoming.events().size() - additions.size())));
            }
            return new ImportResult(batch, additions.size(), incoming.events().size() - additions.size());
        }
    }

    String linkIdentity(String kind, String subject, String target) throws IOException {
        boolean valid = switch (kind) {
            case "same-resource" -> isResource(subject) && isResource(target);
            case "resource-recording" -> isResource(subject) && target.matches("recording:.+");
            case "recording-work" -> subject.matches("recording:.+") && target.matches("work:.+");
            default -> false;
        };
        if (!valid || subject.equals(target)) throw new IllegalArgumentException("Invalid Echo identity relation");
        try (var lease = store.lock()) {
            store.initialize();
            return appendMaintenance("identity.link", isResource(subject) ? subject : null, null,
                    Map.of("kind", kind, "subject", subject, "target", target));
        }
    }

    @FunctionalInterface
    interface TrashMover {
        boolean moveToTrash(Path file) throws IOException;
    }

    List<Path> deleteWeek(LocalDate monday) throws IOException {
        return deleteWeek(monday, file -> {
            if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.MOVE_TO_TRASH)) {
                throw new IOException("Could not move Echo history to Trash: " + file.getFileName());
            }
            return Desktop.getDesktop().moveToTrash(file.toFile());
        }, System.currentTimeMillis());
    }

    List<Path> deleteWeek(LocalDate monday, TrashMover trash, long deletedAtUtc) throws IOException {
        try (var lease = store.lock()) {
            var name = store.file(monday).getFileName();
            var files = store.files().stream().filter(file -> file.getFileName().equals(name)).toList();
            if (files.isEmpty()) throw new IOException("No week file: " + name);
            var moved = new ArrayList<Path>(files.size());
            try {
                for (var file : files) {
                    if (!trash.moveToTrash(file)) {
                        throw new IOException("Could not move Echo history to Trash: " + file);
                    }
                    moved.add(file);
                }
            } finally {
                if (!moved.isEmpty()) HostListeningCapture.recordDeletedWeek(store, monday, deletedAtUtc);
            }
            return List.copyOf(moved);
        }
    }

    String revokeIdentity(String eventId) throws IOException {
        try (var lease = store.lock()) {
            store.initialize();
            var found = scan(event -> event.id().equals(eventId) && event.type().equals("identity.link"));
            requireComplete(found);
            if (found.events().isEmpty()) throw new IllegalArgumentException("Unknown identity relation " + eventId);
            return appendMaintenance("identity.revoke", found.events().getFirst().resource(), eventId, Map.of());
        }
    }

    private static boolean isResource(String id) {
        return id.matches("(spw|spw-digest|local):.+");
    }

    private String appendMaintenance(String type, String resource, String related, Map<String, String> data) throws IOException {
        var record = new EchoEvent(Moment.now(), UUID.randomUUID().toString(), 1, type, "echo.maintenance", null,
                resource, related, data, null, null);
        store.append(List.of(record));
        return record.id();
    }

    private static void requireComplete(Query data) throws IOException {
        if (!data.damage().isEmpty()) throw new IOException("Echo history has damaged frames: " + data.damage());
    }
}
