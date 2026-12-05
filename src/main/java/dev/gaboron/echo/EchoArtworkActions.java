package dev.gaboron.echo;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Files;

public final class EchoArtworkActions {
    private EchoArtworkActions() {}

    public static void openCreditsFolder() {
        if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) return;
        try {
            var folder = Files.createDirectories(EchoPaths.defaultDirectory().resolve("reports"));
            Desktop.getDesktop().open(folder.toFile());
        } catch (IOException | RuntimeException failure) {
            System.getLogger(EchoArtworkActions.class.getName()).log(System.Logger.Level.WARNING,
                    "Could not open Echo's report artwork directory", failure);
        }
    }
}
