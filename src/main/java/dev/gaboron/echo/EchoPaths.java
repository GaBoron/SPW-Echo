package dev.gaboron.echo;

import java.nio.file.Path;
import java.util.Locale;

final class EchoPaths {
    private EchoPaths() {}

    static Path defaultDirectory() {
        var home = Path.of(System.getProperty("user.home"));
        var os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        if (os.contains("windows")) return directory("LOCALAPPDATA", home.resolve("AppData/Local")).resolve("SPW Echo");
        if (os.contains("mac")) return home.resolve("Library/Application Support/SPW Echo");
        return directory("XDG_DATA_HOME", home.resolve(".local/share")).resolve("spw-echo");
    }

    private static Path directory(String variable, Path fallback) {
        String configured = System.getenv(variable);
        return configured == null || configured.isBlank() ? fallback : Path.of(configured);
    }
}
