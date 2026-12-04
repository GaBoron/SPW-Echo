package dev.gaboron.echo.reportapi;

/** A recoverable read error within a weekly history file. */
public record ReportDamage(String weekFile, long offset, String reason) {}
