package dev.gaboron.echo;

import dev.gaboron.echo.reportapi.ReportArtwork;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.*;
import java.util.Base64;
import java.util.Properties;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;

final class ReportPictures {
    private static final int MAX_INPUT = 16 * 1024 * 1024;
    private static final int MAX_THUMBNAIL = 512 * 1024;
    private static final System.Logger LOG = System.getLogger(ReportPictures.class.getName());

    private final Path root;
    private final Function<String, CompletionStage<byte[]>> covers;
    private final Supplier<String> portraitSource;
    private final CommonsPortraits portraits = new CommonsPortraits();
    private final NeteasePortraits mainland = new NeteasePortraits();

    ReportPictures(Path root, Function<String, CompletionStage<byte[]>> covers, Supplier<String> portraitSource) {
        this.root = root;
        this.covers = covers;
        this.portraitSource = portraitSource;
    }

    ReportArtwork forEdition(String period) {
        return forFolder(root.resolve("reports").resolve(period + ".artwork"));
    }

    ReportArtwork forPreview(String period) {
        var preview = EchoCache.directory(root, "preview-artwork", root.resolve("reports").resolve("preview-artwork"));
        return forFolder(preview.resolve(period + ".artwork"));
    }

    private ReportArtwork forFolder(Path folder) {
        return new ReportArtwork() {
            @Override public Picture trackCover(String resource) {
                if (resource == null || !resource.matches("spw:[A-Za-z0-9_.:-]{1,160}")) return null;
                return cached(folder, "track", resource, () -> localCover(resource.substring(4)));
            }

            @Override public Picture artistPortrait(Artist artist) {
                if (artist == null || artist.name().isBlank()) return null;
                var key = artist.musicBrainzId().isBlank() ? artist.name() + "\n" + artist.recording() : artist.musicBrainzId();
                return cached(folder, "artist", key, () -> {
                    var local = localPortrait(artist.musicBrainzId().isBlank() ? artist.name() : artist.musicBrainzId());
                    if (local != null) return local;
                    return switch (portraitSource.get()) {
                        case "netease" -> mainland.find(artist);
                        case "commons" -> portraits.find(artist);
                        default -> null;
                    };
                });
            }
        };
    }

    private ReportArtwork.Picture localPortrait(String stem) {
        if (stem == null || stem.length() > 160 || stem.isBlank() || stem.equals(".") || stem.equals("..")
                || stem.chars().anyMatch(c -> Character.isISOControl(c) || "/\\:*?\"<>|".indexOf(c) >= 0)) return null;
        var path = root.resolve("artist-portraits").resolve(stem + ".jpg");
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
        try (var in = Files.newInputStream(path)) {
            var image = thumbnail(ReportResources.readBounded(in, MAX_INPUT));
            return image == null ? null : new ReportArtwork.Picture(image, "", "", "", "");
        } catch (IOException | RuntimeException failure) {
            return null;
        }
    }

    private ReportArtwork.Picture localCover(String trackId) {
        try {
            var original = covers.apply(trackId).toCompletableFuture().get(3, TimeUnit.SECONDS);
            var image = thumbnail(original);
            return image == null ? null : new ReportArtwork.Picture(image, "", "", "", "");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        } catch (IOException | ExecutionException | TimeoutException | RuntimeException | LinkageError failure) {
            LOG.log(System.Logger.Level.DEBUG, "Could not load a local Echo report cover", failure);
        }
        return null;
    }

    private static ReportArtwork.Picture cached(Path folder, String kind, String key, Supplier<ReportArtwork.Picture> resolve) {
        var file = folder.resolve(kind + "-" + Track.fingerprint(key) + ".properties");
        try {
            if (Files.isRegularFile(file) && Files.size(file) <= 1024 * 1024) {
                var props = new Properties();
                try (var in = Files.newInputStream(file)) { props.load(in); }
                var bytes = Base64.getDecoder().decode(props.getProperty("thumbnail", ""));
                if (bytes.length > 0 && bytes.length <= MAX_THUMBNAIL) {
                    return new ReportArtwork.Picture(bytes, props.getProperty("creator", ""), props.getProperty("license", ""),
                            props.getProperty("licenseUrl", ""), props.getProperty("sourceUrl", ""));
                }
            }
        } catch (IOException | IllegalArgumentException failure) {
            LOG.log(System.Logger.Level.DEBUG, "Could not read a cached Echo report picture", failure);
        }
        var picture = resolve.get();
        if (picture == null) return null;
        try {
            Files.createDirectories(folder);
            var stage = file.resolveSibling(file.getFileName() + ".pending");
            var props = new Properties();
            props.setProperty("thumbnail", Base64.getEncoder().encodeToString(picture.bytes()));
            props.setProperty("creator", picture.creator());
            props.setProperty("license", picture.license());
            props.setProperty("licenseUrl", picture.licenseUrl());
            props.setProperty("sourceUrl", picture.sourceUrl());
            try (var out = Files.newOutputStream(stage)) { props.store(out, null); }
            Files.move(stage, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            if (!picture.sourceUrl().isBlank()) {
                var credit = file.resolveSibling(file.getFileName().toString().replace(".properties", ".txt"));
                Files.writeString(credit, String.join("\n", picture.creator(), picture.license(), picture.licenseUrl(),
                        picture.sourceUrl(), "在收藏中显示为缩图及裁切。", ""));
            }
        } catch (IOException failure) {
            LOG.log(System.Logger.Level.WARNING, "Could not keep an Echo report picture offline", failure);
        }
        return picture;
    }

    static byte[] thumbnail(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_INPUT) return null;
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (input == null) return null;
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return null;
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width < 1 || height < 1 || (long) width * height > 32_000_000) return null;
                var sample = reader.getDefaultReadParam();
                int factor = Math.max(1, Math.max(width, height) / 480);
                sample.setSourceSubsampling(factor, factor, 0, 0);
                var image = reader.read(0, sample);
                double scale = Math.min(1.0, 360.0 / Math.max(width, height));
                var result = new BufferedImage(Math.max(1, (int) (width * scale)),
                        Math.max(1, (int) (height * scale)), BufferedImage.TYPE_INT_RGB);
                var graphics = result.createGraphics();
                try {
                    graphics.setColor(Color.WHITE);
                    graphics.fillRect(0, 0, result.getWidth(), result.getHeight());
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    graphics.drawImage(image, 0, 0, result.getWidth(), result.getHeight(), null);
                } finally {
                    graphics.dispose();
                }
                var output = new ByteArrayOutputStream();
                return ImageIO.write(result, "jpg", output) && output.size() <= MAX_THUMBNAIL ? output.toByteArray() : null;
            } finally {
                reader.dispose();
            }
        }
    }

    static byte[] download(URI uri, int maximum) throws IOException {
        var connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("User-Agent", "SPW-Echo/0.1 (https://github.com/GaBoron/SPW-Echo/)");
        connection.setConnectTimeout(3500);
        connection.setReadTimeout(3500);
        try {
            if (connection.getResponseCode() != 200) throw new IOException("Unavailable artwork source");
            try (var stream = connection.getInputStream()) { return ReportResources.readBounded(stream, maximum); }
        } finally {
            connection.disconnect();
        }
    }
}
