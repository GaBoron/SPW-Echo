package dev.gaboron.echo.january;

import dev.gaboron.echo.reportapi.ReportArtwork;
import dev.gaboron.echo.reportapi.ReportDamage;
import dev.gaboron.echo.reportapi.ReportEvent;
import dev.gaboron.echo.reportapi.ReportInput;
import org.junit.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;

public class JanuaryReportTest {
    @Test public void earlyAndLateDeduplicateAndAlbumLookupsUseOnlyMatchingTracks() throws Exception {
        var feed = new Feed();
        feed.tag("a", "2026-12-06T00:00:00Z", "First", "A", "Same Album");
        feed.tag("b", "2026-12-06T00:00:01Z", "Other", "A", "Same Album");
        feed.tag("c", "2026-12-06T00:00:02Z", "Different", "B", "Same Album");
        feed.span("a", "carried", "2026-12-31T23:59:58Z", "2027-01-01T00:00:02Z", 4000);
        feed.open("a", "day1", "2027-01-01T00:17:00Z");
        feed.span("a", "day1", "2027-01-01T00:17:00Z", "2027-01-01T00:17:08Z", 8000);
        feed.span("c", "day3", "2027-01-03T00:00:00Z", "2027-01-03T00:00:30Z", 30000);
        feed.span("a", "day26", "2027-01-26T12:00:00Z", "2027-01-26T12:00:05Z", 5000);
        feed.span("b", "day31", "2027-01-31T23:59:58Z", "2027-02-01T00:00:02Z", 4000);
        var report = new JanuaryReport();
        var result = report.calculate(feed);
        var snapshot = JanuaryListening.Companion.decode(result);
        var data = snapshot.getData();
        assertEquals(3, data.getSongCount());
        assertEquals(Long.valueOf(10000), data.getDays().getFirst());
        assertEquals(Long.valueOf(2000), data.getDays().getLast());
        assertEquals("00:17", data.getFirst().getTime());
        assertEquals(8000L, data.getFirst().getMillis());
        assertEquals(1, data.getReturningCount());
        assertEquals(26, data.getReturning().getFirst().getLastDay());
        assertEquals(3, data.getAlbum().getDays());
        assertEquals("A", data.getAlbum().getCredit());
        assertEquals(List.of("a", "b"), snapshot.getAlbumResources());
        var asked = new ArrayList<String>();
        var art = new ReportArtwork() {
            @Override public Picture trackCover(String id) { asked.add(id); return null; }
            @Override public Picture artistPortrait(Artist artist) { throw new AssertionError(); }
        };
        report.prepareArtwork(result, art);
        assertEquals(List.of("a", "b"), asked);
        assertEquals(6, report.pages(result, art).size());
    }

    static class Feed implements ReportInput {
        final ArrayList<ReportEvent> events = new ArrayList<>();
        @Override public String id() { return "2027-01"; }
        @Override public LocalDate start() { return LocalDate.of(2027, 1, 1); }
        @Override public LocalDate end() { return LocalDate.of(2027, 2, 1); }
        @Override public ZoneId calendarZone() { return ZoneId.of("UTC"); }
        @Override public void readEvents(Consumer<ReportEvent> events, Consumer<ReportDamage> damage) {
            this.events.forEach(events);
        }
        void tag(String id, String ts, String title, String artist, String album) {
            add("track.snapshot", id, null, ts, null,
                Map.of("title",title,"album",album,"performingArtists",artist,"albumArtistsRaw",artist));
        }
        void open(String id, String play, String ts) { add("play.open",id,play,ts,null,Map.of()); }
        void span(String id, String play, String from, String to, long elapsed) {
            add("play.interval",id,play,to,Instant.parse(from).toEpochMilli(),Map.of("elapsedMs",Long.toString(elapsed)));
        }
        void add(String type, String id, String play, String ts, Long from, Map<String,String> data) {
            this.events.add(new ReportEvent(Instant.parse(ts).toEpochMilli(),0,"UTC",0,"fixture",
                this.events.size(),type,"fixture",play,id,null,data,from,null));
        }
    }
}
