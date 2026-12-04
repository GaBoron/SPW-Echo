package dev.gaboron.echo;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

record Track(String id, String location, Map<String, String> fields) {
    String resource() {
        if (!id.isEmpty()) return "spw:" + id;
        return location.isEmpty() ? null : "local:" + location;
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
