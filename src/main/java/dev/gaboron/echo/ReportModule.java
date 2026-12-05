package dev.gaboron.echo;

import dev.gaboron.echo.reportapi.ReportProgram;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ServiceLoader;
import java.util.jar.Attributes;
import java.util.jar.JarFile;

/** Keeps one verified edition's classes and resources available for offline Compose rendering. */
record ReportModule<T>(URLClassLoader loader, ServiceLoader.Provider<T> provider) implements AutoCloseable {
    static ReportModule<ReportProgram> open(Path file) throws IOException {
        return open(file, ReportProgram.class);
    }

    static <T> ReportModule<T> open(Path file, Class<T> service) throws IOException {
        try (var jar = new JarFile(file.toFile())) {
            var manifest = jar.getManifest();
            if ((manifest != null && manifest.getMainAttributes().containsKey(Attributes.Name.CLASS_PATH))
                    || jar.getJarEntry("META-INF/INDEX.LIST") != null) {
                throw new IOException("Echo report JAR must be self-contained");
            }
        }
        var loader = new URLClassLoader(new URL[]{file.toUri().toURL()}, service.getClassLoader());
        boolean success = false;
        try {
            var providers = ServiceLoader.load(service, loader).stream()
                    .filter(provider -> provider.type().getClassLoader() == loader).toList();
            if (providers.size() != 1) throw new IOException("Echo report JAR must register one " + service.getSimpleName());
            var module = new ReportModule<>(loader, providers.getFirst());
            success = true;
            return module;
        } finally {
            if (!success) loader.close();
        }
    }

    @Override public void close() throws IOException {
        loader.close();
    }
}
