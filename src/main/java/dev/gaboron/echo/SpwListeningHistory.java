package dev.gaboron.echo;

import org.sqlite.SQLiteConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads the host's Room database through a short-lived, read-only SQLite connection. */
final class SpwListeningHistory {
    private static final String LISTENS = """
            SELECT l.id, l.scopeId, l.syncId, l.startTime, l.duration, l.audioHash,
                   COALESCE(t.id, s.playbackTrackId, s.primaryTrackId, l.trackId) AS trackId, s.id AS syncTrack,
                   COALESCE(t.title, s.title) AS title, COALESCE(t.artist, s.artist) AS artist,
                   COALESCE(t.album, s.album) AS album, COALESCE(t.albumArtist, s.albumArtist) AS albumArtist,
                   (SELECT group_concat(a.artist, char(10)) FROM TrackArtist a
                    WHERE a.trackId = t.id AND a.isPerformingArtist = 1) AS performers
            FROM Listen l
            LEFT JOIN Track t ON t.id = l.trackId
            LEFT JOIN SyncTrack s ON s.scopeId = l.scopeId AND s.id = l.syncTrackId
            WHERE l.startTime >= ? AND l.startTime < ? AND l.duration > 0
            ORDER BY l.startTime, l.id
            """;

    record Row(String key, long start, long duration, String resource, Map<String, String> metadata) {}

    static Path windowsDatabase() {
        if (!System.getProperty("os.name", "").startsWith("Windows")) return null;
        var roaming = System.getenv("APPDATA");
        return roaming == null || roaming.isBlank() ? null
                : Path.of(roaming, "Salt Player for Windows", "spw.db");
    }

    static List<Row> read(Path database, long from, long until) throws SQLException {
        if (database == null || !Files.isRegularFile(database)) return null;
        var config = new SQLiteConfig();
        config.setReadOnly(true);
        config.setBusyTimeout(250);
        var source = new org.sqlite.JDBC();
        var rows = new ArrayList<Row>();
        try (var connection = source.connect("jdbc:sqlite:" + database.toUri() + "?mode=ro", config.toProperties());
             var query = connection.prepareStatement(LISTENS)) {
            query.setQueryTimeout(2);
            query.setLong(1, from);
            query.setLong(2, until);
            try (var result = query.executeQuery()) {
                while (result.next()) {
                    if (Thread.currentThread().isInterrupted()) throw new SQLException("Host history read interrupted");
                    String key = result.getString("syncId");
                    if (key == null || key.isBlank()) key = result.getString("id");
                    if (key == null || key.isBlank()) continue;
                    key = Track.fingerprint(result.getString("scopeId") + "\n" + key);
                    long start = result.getLong("startTime");
                    long duration = result.getLong("duration");
                    if (start < 0 || duration > Long.MAX_VALUE - start) continue;
                    String resource = Track.reference(result.getString("trackId"));
                    if (resource == null) {
                        var identity = result.getString("syncTrack");
                        if (identity == null) identity = result.getString("audioHash");
                        if (identity != null && !identity.isBlank()) resource = "spw-history:" + Track.fingerprint(identity);
                    }
                    var tags = new LinkedHashMap<String, String>();
                    put(tags, "title", result.getString("title"));
                    put(tags, "artistsRaw", result.getString("artist"));
                    put(tags, "album", result.getString("album"));
                    put(tags, "albumArtistsRaw", result.getString("albumArtist"));
                    put(tags, "performingArtists", result.getString("performers"));
                    rows.add(new Row(key, start, duration, resource, Map.copyOf(tags)));
                }
            }
        }
        return List.copyOf(rows);
    }

    private static void put(Map<String, String> tags, String key, String value) {
        if (value != null && !value.isBlank()) tags.put(key, value.substring(0, Math.min(1000, value.length())));
    }
}
