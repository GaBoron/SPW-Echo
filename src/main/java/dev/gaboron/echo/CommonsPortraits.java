package dev.gaboron.echo;

import dev.gaboron.echo.reportapi.ReportArtwork;
import org.w3c.dom.Element;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Resolves identified musical credits to licensed Commons pictures. */
final class CommonsPortraits {
    private static final String UUID = "(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    private static final String QID = "Q[1-9][0-9]{0,14}";
    private static final int MAX_XML = 1024 * 1024;
    private static long nextMusicBrainz;

    ReportArtwork.Picture find(ReportArtwork.Artist credit) {
        try {
            var mbid = credit.musicBrainzId();
            if (!mbid.matches(UUID)) mbid = verifyRecordingCredit(credit);
            if (mbid == null) return null;
            var artist = child(musicBrainz("artist/" + mbid + "?inc=url-rels"), "artist");
            if (artist == null || !mbid.equalsIgnoreCase(artist.getAttribute("id"))) return null;
            var entity = wikidataId(artist);
            if (entity == null) return null;
            var title = commonsFile(xml("https://www.wikidata.org/w/api.php?action=wbgetclaims&property=P18&format=xml&entity=" + entity));
            return title == null ? null : picture(title);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception failure) {
            // Public catalogs and connectivity are optional. No partial match becomes a portrait.
            return null;
        }
    }

    private String verifyRecordingCredit(ReportArtwork.Artist credit) throws Exception {
        if (credit.recording().isBlank() || credit.recording().length() > 300 || credit.name().length() > 160) return null;
        var query = "recording:" + quoted(credit.recording()) + " AND artist:" + quoted(credit.name());
        return matchingArtist(musicBrainz("recording?limit=20&query=" + escaped(query)), credit);
    }

    static String matchingArtist(Element metadata, ReportArtwork.Artist credit) {
        var ids = new LinkedHashSet<String>();
        var list = child(metadata, "recording-list");
        if (list == null) return null;
        for (var recording : children(list, "recording")) {
            if (!same(text(recording, "title"), credit.recording())) continue;
            var artistCredit = child(recording, "artist-credit");
            if (artistCredit == null) continue;
            var names = children(artistCredit, "name-credit");
            if (names.size() != 1) continue;
            var artist = child(names.getFirst(), "artist");
            if (artist == null || !(same(text(artist, "name"), credit.name()) || same(text(names.getFirst(), "name"), credit.name()))) continue;
            var id = artist.getAttribute("id");
            if (id.matches(UUID)) ids.add(id);
        }
        return ids.size() == 1 ? ids.getFirst() : null;
    }

    private static String wikidataId(Element artist) {
        var ids = new LinkedHashSet<String>();
        var relations = artist.getElementsByTagName("relation");
        for (int i = 0; i < relations.getLength(); i++) {
            var relation = (Element) relations.item(i);
            if (!"wikidata".equals(relation.getAttribute("type"))) continue;
            var uri = URI.create(text(relation, "target"));
            if (!"www.wikidata.org".equals(uri.getHost()) || !uri.getPath().matches("/wiki/" + QID)) continue;
            ids.add(uri.getPath().substring(6));
        }
        return ids.size() == 1 ? ids.getFirst() : null;
    }

    private static String commonsFile(Element claims) {
        var nodes = claims.getElementsByTagName("claim");
        String normal = null;
        for (int i = 0; i < nodes.getLength(); i++) {
            var claim = (Element) nodes.item(i);
            var snak = child(claim, "mainsnak");
            var value = snak == null ? null : child(snak, "datavalue");
            if (value == null || "deprecated".equals(claim.getAttribute("rank"))) continue;
            var file = value.getAttribute("value");
            if (file.isBlank() || file.length() > 320 || !file.toLowerCase(Locale.ROOT).matches(".*\\.(jpe?g|png)")) continue;
            if ("preferred".equals(claim.getAttribute("rank"))) return file;
            if (normal == null) normal = file;
        }
        return normal;
    }

    private static ReportArtwork.Picture picture(String title) throws Exception {
        var root = xml("https://commons.wikimedia.org/w/api.php?action=query&prop=imageinfo&iiprop=url%7Cextmetadata"
                + "&iiurlwidth=360&iiextmetadatafilter=Artist%7CLicenseShortName%7CLicenseUrl&format=xml&titles=" + escaped("File:" + title));
        var images = root.getElementsByTagName("ii");
        if (images.getLength() != 1) return null;
        var image = (Element) images.item(0);
        var info = child(image, "extmetadata");
        if (info == null) return null;
        var license = property(info, "LicenseShortName");
        boolean publicDomain = "Public domain".equalsIgnoreCase(license) || license.startsWith("CC0");
        if (!publicDomain && !license.matches("CC BY(?:-SA)? [1-4]\\.[0-9](?: [A-Za-z ]+)?")) return null;
        var creator = property(info, "Artist").replaceAll("<[^>]*>", "").replaceAll("\\s+", " ").strip();
        var licenseUrl = property(info, "LicenseUrl");
        if (!publicDomain && (creator.isBlank() || !allowed(URI.create(licenseUrl), "creativecommons.org"))) return null;
        var source = URI.create(image.getAttribute("descriptionurl"));
        if (!allowed(source, "commons.wikimedia.org")) return null;
        var thumb = URI.create(image.getAttribute("thumburl"));
        if (!allowed(thumb, "upload.wikimedia.org", "thumb.wikimedia.org")) return null;
        var bytes = ReportPictures.thumbnail(ReportPictures.download(thumb, 3 * MAX_XML));
        return bytes == null ? null : new ReportArtwork.Picture(bytes, creator, license, licenseUrl, source.toString());
    }

    private static boolean allowed(URI uri, String... hosts) {
        return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null
                && uri.getPort() == -1 && List.of(hosts).contains(uri.getHost());
    }

    private static String property(Element metadata, String key) {
        var element = child(metadata, key);
        return element == null ? "" : element.getAttribute("value");
    }

    private static Element musicBrainz(String target) throws Exception {
        synchronized (CommonsPortraits.class) {
            var wait = nextMusicBrainz - System.nanoTime();
            if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait);
            nextMusicBrainz = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1100);
        }
        return xml("https://musicbrainz.org/ws/2/" + target);
    }

    private static Element xml(String url) throws Exception {
        return parse(ReportPictures.download(URI.create(url), MAX_XML));
    }

    static Element parse(byte[] bytes) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(bytes)).getDocumentElement();
    }

    private static String quoted(String value) { return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }
    private static String escaped(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }

    static boolean same(String first, String second) {
        return Normalizer.normalize(first, Normalizer.Form.NFKC).strip()
                .equalsIgnoreCase(Normalizer.normalize(second, Normalizer.Form.NFKC).strip());
    }

    private static String text(Element node, String name) {
        var element = child(node, name);
        return element == null ? "" : element.getTextContent();
    }

    private static Element child(Element parent, String name) {
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element item && item.getTagName().equals(name)) return item;
        }
        return null;
    }

    private static List<Element> children(Element parent, String name) {
        var found = new ArrayList<Element>();
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element item && item.getTagName().equals(name)) found.add(item);
        }
        return found;
    }
}
