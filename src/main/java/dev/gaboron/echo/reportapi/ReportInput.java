package dev.gaboron.echo.reportapi;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.function.Consumer;

/** The edition period and the history available when it settled. */
public interface ReportInput {
    String id();
    LocalDate start();
    LocalDate end();
    ZoneId calendarZone();

    /**
     * Reads all committed events in weekly file order, including events outside the edition period.
     * Both callbacks run synchronously. This method can be called more than once during calculation.
     */
    void readEvents(Consumer<ReportEvent> events, Consumer<ReportDamage> damage) throws IOException;
}
