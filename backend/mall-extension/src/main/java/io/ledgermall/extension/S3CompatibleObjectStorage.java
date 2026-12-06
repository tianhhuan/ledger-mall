package io.ledgermall.extension;

import io.ledgermall.core.spi.ObjectStoragePort;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure async S3-compatible object storage adapter (OSS / COS / MinIO) using Vert.x WebClient and AWS SigV4.
 */
public final class S3CompatibleObjectStorage implements ObjectStoragePort {
    public static final String PROVIDER_NAME = "S3_COMPATIBLE";

    private static final DateTimeFormatter AMZ_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter AMZ_SHORT_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);
    private static final HexFormat HEX = HexFormat.of();

    public record S3Config(
            String endpoint,
            String bucket,
            String region,
            String accessKey,
            String secretKey,
            String publicBaseUrl,
            boolean pathStyle) {
        public boolean isConfigured() {
            return endpoint != null && !endpoint.isBlank()
                    && bucket != null && !bucket.isBlank()
                    && accessKey != null && !accessKey.isBlank()
                    && secretKey != null && !secretKey.isBlank();
        }
    }

    private final WebClient webClient;
    private final S3Config config;

    public S3CompatibleObjectStorage(Vertx vertx, S3Config config) {
        Objects.requireNonNull(vertx, "vertx");
        this.config = Objects.requireNonNull(config, "config");
        this.webClient = WebClient.create(vertx, new WebClientOptions()
                .setConnectTimeout(10_000)
                .setIdleTimeout(30));
    }

    @Override
    public String providerName() {
        return PROVIDER_NAME;
    }

    @Override
    public boolean isConfigured() {
        return config.isConfigured();
    }

    @Override
    public Future<StoredObject> putObject(String objectKey, String contentType, Buffer data) {
        String normKey = normalizeKey(objectKey);
        byte[] bytes = data.getBytes();
        String payloadHash = sha256Hex(bytes);
        TargetUri target = resolveTarget(normKey);
        Instant now = Instant.now();
        String amzDate = AMZ_DATE.format(now);
        String shortDate = AMZ_SHORT_DATE.format(now);

        Map<String, String> canonicalHeaders = new TreeMap<>();
        canonicalHeaders.put("content-type", contentType);
        canonicalHeaders.put("host", target.hostHeader());
        canonicalHeaders.put("x-amz-content-sha256", payloadHash);
        canonicalHeaders.put("x-amz-date", amzDate);

        String authHeader = signHeaders("PUT", target.canonicalPath(), "", canonicalHeaders, payloadHash,
                amzDate, shortDate);

        return webClient.putAbs(target.fullUrl())
                .putHeader("Host", target.hostHeader())
                .putHeader("Content-Type", contentType)
                .putHeader("x-amz-content-sha256", payloadHash)
                .putHeader("x-amz-date", amzDate)
                .putHeader("Authorization", authHeader)
                .sendBuffer(data)
                .compose(resp -> {
                    if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                        return Future.failedFuture(new IllegalStateException(
                                "S3 putObject failed with HTTP " + resp.statusCode() + ": " + resp.bodyAsString()));
                    }
                    return Future.succeededFuture(new StoredObject(
                            normKey, contentType, data.length(), resolvePublicUrl(normKey), PROVIDER_NAME));
                });
    }

    @Override
    public Future<PresignedUpload> createPresignedUpload(String objectKey, String contentType,
                                                         long maxSizeBytes, Duration ttl) {
        String normKey = normalizeKey(objectKey);
        TargetUri target = resolveTarget(normKey);
        Instant now = Instant.now();
        long expiresSec = Math.max(60L, Math.min(86_400L, ttl == null ? 900L : ttl.toSeconds()));
        Instant expiresAt = now.plusSeconds(expiresSec);
        String amzDate = AMZ_DATE.format(now);
        String shortDate = AMZ_SHORT_DATE.format(now);
        String region = effectiveRegion();
        String credential = config.accessKey() + "/" + shortDate + "/" + region + "/s3/aws4_request";

        Map<String, String> queryParams = new TreeMap<>();
        queryParams.put("X-Amz-Algorithm", "AWS4-HMAC-SHA256");
        queryParams.put("X-Amz-Credential", credential);
        queryParams.put("X-Amz-Date", amzDate);
        queryParams.put("X-Amz-Expires", Long.toString(expiresSec));
        queryParams.put("X-Amz-SignedHeaders", "host");

        String canonicalQuery = buildCanonicalQuery(queryParams);
        Map<String, String> headers = Map.of("host", target.hostHeader());
        String canonicalRequest = buildCanonicalRequest("PUT", target.canonicalPath(), canonicalQuery,
                headers, "UNSIGNED-PAYLOAD");
        String scope = shortDate + "/" + region + "/s3/aws4_request";
        String stringToSign = "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n"
                + sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8));
        String signature = HEX.formatHex(hmacSha256(signingKey(shortDate, region), stringToSign));

        String presignedUrl = target.fullUrl() + "?" + canonicalQuery + "&X-Amz-Signature=" + signature;
        return Future.succeededFuture(new PresignedUpload(
                normKey, presignedUrl, "PUT", Map.of("Content-Type", contentType),
                resolvePublicUrl(normKey), PROVIDER_NAME, expiresAt));
    }

    @Override
    public Future<StoredObjectData> getObject(String objectKey) {
        String normKey = normalizeKey(objectKey);
        TargetUri target = resolveTarget(normKey);
        Instant now = Instant.now();
        String amzDate = AMZ_DATE.format(now);
        String shortDate = AMZ_SHORT_DATE.format(now);
        String emptyHash = sha256Hex(new byte[0]);

        Map<String, String> canonicalHeaders = new TreeMap<>();
        canonicalHeaders.put("host", target.hostHeader());
        canonicalHeaders.put("x-amz-content-sha256", emptyHash);
        canonicalHeaders.put("x-amz-date", amzDate);
        String authHeader = signHeaders("GET", target.canonicalPath(), "", canonicalHeaders, emptyHash,
                amzDate, shortDate);

        return webClient.getAbs(target.fullUrl())
                .putHeader("Host", target.hostHeader())
                .putHeader("x-amz-content-sha256", emptyHash)
                .putHeader("x-amz-date", amzDate)
                .putHeader("Authorization", authHeader)
                .send()
                .compose(resp -> {
                    if (resp.statusCode() == 404) {
                        return Future.failedFuture(new IllegalStateException("Object not found (404): " + normKey));
                    }
                    if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                        return Future.failedFuture(new IllegalStateException(
                                "S3 getObject failed with HTTP " + resp.statusCode()));
                    }
                    String ct = resp.getHeader("Content-Type");
                    if (ct == null || ct.isBlank()) {
                        ct = "application/octet-stream";
                    }
                    Buffer body = resp.body() == null ? Buffer.buffer() : resp.body();
                    return Future.succeededFuture(new StoredObjectData(
                            normKey, ct, body, resolvePublicUrl(normKey)));
                });
    }

    @Override
    public Future<Void> deleteObject(String objectKey) {
        String normKey = normalizeKey(objectKey);
        TargetUri target = resolveTarget(normKey);
        Instant now = Instant.now();
        String amzDate = AMZ_DATE.format(now);
        String shortDate = AMZ_SHORT_DATE.format(now);
        String emptyHash = sha256Hex(new byte[0]);

        Map<String, String> canonicalHeaders = new TreeMap<>();
        canonicalHeaders.put("host", target.hostHeader());
        canonicalHeaders.put("x-amz-content-sha256", emptyHash);
        canonicalHeaders.put("x-amz-date", amzDate);
        String authHeader = signHeaders("DELETE", target.canonicalPath(), "", canonicalHeaders, emptyHash,
                amzDate, shortDate);

        return webClient.deleteAbs(target.fullUrl())
                .putHeader("Host", target.hostHeader())
                .putHeader("x-amz-content-sha256", emptyHash)
                .putHeader("x-amz-date", amzDate)
                .putHeader("Authorization", authHeader)
                .send()
                .compose(resp -> {
                    if (resp.statusCode() >= 400 && resp.statusCode() != 404) {
                        return Future.failedFuture(new IllegalStateException(
                                "S3 deleteObject failed with HTTP " + resp.statusCode()));
                    }
                    return Future.succeededFuture();
                });
    }

    @Override
    public String resolvePublicUrl(String objectKey) {
        String normKey = normalizeKey(objectKey);
        if (config.publicBaseUrl() != null && !config.publicBaseUrl().isBlank()) {
            String base = config.publicBaseUrl().strip();
            if (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            return base + "/" + normKey;
        }
        return resolveTarget(normKey).fullUrl();
    }

    private String signHeaders(String method, String canonicalPath, String canonicalQuery,
                               Map<String, String> canonicalHeaders, String payloadHash,
                               String amzDate, String shortDate) {
        String region = effectiveRegion();
        String signedHeaders = String.join(";", canonicalHeaders.keySet());
        String canonicalRequest = buildCanonicalRequest(method, canonicalPath, canonicalQuery,
                canonicalHeaders, payloadHash);
        String scope = shortDate + "/" + region + "/s3/aws4_request";
        String stringToSign = "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n"
                + sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8));
        String signature = HEX.formatHex(hmacSha256(signingKey(shortDate, region), stringToSign));
        return "AWS4-HMAC-SHA256 Credential=" + config.accessKey() + "/" + scope
                + ", SignedHeaders=" + signedHeaders
                + ", Signature=" + signature;
    }

    private static String buildCanonicalRequest(String method, String canonicalPath, String canonicalQuery,
                                                Map<String, String> canonicalHeaders, String payloadHash) {
        var headersBuilder = new StringBuilder();
        var signedBuilder = new StringBuilder();
        var sorted = new TreeMap<>(canonicalHeaders);
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            String k = entry.getKey().toLowerCase();
            if (signedBuilder.length() > 0) {
                signedBuilder.append(';');
            }
            signedBuilder.append(k);
            headersBuilder.append(k).append(':').append(entry.getValue().strip()).append('\n');
        }
        return method + "\n"
                + canonicalPath + "\n"
                + canonicalQuery + "\n"
                + headersBuilder + "\n"
                + signedBuilder + "\n"
                + payloadHash;
    }

    private static String buildCanonicalQuery(Map<String, String> params) {
        var sb = new StringBuilder();
        for (Map.Entry<String, String> entry : new TreeMap<>(params).entrySet()) {
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(urlEncode(entry.getKey())).append('=').append(urlEncode(entry.getValue()));
        }
        return sb.toString();
    }

    private byte[] signingKey(String shortDate, String region) {
        byte[] kDate = hmacSha256(("AWS4" + config.secretKey()).getBytes(StandardCharsets.UTF_8), shortDate);
        byte[] kRegion = hmacSha256(kDate, region);
        byte[] kService = hmacSha256(kRegion, "s3");
        return hmacSha256(kService, "aws4_request");
    }

    private static byte[] hmacSha256(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 failed", e);
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private TargetUri resolveTarget(String normKey) {
        URI uri = URI.create(config.endpoint().strip());
        String scheme = uri.getScheme();
        String host = uri.getHost();
        int port = uri.getPort();
        String basePath = uri.getRawPath() == null ? "" : uri.getRawPath();
        while (basePath.endsWith("/")) {
            basePath = basePath.substring(0, basePath.length() - 1);
        }
        String encodedKey = encodeKeyPath(normKey);
        if (config.pathStyle()) {
            String hostHeader = port > 0 ? host + ":" + port : host;
            String canonicalPath = basePath + "/" + urlEncode(config.bucket()) + "/" + encodedKey;
            String fullUrl = scheme + "://" + hostHeader + canonicalPath;
            return new TargetUri(hostHeader, canonicalPath, fullUrl);
        }
        String virtualHost = config.bucket() + "." + host;
        String hostHeader = port > 0 ? virtualHost + ":" + port : virtualHost;
        String canonicalPath = basePath + "/" + encodedKey;
        String fullUrl = scheme + "://" + hostHeader + canonicalPath;
        return new TargetUri(hostHeader, canonicalPath, fullUrl);
    }

    private String effectiveRegion() {
        return (config.region() == null || config.region().isBlank()) ? "us-east-1" : config.region().strip();
    }

    private static String encodeKeyPath(String key) {
        String[] parts = key.split("/");
        var sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('/');
            sb.append(urlEncode(parts[i]));
        }
        return sb.toString();
    }

    private static String urlEncode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~");
    }

    private static String normalizeKey(String key) {
        Objects.requireNonNull(key, "objectKey");
        String cleaned = key.strip();
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.isEmpty() || cleaned.contains("..")) {
            throw new IllegalArgumentException("Invalid objectKey: " + key);
        }
        return cleaned;
    }

    private record TargetUri(String hostHeader, String canonicalPath, String fullUrl) {}
}
