package dev.gaboron.echo;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

record Track(String id, String location, Map<String, String> fields) {
    private static final Pattern SAFE_HOST_ID = Pattern.compile("[A-Za-z0-9_.:-]{1,160}");
    String resource() {
        String nativeId = reference(id);
        if (nativeId != null) return nativeId;
        return location.isEmpty() ? null : "local:" + location;
    }

    static String reference(String id) {
        if (id == null || id.isEmpty()) return null;
        return SAFE_HOST_ID.matcher(id).matches() ? "spw:" + id : "spw-digest:" + fingerprint(id);
    }

    static String fingerprint(String value) {
        if (value.isEmpty()) return "";
        return fingerprint(value.getBytes(StandardCharsets.UTF_8));
    }

    static String fingerprint(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    Map<String, String> snapshot() {
        var snapshot = new LinkedHashMap<>(fields);
        if (!location.isEmpty()) snapshot.put("locationFingerprint", location);
        return snapshot;
    }
}
