package dev.gaboron.echo;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.regex.Pattern;

/** Reads only an already selected local audio file's header and approved tags using SPW's tag reader. */
final class AudioFileFacts {
    private static final String SOURCE = "spw.file_header_tags";
    private static final Pattern LOCAL_FILE = Pattern.compile("[A-Za-z]:[\\\\/].+");
    private static final Pattern SMALL_LABEL = Pattern.compile("[\\p{L}0-9().+ #/_-]{1,90}");
    private static final Pattern IDS = Pattern.compile("[0-9A-Fa-f;, /-]{8,256}");
    private static final Map<String, String> TAGS = Map.ofEntries(
            Map.entry("LANGUAGE", "languageTag"), Map.entry("YEAR", "releaseDateTag"),
            Map.entry("ORIGINALRELEASEDATE", "originalReleaseDateTag"), Map.entry("BPM", "bpmTag"),
            Map.entry("KEY", "musicalKeyTag"), Map.entry("ISRC", "isrc"),
            Map.entry("MUSICBRAINZ_TRACK_ID", "musicbrainzRecordingId"),
            Map.entry("MUSICBRAINZ_RELEASE_TRACK_ID", "musicbrainzReleaseTrackId"),
            Map.entry("MUSICBRAINZ_RELEASEID", "musicbrainzReleaseId"),
            Map.entry("MUSICBRAINZ_ARTISTID", "musicbrainzArtistIds"),
            Map.entry("MUSICBRAINZ_RELEASEARTISTID", "musicbrainzReleaseArtistIds"),
            Map.entry("MUSICBRAINZ_WORK_ID", "musicbrainzWorkId"));

    private final ClassLoader loader;
    private final LinkedHashMap<FileStamp, HostObservation> recent = new LinkedHashMap<>(64, 0.75f, true);
    private Reader reader;
    private boolean unsupported;

    private record FileStamp(String resource, String fingerprint, long size, long modified) {}

    AudioFileFacts(ClassLoader loader) {
        this.loader = loader;
    }

    HostObservation read(String resource, String path) {
        try {
            var file = localPath(path);
            if (file == null) return status(resource, "non_local_or_unavailable");
            var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile()) return status(resource, "non_regular_file");
            var stamp = new FileStamp(resource, Track.fingerprint(path), attributes.size(), attributes.lastModifiedTime().toMillis());
            var cached = recent.get(stamp);
            if (cached != null) return cached;
            if (unsupported) return status(resource, "reader_unavailable");
            if (reader == null) {
                try {
                    reader = new Reader(new QuietTagReader(loader));
                } catch (ReflectiveOperationException | LinkageError failure) {
                    unsupported = true;
                    return status(resource, "reader_unavailable");
                }
            }
            var fields = reader.inspect(file.toFile());
            var result = HostObservation.snapshot("track.audio_file", SOURCE, resource, fields);
            recent.put(stamp, result);
            if (recent.size() > 256) recent.pollFirstEntry();
            return result;
        } catch (IOException | ReflectiveOperationException | RuntimeException | LinkageError failure) {
            return status(resource, "read_failed");
        }
    }

    private static Path localPath(String value) {
        if (value == null) return null;
        if (LOCAL_FILE.matcher(value).matches()) return Path.of(value);
        if (!value.regionMatches(true, 0, "file:", 0, 5)) return null;
        var uri = URI.create(value);
        if (uri.isOpaque() || uri.getAuthority() != null) return null;
        var path = Path.of(uri);
        return LOCAL_FILE.matcher(path.toString()).matches() ? path : null;
    }

    private static HostObservation status(String resource, String status) {
        return HostObservation.snapshot("track.audio_file", SOURCE, resource, Map.of("status", status));
    }

    private static final class Reader {
        private final Method readFile;
        private final Method audioHeader;
        private final Method tag;
        private final Method first;
        private final Map<String, Method> header = new LinkedHashMap<>();
        private final Map<String, Object> keys = new LinkedHashMap<>();

        Reader(ClassLoader loader) throws ReflectiveOperationException {
            readFile = loader.loadClass("org.jaudiotagger.audio.AudioFileIO").getMethod("read", File.class);
            var file = loader.loadClass("org.jaudiotagger.audio.AudioFile");
            audioHeader = file.getMethod("getAudioHeader");
            tag = file.getMethod("getTag");
            var headerType = loader.loadClass("org.jaudiotagger.audio.AudioHeader");
            header.put("containerLabel", headerType.getMethod("getFormat"));
            header.put("encodingLabel", headerType.getMethod("getEncodingType"));
            header.put("sampleRateHz", headerType.getMethod("getSampleRateAsNumber"));
            header.put("bitrateHeader", headerType.getMethod("getBitRateAsNumber"));
            header.put("bitsPerSample", headerType.getMethod("getBitsPerSample"));
            header.put("channelsLabel", headerType.getMethod("getChannels"));
            var fieldKey = loader.loadClass("org.jaudiotagger.tag.FieldKey");
            first = loader.loadClass("org.jaudiotagger.tag.Tag").getMethod("getFirst", fieldKey);
            for (var entry : TAGS.entrySet()) {
                try {
                    keys.put(entry.getValue(), fieldKey.getField(entry.getKey()).get(null));
                } catch (NoSuchFieldException ignored) {
                    // Older bundled readers expose a smaller set of tag keys.
                }
            }
        }

        Map<String, String> inspect(File path) throws ReflectiveOperationException {
            var record = readFile.invoke(null, path);
            var head = audioHeader.invoke(record);
            var tags = tag.invoke(record);
            var fields = new LinkedHashMap<String, String>();
            fields.put("status", head == null && tags == null ? "empty" : "observed");
            fields.put("tagStatus", tags == null ? "absent" : "present");
            if (head != null) {
                for (var item : header.entrySet()) {
                    var value = optional(item.getValue(), head);
                    if (value instanceof Number number && number.longValue() > 0) fields.put(item.getKey(), number.toString());
                    if (value instanceof String label && SMALL_LABEL.matcher(label.strip()).matches()) {
                        fields.put(item.getKey(), label.strip());
                    }
                }
            }
            if (tags != null) {
                for (var item : keys.entrySet()) {
                    var value = optional(first, tags, item.getValue());
                    if (value instanceof String text && allowedTag(item.getKey(), text.strip())) {
                        fields.put(item.getKey(), text.strip());
                    }
                }
            }
            return fields;
        }

        private static Object optional(Method method, Object object, Object... args) {
            try {
                return method.invoke(object, args);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError missing) {
                return null;
            }
        }
    }

    static boolean allowedTag(String key, String value) {
        if (value.isBlank()) return false;
        if (key.startsWith("musicbrainz")) return IDS.matcher(value).matches();
        return switch (key) {
            case "languageTag" -> value.matches("[A-Za-z]{2,8}([-_,; ][A-Za-z0-9]{2,8}){0,5}");
            case "releaseDateTag", "originalReleaseDateTag" -> value.matches("[0-9]{4}([-./][0-9]{1,2}){0,2}");
            case "bpmTag" -> value.matches("[0-9]{1,3}([.,][0-9]{1,3})?");
            case "musicalKeyTag" -> value.matches("(?i)([A-G][#b♯♭]?( ?(m|min|maj|minor|major))?|([1-9]|1[0-2])[AB])");
            case "isrc" -> value.matches("(?i)[A-Z]{2}-?[A-Z0-9]{3}-?[0-9]{2}-?[0-9]{5}");
            default -> false;
        };
    }
}
