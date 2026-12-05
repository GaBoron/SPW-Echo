package dev.gaboron.echo.reportapi;

/** Local pictures available to a collected report. Resolution runs off the UI thread. */
public interface ReportArtwork {
    ReportArtwork NONE = new ReportArtwork() {
        @Override public Picture trackCover(String resource) { return null; }
        @Override public Picture artistPortrait(Artist artist) { return null; }
    };

    /** Resource identifier from a playback event, or null if the cover is unavailable. */
    Picture trackCover(String resource);

    /** A portrait for a verified musical credit, or null when there is no reliable match. */
    Picture artistPortrait(Artist artist);

    record Artist(String name, String recording, String musicBrainzId) {}

    /** A bounded local thumbnail. Public images carry their attribution and source page. */
    record Picture(byte[] bytes, String creator, String license, String licenseUrl, String sourceUrl) {}
}
