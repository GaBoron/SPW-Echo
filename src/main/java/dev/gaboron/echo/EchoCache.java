package dev.gaboron.echo;

import java.io.IOException;
import java.nio.file.*;

final class EchoCache {
    private static final System.Logger LOG = System.getLogger(EchoCache.class.getName());

    private EchoCache() {}

    static Path directory(Path root, String name, Path legacy) {
        var cache = root.resolve("cache");
        var destination = cache.resolve(name);
        if (!Files.isDirectory(legacy, LinkOption.NOFOLLOW_LINKS)) return destination;
        try {
            Files.createDirectories(cache);
            if (!Files.isDirectory(cache, LinkOption.NOFOLLOW_LINKS)) return destination;
            move(legacy, destination);
        } catch (IOException failure) {
            LOG.log(System.Logger.Level.WARNING, "Could not migrate the Echo cache at " + legacy, failure);
            if (!Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) return legacy;
        }
        return destination;
    }

    private static void move(Path source, Path destination) throws IOException {
        if (!Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            Files.move(source, destination);
        } else if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)
                && Files.isDirectory(destination, LinkOption.NOFOLLOW_LINKS)) {
            try (var children = Files.newDirectoryStream(source)) {
                for (var child : children) move(child, destination.resolve(child.getFileName()));
            }
        }
    }
}
