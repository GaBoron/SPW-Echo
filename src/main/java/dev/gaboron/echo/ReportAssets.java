package dev.gaboron.echo;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.zip.ZipFile;

/** Cover and compatibility metadata from a verified report bundle. */
public record ReportAssets(Path archive, String title, Motion motion, boolean hasCoverProgram, List<Page> pages,
                           boolean hasProgram) {
    private static final int MAX_IMAGE = 16 * 1024 * 1024;
    private static final String COVER = "cover.webp";
    private static final String SHEET = "motion.webp";
    static final String COVER_PROGRAM = "cover.jar";
    static final String PROGRAM = "program.jar";
    static final int MAX_PROGRAM = 32 * 1024 * 1024;

    public record Motion(int frames, int columns, int frameMillis) {}
    public record Page(String title, String text, String image) {}

    public boolean hasMotion() {
        return hasCoverProgram || motion != null;
    }

    boolean hasBody() {
        return hasProgram || pages.stream().anyMatch(page ->
                !page.title().isBlank() || !page.text().isBlank() || !page.image().isBlank());
    }

    static ReportAssets read(Path archive) throws IOException {
        try (var zip = new ZipFile(archive.toFile())) {
            var manifest = new Properties();
            var metadata = entry(zip, "edition.properties", 64 * 1024);
            try (var input = zip.getInputStream(metadata)) {
                manifest.load(new StringReader(new String(ReportResources.readBounded(input, 64 * 1024), StandardCharsets.UTF_8)));
            }
            if (!"1".equals(manifest.getProperty("schema"))) throw new IOException("Unsupported report bundle schema");
            entry(zip, COVER, MAX_IMAGE);
            boolean hasCoverProgram = zip.getEntry(COVER_PROGRAM) != null;
            if (hasCoverProgram) {
                entry(zip, COVER_PROGRAM, MAX_PROGRAM);
                if (manifest.containsKey("motion.frames")) {
                    throw new IOException("Report cover must use one motion source");
                }
            }
            Motion motion = null;
            if (manifest.containsKey("motion.frames")) {
                entry(zip, SHEET, MAX_IMAGE);
                int frames = number(manifest, "motion.frames", 0, 2, 64);
                int columns = number(manifest, "motion.columns", 0, 1, Math.min(frames, 8));
                int millis = number(manifest, "motion.frameMillis", 0, 50, 2000);
                motion = new Motion(frames, columns, millis);
            }
            boolean hasProgram = zip.getEntry(PROGRAM) != null;
            if (hasProgram) entry(zip, PROGRAM, MAX_PROGRAM);
            var pages = new ArrayList<Page>();
            int count = number(manifest, "pages.count", 0, 0, 32);
            for (int index = 1; index <= count; index++) {
                var prefix = "page." + index + ".";
                var image = manifest.getProperty(prefix + "image", "");
                if (!image.isBlank()) {
                    if (!image.matches("pages/[A-Za-z0-9_-]+\\.webp")) throw new IOException("Invalid report page image name");
                    entry(zip, image, MAX_IMAGE);
                }
                pages.add(new Page(manifest.getProperty(prefix + "title", ""), manifest.getProperty(prefix + "text", ""), image));
            }
            return new ReportAssets(archive, manifest.getProperty("cover.title", ""), motion, hasCoverProgram,
                    List.copyOf(pages), hasProgram);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Invalid report bundle manifest", failure);
        }
    }

    public byte[] cover() throws IOException {
        return image(COVER);
    }

    public byte[] motionSheet() throws IOException {
        return image(SHEET);
    }

    public byte[] image(String name) throws IOException {
        try (var zip = new ZipFile(archive.toFile())) {
            var entry = entry(zip, name, MAX_IMAGE);
            try (var input = zip.getInputStream(entry)) {
                return ReportResources.readBounded(input, MAX_IMAGE);
            }
        }
    }

    private static java.util.zip.ZipEntry entry(ZipFile zip, String name, int limit) throws IOException {
        var entry = zip.getEntry(name);
        if (entry == null || entry.isDirectory() || entry.getSize() < 1 || entry.getSize() > limit) {
            throw new IOException("Missing or oversized report resource " + name);
        }
        return entry;
    }

    private static int number(Properties data, String name, int fallback, int minimum, int maximum) throws IOException {
        int value = Integer.parseInt(data.getProperty(name, Integer.toString(fallback)));
        if (value < minimum || value > maximum) throw new IOException("Invalid report manifest field " + name);
        return value;
    }
}
