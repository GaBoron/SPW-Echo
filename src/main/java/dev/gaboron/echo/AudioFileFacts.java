package dev.gaboron.echo;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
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
    private static final Map<String, List<String>> NEBULA_TAGS = new LinkedHashMap<>();
    static {
        NEBULA_TAGS.put("languageTag", List.of("LANGUAGE"));
        NEBULA_TAGS.put("releaseDateTag", List.of("YEAR", "DATE"));
        NEBULA_TAGS.put("originalReleaseDateTag", List.of("ORIGINALRELEASEDATE", "ORIGINALDATE"));
        NEBULA_TAGS.put("bpmTag", List.of("BPM", "TBPM"));
        NEBULA_TAGS.put("musicalKeyTag", List.of("KEY", "INITIALKEY", "TKEY"));
        NEBULA_TAGS.put("isrc", List.of("ISRC", "TSRC"));
        NEBULA_TAGS.put("musicbrainzRecordingId", List.of("MUSICBRAINZ_TRACKID", "MUSICBRAINZ_TRACK_ID"));
        NEBULA_TAGS.put("musicbrainzReleaseTrackId", List.of("MUSICBRAINZ_RELEASETRACKID", "MUSICBRAINZ_RELEASE_TRACK_ID"));
        NEBULA_TAGS.put("musicbrainzReleaseId", List.of("MUSICBRAINZ_ALBUMID", "MUSICBRAINZ_RELEASEID"));
        NEBULA_TAGS.put("musicbrainzArtistIds", List.of("MUSICBRAINZ_ARTISTID"));
        NEBULA_TAGS.put("musicbrainzReleaseArtistIds", List.of("MUSICBRAINZ_ALBUMARTISTID", "MUSICBRAINZ_RELEASEARTISTID"));
        NEBULA_TAGS.put("musicbrainzWorkId", List.of("MUSICBRAINZ_WORKID", "MUSICBRAINZ_WORK_ID"));
    }

    private final ClassLoader loader;
    private final LinkedHashMap<FileStamp, HostObservation> recent = new LinkedHashMap<>(64, 0.75f, true);
    private TagBackend reader;
    private boolean unsupported;

    private record FileStamp(String resource, String fingerprint, long size, long modified) {}
    @FunctionalInterface private interface TagBackend { Map<String, String> inspect(Path path) throws ReflectiveOperationException; }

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
                reader = createReader(loader);
                if (reader == null) {
                    unsupported = true;
                    return status(resource, "reader_unavailable");
                }
            }
            var fields = reader.inspect(file);
            var result = HostObservation.snapshot("track.audio_file", SOURCE, resource, fields);
            recent.put(stamp, result);
            if (recent.size() > 256) recent.pollFirstEntry();
            return result;
        } catch (IOException | ReflectiveOperationException | RuntimeException | LinkageError failure) {
            return status(resource, "read_failed");
        }
    }

    private static TagBackend createReader(ClassLoader loader) {
        try {
            return new NebulaReader(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // Fall back to the legacy bundled reader when Nebula is unavailable.
        }
        try {
            return new JAudioTaggerReader(new QuietTagReader(loader));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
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

    /** Reads headers and tags through SPW 1.21.0's bundled Nebula native reader. */
    private static final class NebulaReader implements TagBackend {
        private final Method readLibraryEntry;
        private final Method entryFields;
        private final Method entryAudio;
        private final Method sampleRate;
        private final Method bitsPerSample;
        private final Method bitrate;
        private final Field channels;
        private final Field codec;
        private final Object legacyEncoding;
        private final Method legacyDecode;

        NebulaReader(ClassLoader loader) throws ReflectiveOperationException {
            loader.loadClass("com.xuncorp.voxzen.tag.DesktopNebulaKt").getMethod("getDesktopNebula").invoke(null);
            readLibraryEntry = loader.loadClass("com.xuncorp.nebula.Nebula").getMethod("\u0529", String.class);
            var entryType = readLibraryEntry.getReturnType();
            entryFields = entryType.getMethod("\u037f");
            entryAudio = entryType.getMethod("\u0528");
            var audioType = entryAudio.getReturnType();
            sampleRate = audioType.getMethod("\u037f");
            bitsPerSample = audioType.getMethod("\u0528");
            bitrate = audioType.getMethod("\u052a");
            channels = audioType.getDeclaredField("\u0528");
            codec = audioType.getDeclaredField("\u052d");
            if (!channels.trySetAccessible() || !codec.trySetAccessible()) {
                throw new IllegalAccessException("Nebula AudioInfo fields");
            }
            Object decoder = null;
            Method decode = null;
            try {
                var legacyType = loader.loadClass("com.xuncorp.voxzen.tag.reader.LegacyTagEncoding");
                decoder = legacyType.getField("INSTANCE").get(null);
                decode = legacyType.getMethod("decode", Path.class, Map.class);
            } catch (ReflectiveOperationException ignored) {
                // Legacy charset decoding is optional.
            }
            legacyEncoding = decoder;
            legacyDecode = decode;
        }

        @Override public Map<String, String> inspect(Path path) throws ReflectiveOperationException {
            var entry = readLibraryEntry.invoke(null, path.toString());
            if (entry == null) return Map.of("status", "empty", "tagStatus", "absent");
            var audio = entryAudio.invoke(entry);
            var rawTags = (Map<?, ?>) entryFields.invoke(entry);
            var tags = decodeLegacy(path, rawTags);
            boolean hasTags = tags != null && !tags.isEmpty();
            var fields = new LinkedHashMap<String, String>();
            fields.put("status", audio == null && !hasTags ? "empty" : "observed");
            fields.put("tagStatus", hasTags ? "present" : "absent");
            if (audio != null) {
                putPositive(fields, "sampleRateHz", optional(sampleRate, audio));
                putPositive(fields, "bitrateHeader", optional(bitrate, audio));
                putPositive(fields, "bitsPerSample", optional(bitsPerSample, audio));
                var channelCount = optionalField(channels, audio);
                if (channelCount instanceof Number number && number.intValue() > 0) {
                    fields.put("channelsLabel", Integer.toString(number.intValue()));
                }
                var label = optionalField(codec, audio);
                if (label instanceof String text && SMALL_LABEL.matcher(text.strip()).matches()) {
                    fields.put("encodingLabel", text.strip());
                }
            }
            if (hasTags) {
                var normalized = new HashMap<String, List<?>>();
                for (var item : tags.entrySet()) {
                    if (item.getKey() instanceof String key && item.getValue() instanceof List<?> values && !values.isEmpty()) {
                        normalized.putIfAbsent(key.toUpperCase(Locale.ROOT), values);
                    }
                }
                for (var item : NEBULA_TAGS.entrySet()) {
                    var value = firstAllowed(item.getKey(), item.getValue(), normalized);
                    if (value != null) fields.put(item.getKey(), value);
                }
            }
            return fields;
        }

        private Map<?, ?> decodeLegacy(Path path, Map<?, ?> rawTags) {
            if (rawTags == null || rawTags.isEmpty() || legacyEncoding == null || legacyDecode == null) return rawTags;
            try {
                var decoded = legacyDecode.invoke(legacyEncoding, path, rawTags);
                return decoded instanceof Map<?, ?> map ? map : rawTags;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                return rawTags;
            }
        }

        private static String firstAllowed(String targetKey, List<String> candidates, Map<String, List<?>> normalized) {
            for (var candidate : candidates) {
                var values = normalized.get(candidate);
                if (values == null) continue;
                for (var value : values) {
                    if (value instanceof String text) {
                        var stripped = text.strip();
                        if (allowedTag(targetKey, stripped)) return stripped;
                    }
                }
            }
            return null;
        }

        private static void putPositive(Map<String, String> fields, String key, Object value) {
            if (value instanceof Number number && number.longValue() > 0) fields.put(key, number.toString());
        }

        private static Object optionalField(Field field, Object object) {
            try {
                return field.get(object);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError missing) {
                return null;
            }
        }
    }

    private static final class JAudioTaggerReader implements TagBackend {
        private final Method readFile;
        private final Method audioHeader;
        private final Method tag;
        private final Method first;
        private final Map<String, Method> header = new LinkedHashMap<>();
        private final Map<String, Object> keys = new LinkedHashMap<>();

        JAudioTaggerReader(ClassLoader loader) throws ReflectiveOperationException {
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

        @Override public Map<String, String> inspect(Path path) throws ReflectiveOperationException {
            var record = readFile.invoke(null, path.toFile());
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
    }

    private static Object optional(Method method, Object object, Object... args) {
        try {
            return method.invoke(object, args);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError missing) {
            return null;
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
