package dev.gaboron.echo;

/** Identifies one immutable set of resources published for an edition. */
public record ReportRelease(String id, String version, String sha256) {
    public ReportRelease {
        if (!id.matches("[0-9]{4}(-(0[1-9]|1[0-2]))?")
                || !version.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,31}")
                || !sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid report resource identity");
        }
    }

    String bundleName() {
        return "releases/" + (id.length() == 4 ? "year" : "month") + "/" + id + "/" + version + ".zip";
    }
}
