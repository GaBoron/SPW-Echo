package dev.gaboron.echo;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.gaboron.echo.reportapi.ReportArtwork;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;

/** The mainland-oriented music catalog, queried only when selected in plugin settings. */
final class NeteasePortraits {
    private static final String CATALOG = "https://music.163.com";

    ReportArtwork.Picture find(ReportArtwork.Artist credit) {
        if (credit.name().isBlank() || credit.name().length() > 160) return null;
        try {
            long id = 0;
            if (!credit.recording().isBlank() && credit.recording().length() <= 300) {
                id = matchingRecording(search(credit.recording() + " " + credit.name(), 1), credit);
            }
            if (id < 0) return null;
            if (id == 0) id = matchingName(array(search(credit.name(), 100), "artists"), credit.name());
            if (id <= 0) return null;
            var profile = json(CATALOG + "/api/artist/" + id).getAsJsonObject("artist");
            if (profile == null || !CommonsPortraits.same(string(profile, "name"), credit.name()) || number(profile, "id") != id) return null;
            var url = URI.create(string(profile, "picUrl"));
            if (!"https".equals(url.getScheme()) || url.getHost() == null || url.getUserInfo() != null || url.getPort() != -1
                    || !url.getHost().matches("p[0-9]{1,3}\\.music\\.(126|163)\\.net") || url.getQuery() != null) return null;
            var picture = ReportPictures.thumbnail(ReportPictures.download(URI.create(url + "?param=360y360"), 3 * 1024 * 1024));
            return picture == null ? null : new ReportArtwork.Picture(picture, "网易云音乐艺人页", "", "", CATALOG + "/artist?id=" + id);
        } catch (IOException | RuntimeException failure) {
            return null;
        }
    }

    static long matchingName(JsonArray candidates, String name) {
        var ids = new LinkedHashSet<Long>();
        for (var candidate : candidates) {
            if (!candidate.isJsonObject()) continue;
            var artist = candidate.getAsJsonObject();
            var id = number(artist, "id");
            if (id > 0 && CommonsPortraits.same(string(artist, "name"), name)) ids.add(id);
        }
        return ids.isEmpty() ? 0 : ids.size() == 1 ? ids.getFirst() : -1;
    }

    private static long matchingRecording(JsonObject result, ReportArtwork.Artist credit) {
        var ids = new LinkedHashSet<Long>();
        for (var item : array(result, "songs")) {
            if (!item.isJsonObject()) continue;
            var song = item.getAsJsonObject();
            if (!CommonsPortraits.same(string(song, "name"), credit.recording())) continue;
            var match = matchingName(array(song, "artists"), credit.name());
            if (match < 0) return -1;
            if (match > 0) ids.add(match);
        }
        return ids.isEmpty() ? 0 : ids.size() == 1 ? ids.getFirst() : -1;
    }

    private static JsonObject search(String name, int type) throws IOException {
        var result = json(CATALOG + "/api/search/get?limit=20&type=" + type + "&s="
                + URLEncoder.encode(name, StandardCharsets.UTF_8)).getAsJsonObject("result");
        return result == null ? new JsonObject() : result;
    }

    private static JsonObject json(String url) throws IOException {
        return JsonParser.parseString(new String(ReportPictures.download(URI.create(url), 1024 * 1024), StandardCharsets.UTF_8))
                .getAsJsonObject();
    }

    private static JsonArray array(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value == null || !value.isJsonArray() ? new JsonArray() : value.getAsJsonArray();
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value == null || !value.isJsonPrimitive() ? "" : value.getAsString();
    }

    private static long number(JsonObject object, String key) {
        var value = object.get(key);
        return value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() ? 0 : value.getAsLong();
    }
}
