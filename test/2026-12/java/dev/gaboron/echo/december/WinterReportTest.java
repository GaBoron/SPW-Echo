package dev.gaboron.echo.december;

import dev.gaboron.echo.reportapi.ReportDamage;
import dev.gaboron.echo.reportapi.ReportEvent;
import dev.gaboron.echo.reportapi.ReportInput;
import dev.gaboron.echo.reportapi.ReportArtwork;
import org.junit.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;

public class WinterReportTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Test public void splitsListeningAtLocalHourAndMonthBoundariesAndIgnoresDuplicates() {
        var overnight = event(3, "play.interval", "2026-12-02T00:02", "p1", "song-a", "2026-12-01T23:58",
                Map.of("sampleDeltasMs", "120000,120000,0;120000,120000,0"));
        var report = new WinterReport();
        var result = report.calculate(input(List.of(
                event(1, "track.snapshot", "2026-11-20T10:00", null, "song-a", null,
                        Map.of("title", "Song A", "artistsRaw", "Artist", "album", "Album")),
                event(2, "play.interval", "2026-12-01T00:03", "p0", "song-a", "2026-11-30T23:59",
                        Map.of("elapsedMs", "240000")),
                overnight, overnight,
                event(4, "play.interval", "2027-01-01T00:02", "p2", "song-a", "2026-12-31T23:59",
                        Map.of("elapsedMs", "180000")),
                event(5, "track.snapshot", "2027-01-02T10:00", null, "song-a", null, Map.of("title", "Later title"))
        )));
        var data = WinterListening.Companion.decode(result);
        assertEquals(480_000, data.getTotalMillis());
        assertEquals(Long.valueOf(300_000), data.getDays().get(0));
        assertEquals(Long.valueOf(120_000), data.getDays().get(1));
        assertEquals(Long.valueOf(60_000), data.getDays().get(30));
        assertEquals(Long.valueOf(300_000), data.getHours().get(0));
        assertEquals(Long.valueOf(180_000), data.getHours().get(23));
        assertEquals(new RankedSong("Song A", "Artist", 480_000, 3), data.getSongs().getFirst());
        assertEquals(new RankedArtist("Artist", 480_000), data.getArtists().getFirst());
        assertEquals(1, data.getAlbumCount());
        assertEquals(8, report.pages(result).size());
    }

    @Test public void keepsAllEightPagesForAnEmptyHistory() {
        var report = new WinterReport();
        var result = report.calculate(input(List.of()));
        var data = WinterListening.Companion.decode(result);
        assertEquals(0, data.getTotalMillis());
        assertEquals(31, data.getDays().size());
        assertEquals(24, data.getHours().size());
        assertEquals(8, report.pages(result).size());
    }

    @Test public void separatesCollaboratorsInRankingsAndPortraitLookups() {
        var result = new WinterReport().calculate(input(List.of(
                event(1, "track.snapshot", "2026-12-01T10:00", null, "duet", null,
                        Map.of("title", "Duet", "artistsRaw", "First/Second/First")),
                event(2, "track.snapshot", "2026-12-01T10:00", null, "solo", null,
                        Map.of("title", "Solo", "artistsRaw", "Second")),
                event(3, "track.snapshot", "2026-12-01T10:00", null, "band", null,
                        Map.of("title", "Song", "artistsRaw", "Earth, Wind & Fire")),
                event(4, "track.audio_file", "2026-12-01T10:00", null, "duet", null,
                        Map.of("musicbrainzArtistIds", "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")),
                event(5, "play.interval", "2026-12-01T11:03", "p1", "duet", "2026-12-01T11:00",
                        Map.of("elapsedMs", "180000")),
                event(6, "play.interval", "2026-12-01T11:05", "p2", "solo", "2026-12-01T11:03",
                        Map.of("elapsedMs", "120000")),
                event(7, "play.interval", "2026-12-01T11:06", "p3", "band", "2026-12-01T11:05",
                        Map.of("elapsedMs", "60000"))
        )));
        var data = WinterListening.Companion.decode(result);
        assertEquals(360_000, data.getTotalMillis());
        assertEquals(3, data.getArtistCount());
        assertEquals(List.of(new RankedArtist("Second", 300_000), new RankedArtist("First", 180_000),
                new RankedArtist("Earth, Wind & Fire", 60_000)), data.getArtists());
        assertEquals(new RankedSong("Duet", "First、Second", 180_000, 1), data.getSongs().getFirst());
        assertEquals(List.of(new ReportArtwork.Artist("Second", "Duet", ""), new ReportArtwork.Artist("First", "Duet", ""),
                new ReportArtwork.Artist("Earth, Wind & Fire", "Song", "")), data.getArtistKeys());
    }

    private static ReportInput input(List<ReportEvent> events) {
        return new ReportInput() {
            @Override public String id() { return "2026-12"; }
            @Override public LocalDate start() { return LocalDate.of(2026, 12, 1); }
            @Override public LocalDate end() { return start().plusMonths(1); }
            @Override public ZoneId calendarZone() { return ZONE; }
            @Override public void readEvents(Consumer<ReportEvent> read, Consumer<ReportDamage> damage) {
                events.forEach(read);
            }
        };
    }

    private static ReportEvent event(long index, String type, String time, String play, String track, String start,
                                     Map<String, String> fields) {
        return new ReportEvent(utc(time), index, ZONE.getId(), 28_800, "fixture", index, type, "echo", play, track,
                null, fields, start == null ? null : utc(start), null);
    }

    private static long utc(String text) {
        return LocalDateTime.parse(text).atZone(ZONE).toInstant().toEpochMilli();
    }
}
