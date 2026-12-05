package dev.gaboron.echo;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/** HTTP sources for publicly published report files. */
final class ReportDownloads {
    private static final URI RAW = URI.create("https://raw.githubusercontent.com/GaBoron/SPW-Echo/reports/");
    private static final URI CDN = URI.create("https://cdn.jsdelivr.net/gh/GaBoron/SPW-Echo@reports/");
    private static final URI CDN_FALLBACK = URI.create("https://fastly.jsdelivr.net/gh/GaBoron/SPW-Echo@reports/");
    private static final URI CONTENTS = URI.create("https://api.github.com/repos/GaBoron/SPW-Echo/contents/");
    private static final int SIGNATURE_BYTES = 64;
    private static final String PUBLISHER_KEY = "MCowBQYDK2VwAyEAtNxnlhP9WNfLUYwOrrOSPxqU/v3i5AmlpdG9ox9BJI8=";

    static List<ReportResources.Source> sources(String setting) {
        var sources = new ArrayList<ReportResources.Source>();
        var mirror = mirror(setting);
        if (mirror != null) sources.add((name, limit) -> download(mirror.resolve(name), limit, null));
        sources.add((name, limit) -> download(RAW.resolve(name), limit, null));
        sources.add(cdn(CDN));
        sources.add((name, limit) -> download(CONTENTS.resolve(name + "?ref=reports"), limit, "application/vnd.github.raw+json"));
        sources.add(cdn(CDN_FALLBACK));
        return sources;
    }

    private static ReportResources.Source cdn(URI base) {
        return (name, limit) -> {
            if (!"index.tsv".equals(name)) return download(base.resolve(name), limit, null);
            var signed = download(base.resolve("index.signed"), limit + SIGNATURE_BYTES, null);
            return verifyIndex(signed);
        };
    }

    static byte[] verifyIndex(byte[] signed) throws IOException {
        if (signed.length <= SIGNATURE_BYTES) throw new IOException("Echo CDN index has no signed catalog");
        try {
            var keySpec = new X509EncodedKeySpec(Base64.getDecoder().decode(PUBLISHER_KEY));
            var verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(keySpec));
            verifier.update(signed, SIGNATURE_BYTES, signed.length - SIGNATURE_BYTES);
            if (!verifier.verify(signed, 0, SIGNATURE_BYTES)) throw new IOException("Invalid Echo CDN index signature");
            return Arrays.copyOfRange(signed, SIGNATURE_BYTES, signed.length);
        } catch (GeneralSecurityException failure) {
            throw new IOException("Could not verify the Echo CDN index", failure);
        }
    }

    static URI mirror(String setting) {
        if (setting == null || setting.isBlank()) return null;
        try {
            var value = setting.strip();
            var uri = URI.create(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null) return null;
            return value.endsWith("/") ? uri : URI.create(value + "/");
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static byte[] download(URI url, int limit, String accept) throws IOException {
        var connection = (HttpURLConnection) url.toURL().openConnection();
        connection.setConnectTimeout(5_000);
        connection.setReadTimeout(8_000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("User-Agent", "SPW-Echo");
        if (accept != null) connection.setRequestProperty("Accept", accept);
        try {
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException(url.getHost() + " returned HTTP " + status);
            try (var input = connection.getInputStream()) {
                return ReportResources.readBounded(input, limit);
            }
        } finally {
            connection.disconnect();
        }
    }
}
