package dev.gaboron.echo;

import java.awt.Desktop;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Offline maintenance and raw event export. Never opens a socket or loads the SPW runtime. */
public final class EchoCli {
    public static void main(String[] args) throws IOException {
        if (args.length == 0 || args[0].equals("--help")) {
            System.out.println("""
                    Echo [--data DIRECTORY] COMMAND
                      query FROM TO        UTC instants, half-open range, NDJSON on stdout
                      export FROM TO FILE  Write NDJSON to a new file
                      backup DIRECTORY    Copy readable history to a new Echo directory
                      import DIRECTORY    Merge Echo history by stable event ID (collector closed)
                      delete-week MONDAY  Move that ISO-date week file to Trash (collector closed)
                      identity KIND SUBJECT TARGET  Append an identity relation (collector closed)
                      revoke-identity EVENT_ID      Revoke a recorded relation (collector closed)
                      pause | resume      Change live collection preference
                      path                Print the data directory
                    """);
            return;
        }
        Path directory = EchoPaths.defaultDirectory();
        if (args[0].equals("--data")) {
            if (args.length < 3) throw new IllegalArgumentException("Expected --data DIRECTORY COMMAND");
            directory = Path.of(args[1]);
            args = Arrays.copyOfRange(args, 2, args.length);
        }
        String command = args[0];
        int expected = switch (command) {
            case "query" -> 3;
            case "export", "identity" -> 4;
            case "backup", "import", "delete-week", "revoke-identity" -> 2;
            case "path", "pause", "resume" -> 1;
            default -> throw new IllegalArgumentException("Unknown Echo command: " + command);
        };
        if (args.length != expected) throw new IllegalArgumentException("Incorrect argument count. See --help.");
        switch (command) {
            case "path" -> System.out.println(directory);
            case "pause", "resume" -> {
                Files.createDirectories(directory);
                Files.writeString(directory.resolve("capture-paused"), command.equals("pause") ? "1" : "0");
                System.out.println(command.equals("pause") ? "Capture pause requested" : "Capture resume requested");
            }
            case "query", "export" -> {
                var history = new EchoHistory(new WeekStore(directory));
                var result = history.query(Instant.parse(args[1]), Instant.parse(args[2]));
                if (command.equals("query")) {
                    var stdout = new PrintWriter(System.out, false, StandardCharsets.UTF_8);
                    result.events().forEach(event -> stdout.println(json(event)));
                    stdout.flush();
                    if (stdout.checkError()) throw new IOException("Could not write query results");
                } else {
                    try (var out = Files.newBufferedWriter(Path.of(args[3]), StandardOpenOption.CREATE_NEW,
                            StandardOpenOption.WRITE)) {
                        for (var event : result.events()) {
                            out.write(json(event));
                            out.newLine();
                        }
                    }
                }
                reportDamage(result.damage());
            }
            case "backup" -> new EchoHistory(new WeekStore(directory)).backup(Path.of(args[1]));
            case "import" -> System.out.println(new EchoHistory(new WeekStore(directory, ZoneId.systemDefault()))
                    .merge(new WeekStore(Path.of(args[1]))));
            case "identity" -> System.out.println(new EchoHistory(new WeekStore(directory))
                    .linkIdentity(args[1], args[2], args[3]));
            case "revoke-identity" -> System.out.println(new EchoHistory(new WeekStore(directory))
                    .revokeIdentity(args[1]));
            case "delete-week" -> {
                var store = new WeekStore(directory);
                try (var lease = store.lock()) {
                    var name = store.file(LocalDate.parse(args[1])).getFileName();
                    var files = store.files().stream().filter(file -> file.getFileName().equals(name)).toList();
                    if (files.isEmpty()) throw new IOException("No week file: " + name);
                    if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.MOVE_TO_TRASH)) {
                        throw new IOException("Could not move Echo history to Trash: " + name);
                    }
                    for (var file : files) {
                        if (!Desktop.getDesktop().moveToTrash(file.toFile())) {
                            throw new IOException("Could not move Echo history to Trash: " + file);
                        }
                        System.out.println("Moved to Trash: " + file);
                    }
                }
            }
            default -> throw new AssertionError(command);
        }
    }

    private static void reportDamage(List<WeekStore.Damage> damage) throws IOException {
        for (var issue : damage) System.err.println(issue.file() + " @" + issue.offset() + " " + issue.reason());
        if (!damage.isEmpty()) throw new IOException("Echo returned readable records with incomplete history");
    }

    static String json(EchoEvent event) {
        var result = new LinkedHashMap<String, Object>();
        result.put("schema", WeekStore.FORMAT);
        result.put("id", event.id());
        result.put("type", event.type());
        result.put("utcMs", event.time().utc());
        result.put("monotonicNs", event.time().nanos());
        result.put("zone", event.time().zone());
        result.put("offsetSeconds", event.time().offset());
        result.put("session", event.session());
        result.put("sequence", event.sequence());
        result.put("source", event.source());
        result.put("play", event.play());
        result.put("resource", event.resource());
        result.put("related", event.related());
        result.put("intervalStartUtcMs", event.intervalStart());
        result.put("importBatch", event.importBatch());
        var out = new StringBuilder("{");
        result.forEach((key, value) -> {
            quote(out, key).append(':');
            if (value == null || value instanceof Number) out.append(value);
            else quote(out, value.toString());
            out.append(',');
        });
        out.append("\"data\":{");
        boolean first = true;
        for (var field : event.data().entrySet()) {
            if (!first) out.append(',');
            first = false;
            quote(quote(out, field.getKey()).append(':'), field.getValue());
        }
        return out.append("}}").toString();
    }

    private static StringBuilder quote(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (character == '"' || character == '\\') out.append('\\').append(character);
            else if (character < 32) out.append(String.format("\\u%04x", (int) character));
            else out.append(character);
        }
        return out.append('"');
    }
}
