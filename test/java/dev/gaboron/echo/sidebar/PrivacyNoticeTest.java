package dev.gaboron.echo.sidebar;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class PrivacyNoticeTest {
    @Test public void readingConfirmationIsLocalAndAppliesOnlyToTheDisplayedTerms() throws Exception {
        var base = Files.createDirectories(Path.of("build", "test-fixtures"));
        var folder = Files.createTempDirectory(base, "privacy-");
        var notice = new PrivacyNotice(folder);
        var current = PrivacyNotice.policy();

        assertFalse(notice.wasRead(current));
        assertFalse(Files.exists(folder.resolve("privacy-read")));

        notice.acknowledge(current);
        assertTrue(new PrivacyNotice(folder).wasRead(current));
        assertFalse(notice.wasRead(PrivacyNotice.Policy.from(current.text() + "\n新条款")));
        assertFalse(Files.exists(folder.resolve("capture-paused")));
    }

    @Test public void displayUsesTheBundledPolicyAndNormalizesLineEndings() throws Exception {
        var policy = PrivacyNotice.policy();
        assertEquals(PrivacyNotice.Policy.from(Files.readString(Path.of("PRIVACY.md"))), policy);
        assertEquals(policy.revision(), PrivacyNotice.Policy.from(policy.text().replace("\n", "\r\n")).revision());
    }
}
