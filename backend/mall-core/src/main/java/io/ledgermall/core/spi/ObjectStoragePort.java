package io.ledgermall.core.spi;

import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * Pure async object storage abstraction (S3-compatible OSS/COS/MinIO or in-memory dev/test implementation).
 * Implementations must never force local temporary disk buffering.
 */
public interface ObjectStoragePort {

    record StoredObject(
            String objectKey,
            String contentType,
            long sizeBytes,
            String publicUrl,
            String providerName) {
        public StoredObject {
            Objects.requireNonNull(objectKey, "objectKey");
            Objects.requireNonNull(contentType, "contentType");
            Objects.requireNonNull(publicUrl, "publicUrl");
            Objects.requireNonNull(providerName, "providerName");
        }
    }

    record StoredObjectData(
            String objectKey,
            String contentType,
            Buffer data,
            String publicUrl) {
        public StoredObjectData {
            Objects.requireNonNull(objectKey, "objectKey");
            Objects.requireNonNull(contentType, "contentType");
            Objects.requireNonNull(data, "data");
            Objects.requireNonNull(publicUrl, "publicUrl");
        }
    }

    record PresignedUpload(
            String objectKey,
            String uploadUrl,
            String method,
            Map<String, String> headers,
            String publicUrl,
            String providerName,
            Instant expiresAt) {
        public PresignedUpload {
            Objects.requireNonNull(objectKey, "objectKey");
            Objects.requireNonNull(uploadUrl, "uploadUrl");
            Objects.requireNonNull(method, "method");
            headers = headers == null ? Map.of() : Map.copyOf(headers);
            Objects.requireNonNull(publicUrl, "publicUrl");
            Objects.requireNonNull(providerName, "providerName");
            Objects.requireNonNull(expiresAt, "expiresAt");
        }
    }

    String providerName();

    boolean isConfigured();

    Future<StoredObject> putObject(String objectKey, String contentType, Buffer data);

    Future<PresignedUpload> createPresignedUpload(String objectKey, String contentType, long maxSizeBytes, Duration ttl);

    Future<StoredObjectData> getObject(String objectKey);

    Future<Void> deleteObject(String objectKey);

    String resolvePublicUrl(String objectKey);
}
