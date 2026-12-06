package io.ledgermall.core.model;

import java.time.Instant;
import java.util.Objects;

public record MediaAsset(
        long id,
        String tenantId,
        String assetNo,
        MediaOwnerType ownerType,
        long ownerId,
        String objectKey,
        String fileName,
        String contentType,
        long sizeBytes,
        String url,
        String storageProvider,
        String status,
        Instant createdAt) {
    public MediaAsset {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(assetNo, "assetNo");
        Objects.requireNonNull(ownerType, "ownerType");
        Objects.requireNonNull(objectKey, "objectKey");
        Objects.requireNonNull(fileName, "fileName");
        Objects.requireNonNull(contentType, "contentType");
        Objects.requireNonNull(url, "url");
        Objects.requireNonNull(storageProvider, "storageProvider");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
