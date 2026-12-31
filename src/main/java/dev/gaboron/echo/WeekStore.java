package dev.gaboron.echo;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.function.Consumer;
import java.util.zip.CRC32C;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

import static java.nio.file.StandardOpenOption.*;

/** Append-only database. Each compressed frame is independently readable and recoverable. */
final class WeekStore {
    static final int BATCH_SIZE = 128;
    static final int FORMAT = 1;
    private static final long MAGIC = 0x4543484f7fa01db3L;
    private static final int HEADER_SIZE = Long.BYTES + 3 * Integer.BYTES;
    private static final int MAX_FRAME = 8 * 1024 * 1024;
    private static final int MAX_INFLATED = 16 * 1024 * 1024;
    private static final int MAX_TEXT = 1024 * 1024;
    private static final String SUFFIX = ".echo";
    private static final String HISTORY = "history";
    private static final String LEGACY = "legacy";
    private static final System.Logger LOG = System.getLogger(WeekStore.class.getName());
    // The preset dictionary is part of format 1. Each append batch can decompress without earlier files.
    private static final byte[] DICTIONARY = dictionary();

    private static byte[] dictionary() {
        try (var input = WeekStore.class.getResourceAsStream("echo-v1-dictionary.txt")) {
            if (input == null) throw new IOException("Missing Echo format 1 dictionary");
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n")
                    .replace(" ", "\0").replace("\n", "\0").getBytes(StandardCharsets.UTF_8);
        } catch (IOException missing) {
            throw new UncheckedIOException(missing);
        }
    }

    final Path root;
    final ZoneId calendarZone;

    WeekStore(Path root) throws IOException {
        this(root, null);
    }

    WeekStore(Path root, ZoneId fallback) throws IOException {
        this.root = root.toAbsolutePath().normalize();
        var config = this.root.resolve("calendar-zone");
        calendarZone = Files.exists(config) ? ZoneId.of(Files.readString(config).strip()) : fallback;
        if (calendarZone == null) throw new IOException("Missing Echo calendar-zone in " + this.root);
    }

    void initialize() throws IOException {
        var config = root.resolve("calendar-zone");
        if (!Files.exists(config)) Files.writeString(config, calendarZone.getId(), CREATE_NEW);
        if (!ZoneId.of(Files.readString(config).strip()).equals(calendarZone)) {
            throw new IOException("Echo calendar-zone changed while opening " + root);
        }
        migrateWeeklyFiles();
    }

    private void migrateWeeklyFiles() throws IOException {
        var history = storageDirectory(root.resolve(HISTORY));
        for (var old : weeklyFiles(root)) {
            var target = history.resolve(old.getFileName());
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                target = storageDirectory(history.resolve(LEGACY)).resolve(old.getFileName());
            }
            try {
                Files.move(old, target);
            } catch (IOException failure) {
                LOG.log(System.Logger.Level.WARNING, "Could not move Echo week file " + old, failure);
            }
        }
    }

    private static Path storageDirectory(Path directory) throws IOException {
        Files.createDirectories(directory);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Echo history directory must be a local directory: " + directory);
        }
        return directory;
    }

    WriterLease lock() throws IOException {
        Files.createDirectories(root);
        var channel = FileChannel.open(root.resolve("writer.lock"), CREATE, WRITE);
        FileLock lock = null;
        try {
            lock = channel.tryLock();
            if (lock != null) return new WriterLease(channel, lock);
        } catch (OverlappingFileLockException ignored) {
            // A second writer in the same JVM is also prohibited.
        } finally {
            if (lock == null) channel.close();
        }
        throw new IOException("Echo data is already being written: " + root);
    }

    record WriterLease(FileChannel channel, FileLock lock) implements AutoCloseable {
        @Override public void close() throws IOException {
            try (channel; lock) {}
        }
    }

    LocalDate week(long utc) {
        return Instant.ofEpochMilli(utc).atZone(calendarZone).toLocalDate()
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    Path file(LocalDate monday) {
        if (monday.getDayOfWeek() != DayOfWeek.MONDAY) throw new IllegalArgumentException("Expected a Monday");
        return root.resolve(HISTORY).resolve(monday + SUFFIX);
    }

    List<Path> files() throws IOException {
        var history = root.resolve(HISTORY);
        var all = new ArrayList<Path>();
        all.addAll(weeklyFiles(history.resolve(LEGACY)));
        all.addAll(weeklyFiles(root));
        all.addAll(weeklyFiles(history));
        all.sort(Comparator.comparing(Path::getFileName));
        return List.copyOf(all);
    }

    private static List<Path> weeklyFiles(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return List.of();
        try (var paths = Files.list(directory)) {
            return paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .filter(path -> path.getFileName().toString().matches("\\d{4}-\\d{2}-\\d{2}\\.echo"))
                    .sorted().toList();
        }
    }

    static Path snapshotFile(Path root, String name) {
        if (name.contains("/")) return root.resolve(name);
        var preserved = root.resolve(HISTORY).resolve(LEGACY).resolve(name);
        if (Files.isRegularFile(preserved, LinkOption.NOFOLLOW_LINKS)) return preserved;
        var flat = root.resolve(name);
        return Files.isRegularFile(flat, LinkOption.NOFOLLOW_LINKS) ? flat : root.resolve(HISTORY).resolve(name);
    }

    void append(List<EchoEvent> events) throws IOException {
        var weeks = new LinkedHashMap<LocalDate, List<EchoEvent>>();
        for (var event : events) {
            weeks.computeIfAbsent(week(event.time().utc()), key -> new ArrayList<>()).add(event);
        }
        for (var group : weeks.entrySet()) {
            var output = file(group.getKey());
            var legacy = root.resolve(output.getFileName());
            if (!Files.exists(output) && Files.isRegularFile(legacy, LinkOption.NOFOLLOW_LINKS)) output = legacy;
            storageDirectory(output.getParent());
            try (var out = FileChannel.open(output, CREATE, WRITE, APPEND)) {
                var batch = group.getValue();
                for (int i = 0; i < batch.size(); i += BATCH_SIZE) {
                    writeFrame(out, batch.subList(i, Math.min(i + BATCH_SIZE, batch.size())));
                }
                out.force(true);
            }
        }
    }

    private static void writeFrame(FileChannel out, List<EchoEvent> batch) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var compressor = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        compressor.setDictionary(DICTIONARY);
        int inflated;
        // Batch small field writes before crossing into the native compressor.
        var deflated = new DeflaterOutputStream(bytes, compressor);
        try (var data = new DataOutputStream(new BufferedOutputStream(deflated, batch.size() == 1 ? 1024 : 8192))) {
            data.writeInt(batch.size());
            for (var event : batch) {
                encode(data, event);
                if (data.size() >= MAX_INFLATED) break;
            }
            inflated = data.size();
        } finally {
            compressor.end();
        }
        byte[] compressed = bytes.toByteArray();
        if (compressed.length > MAX_FRAME || inflated >= MAX_INFLATED) {
            if (batch.size() == 1) throw new IOException("Echo record exceeds maximum frame size");
            int mid = batch.size() / 2;
            writeFrame(out, batch.subList(0, mid));
            writeFrame(out, batch.subList(mid, batch.size()));
            return;
        }
        var header = ByteBuffer.allocate(HEADER_SIZE)
                .putLong(MAGIC).putInt(FORMAT).putInt(compressed.length).putInt(checksum(compressed)).flip();
        writeFully(out, header);
        writeFully(out, ByteBuffer.wrap(compressed));
    }

    private static void writeFully(FileChannel out, ByteBuffer data) throws IOException {
        while (data.hasRemaining()) out.write(data);
    }

    record Damage(Path file, long offset, String reason) {}

    record CommittedFile(Path path, long size) {}

    List<CommittedFile> committedFiles() throws IOException {
        var snapshot = new ArrayList<CommittedFile>();
        for (var path : files()) snapshot.add(new CommittedFile(path, Files.size(path)));
        return List.copyOf(snapshot);
    }

    static void read(Path file, Consumer<EchoEvent> events, Consumer<Damage> damage) throws IOException {
        read(file, 0, Long.MAX_VALUE, events, damage);
    }

    private static void read(Path file, long start, long limit, Consumer<EchoEvent> events,
                             Consumer<Damage> damage) throws IOException {
        try (var in = new RandomAccessFile(file.toFile(), "r")) {
            long lengthAtOpen = in.length();
            if (limit != Long.MAX_VALUE && lengthAtOpen < limit) throw new EOFException("Echo history was truncated: " + file);
            long size = Math.min(limit, lengthAtOpen);
            var header = ByteBuffer.allocate(HEADER_SIZE);
            var text = new TextReader();
            while (start < size) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Echo history read interrupted");
                in.seek(start);
                header.clear();
                if (size - start >= HEADER_SIZE) in.readFully(header.array());
                if (size - start < HEADER_SIZE || header.getLong() != MAGIC) {
                    damage.accept(new Damage(file, start, "unrecognized_or_incomplete_header"));
                    start = findFrame(in, start + 1, size);
                    continue;
                }
                int version = header.getInt();
                if (version != FORMAT) throw new IOException("Unsupported Echo format " + version + " in " + file);
                int length = header.getInt();
                int crc = header.getInt();
                if (length <= 0 || length > MAX_FRAME || length > size - start - HEADER_SIZE) {
                    damage.accept(new Damage(file, start, "invalid_or_incomplete_frame_length"));
                    start = findFrame(in, start + 1, size);
                    continue;
                }
                byte[] compressed = new byte[length];
                in.readFully(compressed);
                try {
                    if (checksum(compressed) != crc) throw new IOException("checksum_mismatch");
                    decode(compressed, text).forEach(events);
                    start += HEADER_SIZE + length;
                } catch (IOException invalid) {
                    damage.accept(new Damage(file, start, invalid.getMessage()));
                    start = findFrame(in, start + 1, size);
                }
            }
        }
    }

    static void read(CommittedFile file, Consumer<EchoEvent> events, Consumer<Damage> damage) throws IOException {
        read(file, 0, events, damage);
    }

    static void read(CommittedFile file, long offset, Consumer<EchoEvent> events, Consumer<Damage> damage) throws IOException {
        read(file.path(), offset, file.size(), events, damage);
    }

    private static long findFrame(RandomAccessFile in, long start, long end) throws IOException {
        in.seek(start);
        byte[] block = new byte[8192];
        long signature = 0;
        while (start < end) {
            int count = in.read(block, 0, (int) Math.min(block.length, end - start));
            if (count < 0) return end;
            for (int i = 0; i < count; i++) {
                signature = (signature << 8) | (block[i] & 0xffL);
                if (signature == MAGIC) return start + i - 7;
            }
            start += count;
        }
        return end;
    }

    private static int checksum(byte[] bytes) {
        var crc = new CRC32C();
        crc.update(bytes);
        return (int) crc.getValue();
    }

    private static void encode(DataOutputStream out, EchoEvent event) throws IOException {
        var moment = event.time();
        out.writeLong(moment.utc());
        out.writeLong(moment.nanos());
        string(out, moment.zone());
        out.writeInt(moment.offset());
        string(out, event.session());
        out.writeLong(event.sequence());
        string(out, event.type());
        string(out, event.source());
        string(out, event.play());
        string(out, event.resource());
        string(out, event.related());
        string(out, event.importBatch());
        out.writeBoolean(event.intervalStart() != null);
        if (event.intervalStart() != null) out.writeLong(event.intervalStart());
        if (event.data().size() > 128) throw new IOException("too_many_record_fields");
        out.writeInt(event.data().size());
        for (var field : event.data().entrySet()) {
            string(out, field.getKey());
            string(out, field.getValue());
        }
    }

    private static List<EchoEvent> decode(byte[] compressed, TextReader text) throws IOException {
        var decompressor = new Inflater(true);
        decompressor.setDictionary(DICTIONARY);
        // The JVM raw inflater may read one byte past the end of the DEFLATE stream.
        var input = new SequenceInputStream(new ByteArrayInputStream(compressed), new ByteArrayInputStream(new byte[1]));
        var bounded = new InflatedFrame(new InflaterInputStream(input, decompressor));
        try (var in = new DataInputStream(new BufferedInputStream(bounded))) {
            int count = in.readInt();
            if (count < 1 || count > BATCH_SIZE) throw new IOException("invalid_record_count");
            var batch = new ArrayList<EchoEvent>(count);
            for (int i = 0; i < count; i++) {
                var time = new Moment(in.readLong(), in.readLong(), text.required(in), in.readInt());
                String session = text.required(in);
                long seq = in.readLong();
                String type = text.required(in);
                String source = text.required(in);
                String play = text.read(in);
                String resource = text.read(in);
                String related = text.read(in);
                String imported = text.read(in);
                Long from = in.readBoolean() ? in.readLong() : null;
                int size = in.readInt();
                if (size < 0 || size > 128) throw new IOException("invalid_record_field_count");
                var data = new LinkedHashMap<String, String>();
                for (int j = 0; j < size; j++) {
                    String key = text.required(in);
                    if (data.put(key, text.required(in)) != null) throw new IOException("duplicate_record_field");
                }
                batch.add(new EchoEvent(time, session, seq, type, source, play, resource, related, data, from, imported));
            }
            if (in.read() != -1) throw new IOException("unexpected_record_data");
            return batch;
        } finally {
            decompressor.end();
        }
    }

    private static void string(DataOutputStream out, String value) throws IOException {
        if (value == null) {
            out.writeInt(-1);
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_TEXT) throw new IOException("record_field_too_large");
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    // Reuse storage for common UTF-8 fields across frames without retaining oversized values.
    private static final class TextReader {
        private final byte[] buffer = new byte[1024];

        String required(DataInputStream in) throws IOException {
            String value = read(in);
            if (value == null) throw new IOException("missing_required_record_field");
            return value;
        }

        String read(DataInputStream in) throws IOException {
            int length = in.readInt();
            if (length == -1) return null;
            if (length < 0 || length > MAX_TEXT) throw new IOException("invalid_record_field_length");
            byte[] bytes = length <= buffer.length ? buffer : new byte[length];
            if (in.readNBytes(bytes, 0, length) != length) throw new EOFException("incomplete_record_field");
            return new String(bytes, 0, length, StandardCharsets.UTF_8);
        }
    }

    private static final class InflatedFrame extends FilterInputStream {
        private int remaining = MAX_INFLATED;

        InflatedFrame(InputStream source) {
            super(source);
        }

        @Override public int read() throws IOException {
            checkLimit();
            int value = super.read();
            if (value >= 0) remaining--;
            return value;
        }

        @Override public int read(byte[] bytes, int start, int count) throws IOException {
            checkLimit();
            int read = super.read(bytes, start, Math.min(remaining, count));
            if (read > 0) remaining -= read;
            return read;
        }

        private void checkLimit() throws IOException {
            if (remaining == 0) throw new IOException("inflated_frame_too_large");
        }
    }
}
