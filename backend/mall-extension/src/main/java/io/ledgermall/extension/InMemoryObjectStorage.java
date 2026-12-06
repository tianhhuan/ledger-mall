package io.ledgermall.extension;

import io.ledgermall.core.spi.ObjectStoragePort;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure in-memory ObjectStoragePort implementation for offline dev/test/smoke without local temp disk writes.
 */
public final class InMemoryObjectStorage implements ObjectStoragePort {
    public static final String PROVIDER_NAME = "IN_MEMORY";

    private record Blob(String contentType, Buffer data, Instant createdAt) {}

    public record PresignedTicket(String token, String objectKey, String contentType, long maxSizeBytes,
                                  Instant expiresAt) {}

    private final ConcurrentHashMap<String, Blob> objects = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, PresignedTicket> tickets = new ConcurrentHashMap<>();

    @Override
    public String providerName() {
        return PROVIDER_NAME;
    }

    @Override
    public boolean isConfigured() {
        return true;
    }

    @Override
    public Future<StoredObject> putObject(String objectKey, String contentType, Buffer data) {
        String normKey = normalizeKey(objectKey);
        objects.put(normKey, new Blob(contentType, data.copy(), Instant.now()));
        return Future.succeededFuture(new StoredObject(
                normKey, contentType, data.length(), resolvePublicUrl(normKey), PROVIDER_NAME));
    }

    @Override
    public Future<PresignedUpload> createPresignedUpload(String objectKey, String contentType,
                                                         long maxSizeBytes, Duration ttl) {
        String normKey = normalizeKey(objectKey);
        String token = UUID.randomUUID().toString().replace("-", "");
        Instant expiresAt = Instant.now().plus(ttl == null ? Duration.ofMinutes(15) : ttl);
        tickets.put(token, new PresignedTicket(token, normKey, contentType, maxSizeBytes, expiresAt));
        return Future.succeededFuture(new PresignedUpload(
                normKey,
                "/api/v1/mall/media/presigned-upload/" + token,
                "PUT",
                Map.of("Content-Type", contentType),
                resolvePublicUrl(normKey),
                PROVIDER_NAME,
                expiresAt));
    }

    @Override
    public Future<StoredObjectData> getObject(String objectKey) {
        String normKey = normalizeKey(objectKey);
        Blob blob = objects.get(normKey);
        if (blob == null) {
            return Future.failedFuture(new IllegalStateException("Object not found (404): " + normKey));
        }
        return Future.succeededFuture(new StoredObjectData(
                normKey, blob.contentType(), blob.data().copy(), resolvePublicUrl(normKey)));
    }

    @Override
    public Future<Void> deleteObject(String objectKey) {
        objects.remove(normalizeKey(objectKey));
        return Future.succeededFuture();
    }

    @Override
    public String resolvePublicUrl(String objectKey) {
        return "/api/v1/mall/media/objects/" + normalizeKey(objectKey);
    }

    public PresignedTicket consumeTicket(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        PresignedTicket ticket = tickets.remove(token);
        if (ticket == null || Instant.now().isAfter(ticket.expiresAt())) {
            return null;
        }
        return ticket;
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
}
