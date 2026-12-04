package dev.gaboron.echo.sidebar;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Persists the revision read in the UI. Playback collection does not depend on this marker. */
final class PrivacyNotice {
    private final Path marker;

    PrivacyNotice(Path dataDirectory) {
        marker = dataDirectory.resolve("privacy-read");
    }

    static Policy policy() throws IOException {
        try (var resource = PrivacyNotice.class.getResourceAsStream("PRIVACY.md")) {
            if (resource == null) throw new IOException("Privacy terms are missing from the Echo package");
            return Policy.from(new String(resource.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    boolean wasRead(Policy policy) throws IOException {
        try {
            return Files.readString(marker).strip().equals(policy.revision());
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    void acknowledge(Policy policy) throws IOException {
        Files.createDirectories(marker.getParent());
        Files.writeString(marker, policy.revision() + "\n");
    }

    record Policy(String text, String revision) {
        static Policy from(String markdown) {
            String canonical = markdown.replace("\r\n", "\n").stripTrailing();
            try {
                var digest = MessageDigest.getInstance("SHA-256");
                return new Policy(canonical, HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8))));
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }
}
