package dev.gaboron.echo.february;

import dev.gaboron.echo.reportapi.ReportDamage;
import dev.gaboron.echo.reportapi.ReportEvent;
import dev.gaboron.echo.reportapi.ReportInput;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.Assert.*;

public class FebruaryReportTest implements ReportInput {
    public String id() { return "2027-02"; }
    public LocalDate start() { return LocalDate.of(2027, 2, 1); }
    public LocalDate end() { return start().plusMonths(1); }
    public ZoneId calendarZone() { return ZoneId.of("Asia/Shanghai"); }

    public void readEvents(Consumer<ReportEvent> events, Consumer<ReportDamage> damage) {
        var midnight = start().plusDays(5).atStartOfDay(calendarZone()).toInstant().toEpochMilli();
        var march = end().atStartOfDay(calendarZone()).toInstant().toEpochMilli();
        listen(events, "eve", midnight - 2000, 5000);
        listen(events, "skipped", midnight, 0);
        listen(events, "first", midnight + 5000, 3000);
        listen(events, "late", march - 1000, 9000);
    }

    private void listen(Consumer<ReportEvent> sink, String id, long at, long duration) {
        sink.accept(new ReportEvent(at, 0, "Asia/Shanghai", 28800, id, 1, "track.snapshot", "test",
            null, id, null, Map.of("title", id, "performingArtists",
                id.equals("eve") ? "甲\n乙\n甲" : "甲"), null, null));
        sink.accept(new ReportEvent(at, 0, "Asia/Shanghai", 28800, id, 2, "play.open", "test",
            id, id, null, Map.of(), null, null));
        var interval = new ReportEvent(at + duration, 0, "Asia/Shanghai", 28800, id, 3, "play.interval",
            "test", id, id, null, Map.of("elapsedMs", Long.toString(duration)), at, null);
        sink.accept(interval);
        sink.accept(interval);
    }

    @Test public void firstRequiresANewStartAndListeningAfterLocalMidnight() throws Exception {
        var report = new FebruaryReport();
        var bytes = report.calculate(this);
        var in = new DataInputStream(new ByteArrayInputStream(bytes));
        assertEquals(2, in.readInt());
        for (int day = 1; day <= 28; day++) {
            long expected = switch (day) {
                case 5 -> 2000;
                case 6 -> 6000;
                case 28 -> 1000;
                default -> 0;
            };
            assertEquals(expected, in.readLong());
        }
        assertTrue(in.readBoolean());
        assertEquals("first", in.readUTF());
        assertEquals("甲", in.readUTF());
        assertEquals("2 月 6 日   00:00", in.readUTF());
        assertTrue(in.readBoolean());
        assertEquals("eve", in.readUTF());
        assertEquals("甲、乙", in.readUTF());
        assertEquals("5 秒", in.readUTF());
        for (int hour = 0; hour < 24; hour++) {
            assertEquals(hour == 0 ? 6000 : hour == 23 ? 3000 : 0, in.readLong());
        }
        assertEquals(3, in.readInt());
        assertEquals(2, in.readInt());
        assertEquals("甲", in.readUTF());
        assertEquals(9000, in.readLong());
        assertEquals(3, in.readInt());
        assertEquals("乙", in.readUTF());
        assertEquals(5000, in.readLong());
        assertEquals(1, in.readInt());
        assertEquals(1, in.readInt());
        assertEquals(2, in.readInt());
        assertEquals(8, report.pages(bytes).size());
    }
}
