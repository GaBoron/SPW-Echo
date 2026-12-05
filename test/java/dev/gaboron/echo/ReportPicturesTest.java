package dev.gaboron.echo;

import dev.gaboron.echo.reportapi.ReportArtwork;
import org.junit.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class ReportPicturesTest {
    @Test public void boundsLocalCoversAndReopensTheSameImageWithoutTheHost() throws Exception {
        var root = root();
        var original = image();
        var reads = new AtomicInteger();
        var first = new ReportPictures(root, id -> {
            assertEquals("track_1", id);
            reads.incrementAndGet();
            return CompletableFuture.completedFuture(original);
        }, () -> "local");
        assertNull(first.forEdition("2027-01").trackCover("local:path-digest"));
        var picture = first.forEdition("2027-01").trackCover("spw:track_1");
        assertNotNull(picture);
        assertEquals(1, reads.get());
        var decoded = ImageIO.read(new ByteArrayInputStream(picture.bytes()));
        assertEquals(360, decoded.getWidth());
        assertEquals(180, decoded.getHeight());
        var offline = new ReportPictures(root, id -> { throw new AssertionError("Host should not be queried"); }, () -> "local");
        assertArrayEquals(picture.bytes(), offline.forEdition("2027-01").trackCover("spw:track_1").bytes());
        assertNull(ReportPictures.thumbnail(new byte[]{1, 2, 3}));
    }

    @Test public void readsExplicitLocalPortraitsWithoutEnablingOnlineLookup() throws Exception {
        var root = root();
        var pictures = new ReportPictures(root, id -> CompletableFuture.completedFuture(null), () -> "local");
        var folder = Files.createDirectories(root.resolve("artist-portraits"));
        Files.write(folder.resolve("指定艺人.jpg"), image());
        var artwork = pictures.forEdition("2027-01");
        assertNotNull(artwork.artistPortrait(new ReportArtwork.Artist("指定艺人", "Song", "")));
        assertNull(artwork.artistPortrait(new ReportArtwork.Artist("../指定艺人", "Song", "")));
        assertNull(artwork.artistPortrait(new ReportArtwork.Artist("Other artist", "Song", "")));
    }

    @Test public void resolvesAnExactRecordingCreditButRejectsDuplicateArtistIdentities() throws Exception {
        String first = "c10777fc-cf9e-42e0-be17-e2c3e1d2600d";
        String other = "b10bbbfc-cf9e-42e0-be17-e2c3e1d2600d";
        var query = new ReportArtwork.Artist("The Artist", "Song", "");
        assertEquals(first, CommonsPortraits.matchingArtist(records(record("Song", first) + record("Other", other)), query));
        assertNull(CommonsPortraits.matchingArtist(records(record("Song", first) + record("Song", other)), query));
        var collaboration = record("Song", first).replace("</artist-credit>",
                "<name-credit><artist id=\"" + other + "\"><name>Collaborator</name></artist></name-credit></artist-credit>");
        assertEquals(first, CommonsPortraits.matchingArtist(records(collaboration), query));
        assertEquals(other, CommonsPortraits.matchingArtist(records(collaboration),
                new ReportArtwork.Artist("Collaborator", "Song", "")));
    }

    @Test public void mainlandCatalogRejectsSameNameAmbiguity() {
        var input = com.google.gson.JsonParser.parseString("""
                [{"id":6452,"name":"周杰伦"},{"id":3,"name":"周杰伦的歌"},
                 {"id":6452,"name":"周杰伦"},{"id":33,"name":"同名"},{"id":34,"name":"同名"}]
                """).getAsJsonArray();
        assertEquals(6452, NeteasePortraits.matchingName(input, "周杰伦"));
        assertEquals(-1, NeteasePortraits.matchingName(input, "同名"));
    }

    private static org.w3c.dom.Element records(String entries) throws Exception {
        return CommonsPortraits.parse(("<metadata><recording-list>" + entries + "</recording-list></metadata>")
                .getBytes(StandardCharsets.UTF_8));
    }

    private static String record(String title, String id) {
        return "<recording><title>" + title + "</title><artist-credit><name-credit><artist id=\"" + id
                + "\"><name>The Artist</name></artist></name-credit></artist-credit></recording>";
    }

    private static Path root() throws Exception {
        return Files.createTempDirectory(Files.createDirectories(Path.of("build", "test-fixtures")), "pictures-");
    }

    private static byte[] image() throws Exception {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(720, 360, BufferedImage.TYPE_INT_RGB), "png", output);
        return output.toByteArray();
    }
}
