package org.sqlite;

import java.io.IOException;
import java.util.List;
import java.util.Properties;

/** Closes the version resource that SQLite JDBC 3.53.1.0 leaves open across plugin updates. */
public final class SQLiteJDBCLoader$VersionHolder {
    private static final String VERSION = readVersion();

    private SQLiteJDBCLoader$VersionHolder() {}

    // Entry point called by the unmodified SQLiteJDBCLoader in this version of the driver.
    static String access$000() {
        return VERSION;
    }

    private static String readVersion() {
        for (var filename : List.of("pom.properties", "VERSION")) {
            var resource = SQLiteJDBCLoader$VersionHolder.class.getResource("/META-INF/maven/org.xerial/sqlite-jdbc/" + filename);
            if (resource == null) continue;
            try {
                var connection = resource.openConnection();
                connection.setUseCaches(false);
                var properties = new Properties();
                try (var input = connection.getInputStream()) {
                    properties.load(input);
                }
                var version = properties.getProperty("version");
                if (version != null) return version.trim().replaceAll("[^0-9.]", "");
            } catch (IOException failure) {
                System.getLogger(SQLiteJDBCLoader$VersionHolder.class.getName()).log(System.Logger.Level.DEBUG,
                        "Could not read the SQLite JDBC version", failure);
            }
        }
        return "unknown";
    }
}
