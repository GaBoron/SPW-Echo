package dev.gaboron.echo.annual;

import dev.gaboron.echo.reportapi.*;
import org.junit.Test;
import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import static org.junit.Assert.*;

public class AnnualReportTest implements ReportInput {
    private final List<ReportEvent> events = new ArrayList<>();
    private final AnnualReport report = new AnnualReport();

    public String id() { return "2026"; }
    public LocalDate start() { return LocalDate.of(2026, 1, 1); }
    public LocalDate end() { return start().plusYears(1); }
    public ZoneId calendarZone() { return ZoneId.of("Asia/Shanghai"); }
    public void readEvents(Consumer<ReportEvent> sink, Consumer<ReportDamage> damage) {
        events.forEach(sink);
    }

    private void listen(String key, String time, int seconds, boolean host) {
        long start = LocalDateTime.parse(time).atZone(calendarZone()).toInstant().toEpochMilli();
        long ms = seconds * 1000L;
        events.add(new ReportEvent(host ? start : start + ms, 0, calendarZone().getId(), 28800,
            "sample-" + events.size(), 1, host ? "listen.host_backfill" : "play.interval",
            "fixture", host ? null : key, "song", host ? key : null,
            Map.of("elapsedMs", Long.toString(ms), "title", "Home", "performingArtists", "A\nB"),
            host ? null : start, null));
    }

    private Sheet sheet(String name) {
        return report.decode(report.calculate(this)).stream()
            .filter(page -> page.getSection().equals(name)).findFirst().orElseThrow();
    }

    @Test public void clipsBothYearEdgesAndSplitsMidnight() {
        assertEquals(1, report.pages(report.calculate(this)).size());
        listen("prior", "2025-12-31T23:59:58", 5, false);
        listen("night", "2026-01-31T23:59:59", 5, false);
        events.add(events.getLast());
        listen("end", "2026-12-31T23:59:59", 8, false);
        listen("next", "2027-01-01T00:00:00", 8, true);
        assertEquals("9", sheet("Annual").getNumber());
        assertEquals(4_000, sheet("Months").getBars()[0]);
        assertEquals(7_000, sheet("Hours").getBars()[0]);
        assertEquals(2_000, sheet("Hours").getBars()[23]);
        assertEquals("4", sheet("Days").getNumber());
        assertEquals("3", sheet("Replay").getNumber());
    }

    @Test public void mergesHostRevisionsAndAvoidsCountingEchoTwice() {
        listen("echo", "2026-01-01T10:00:00", 10, false);
        listen("host", "2026-01-01T10:00:00", 20, true);
        listen("host", "2026-01-01T10:00:00", 30, true);
        listen("second", "2026-12-31T23:59:59", 15, true);
        assertEquals("45", sheet("Annual").getNumber());
        assertEquals("364", sheet("Reunion").getNumber());
        assertEquals("Home", sheet("Opening").getHeadline());
        assertEquals("2", sheet("Artists").getNumber());
        assertEquals("2", sheet("Replay").getNumber());
    }

    @Test public void artworkFollowsRankAndRetriesAnotherSongOnTheSameAlbum() {
        for (int i = 0; i < 2; i++) {
            long at = start().plusDays(i).atStartOfDay(calendarZone()).toInstant().toEpochMilli();
            events.add(new ReportEvent(at, 0, calendarZone().getId(), 28800,
                "host-" + i, 1, "listen.host", "fixture", null, "spw:" + i, "r" + i,
                Map.of("elapsedMs", i == 0 ? "20000" : "10000", "title", "Song " + i,
                    "performingArtists", "A", "album", "Record"), null, null));
        }
        var result = report.calculate(this);
        var covers = new ArrayList<String>();
        var artists = new ArrayList<ReportArtwork.Artist>();
        var artwork = new ReportArtwork() {
            public Picture trackCover(String resource) {
                covers.add(resource);
                return new Picture(new byte[]{1}, "", "", "", "");
            }
            public Picture artistPortrait(Artist artist) {
                artists.add(artist);
                return null;
            }
        };
        assertEquals(List.of("spw:0", "spw:1"), sheet("Albums").getArt().getFirst().getResources());
        report.prepareArtwork(result, artwork);
        assertEquals(List.of("spw:0", "spw:1"), covers);
        assertEquals(List.of(new ReportArtwork.Artist("A", "Song 0", "")), artists);
        assertEquals(report.pages(result).size(), report.pages(result, artwork).size());
    }
}
