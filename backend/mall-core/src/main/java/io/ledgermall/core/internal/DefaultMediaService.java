package io.ledgermall.core.internal;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.MediaAsset;
import io.ledgermall.core.model.MediaOwnerType;
import io.ledgermall.core.service.MediaMagicValidator;
import io.ledgermall.core.service.MediaMagicValidator.DetectedImage;
import io.ledgermall.core.service.MediaService;
import io.ledgermall.core.spi.ObjectStoragePort;
import io.ledgermall.core.spi.ObjectStoragePort.PresignedUpload;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import static io.ledgermall.core.internal.MallSql.*;

public final class DefaultMediaService implements MediaService {
    private static final Duration PRESIGN_TTL = Duration.ofMinutes(15);

    private final Pool pool;
    private final ObjectStoragePort objectStorage;
    private final BizIdGenerator idGenerator;
    private final MediaAssetRepository repository = new MediaAssetRepository();

    public DefaultMediaService(Pool pool, ObjectStoragePort objectStorage, BizIdGenerator idGenerator) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.objectStorage = Objects.requireNonNull(objectStorage, "objectStorage");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
    }

    @Override
    public Future<JsonObject> library(MallScope scope, String keyword, String category, int page) {
        return checked(() -> new MediaLibrary(scope).list(pool, keyword, category, page));
    }

    @Override
    public Future<JsonObject> categorize(MallScope scope, long id, String category) {
        return checked(() -> new MediaLibrary(scope).change(pool, id, requireNonBlank(category, "category", 64)));
    }

    @Override
    public Future<JsonObject> deleteFromLibrary(MallScope scope, long id) {
        return new MediaLibrary(scope).change(pool, id, null);
    }

    @Override
    public Future<PresignedUpload> presignUpload(MallScope scope, MediaOwnerType ownerType, long ownerId,
                                                 String fileName, String contentType, long sizeBytes,
                                                 String bizFolder) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(ownerType != null, "ownerType", "ownerType is required");
            require(ownerId > 0L, "ownerId", "ownerId must be positive");
            MediaMagicValidator.validatePresignMetadata(
                    fileName, contentType, sizeBytes, MediaMagicValidator.DEFAULT_MAX_SIZE_BYTES);
            String normalizedCt = MediaMagicValidator.normalizeContentType(contentType);
            String ext = extForContentType(normalizedCt);
            require(!"library".equals(bizFolder) || normalizedCt.startsWith("image/"),
                    "contentType", "Library only accepts images");
            String objectKey = buildObjectKey(scope, ownerType, ownerId, bizFolder, ext);
            return objectStorage.createPresignedUpload(
                            objectKey, normalizedCt, MediaMagicValidator.DEFAULT_MAX_SIZE_BYTES, PRESIGN_TTL)
                    .recover(err -> Future.failedFuture(mapStorageFailure(err)));
        });
    }

    @Override
    public Future<MediaAsset> confirmPresignedUpload(MallScope scope, MediaOwnerType ownerType, long ownerId,
                                                     String objectKey, String fileName) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(ownerType != null, "ownerType", "ownerType is required");
            require(ownerId > 0L, "ownerId", "ownerId must be positive");
            String normalizedKey = requireNonBlank(objectKey, "objectKey", 512);
            String expectedPrefix = ownerPrefix(ownerType, ownerId) + "/" + MallScope.validateTenantId(scope.tenantId());
            if (!normalizedKey.matches("[a-z0-9_-]{1,64}/" + expectedPrefix + "/[a-f0-9]{32}\\.(jpg|gif|webp|png|bin)")) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.MERCHANT_SCOPE_DENIED, "objectKey",
                        "Object key does not belong to current principal"));
            }
            String safeFileName = sanitizeFileName(fileName);
            return repository.findByObjectKey(pool, scope.tenantId(), normalizedKey).compose(existing -> {
                if (existing != null) {
                    if (existing.ownerType() != ownerType || existing.ownerId() != ownerId || !"ACTIVE".equals(existing.status())) {
                        return Future.failedFuture(new MallException(MallErrorCode.MEDIA_NOT_FOUND, "Asset not available"));
                    }
                    return Future.succeededFuture(existing);
                }
                return objectStorage.getObject(normalizedKey)
                        .recover(err -> Future.failedFuture(mapStorageFailure(err)))
                        .compose(blob -> {
                            DetectedImage detected;
                            try {
                                detected = MediaMagicValidator.validateBytes(
                                        blob.data(), null, MediaMagicValidator.DEFAULT_MAX_SIZE_BYTES);
                            } catch (MallException validationErr) {
                                return objectStorage.deleteObject(normalizedKey)
                                        .recover(ignored -> Future.succeededFuture())
                                        .compose(ignored -> Future.failedFuture(validationErr));
                            }
                            boolean library = normalizedKey.startsWith("library/")
                                    && (ownerType == MediaOwnerType.ADMIN || ownerType == MediaOwnerType.MERCHANT);
                            if (library) {
                                require(detected.contentType().startsWith("image/")
                                                && normalizedKey.endsWith("." + detected.extension()),
                                        "contentType", "Expected the requested image type");
                                require(blob.publicUrl().length() <= 512 && !blob.publicUrl().contains("?")
                                        && !blob.publicUrl().contains("#"), "url", "Expected permanent public URL");
                            }
                            String assetNo = idGenerator.nextId("MED");
                            return pool.withTransaction(conn -> repository.insert(
                                    conn, scope.tenantId(), assetNo, ownerType, ownerId,
                                    normalizedKey, safeFileName, detected.contentType(),
                                    blob.data().length(), blob.publicUrl(), objectStorage.providerName())
                                    .compose(asset -> library ? query(conn,
                                            "UPDATE mall_media_asset SET library_category='未分类' WHERE id=?",
                                            asset.id()).map(asset) : Future.succeededFuture(asset)));
                        });
            });
        });
    }

    @Override
    public Future<MediaAsset> streamUpload(MallScope scope, MediaOwnerType ownerType, long ownerId,
                                           String fileName, String contentType, Buffer data, String bizFolder) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(ownerType != null, "ownerType", "ownerType is required");
            require(ownerId > 0L, "ownerId", "ownerId must be positive");
            String safeFileName = sanitizeFileName(fileName);
            DetectedImage detected = MediaMagicValidator.validateBytes(
                    data, contentType, MediaMagicValidator.DEFAULT_MAX_SIZE_BYTES);
            String objectKey = buildObjectKey(scope, ownerType, ownerId, bizFolder, detected.extension());
            String publicUrl = objectStorage.resolvePublicUrl(objectKey);
            String assetNo = idGenerator.nextId("MED");

            // Transaction wraps DB insert + remote storage putObject; any storage error rolls back DB cleanly.
            return pool.withTransaction(conn -> repository.insert(
                            conn, scope.tenantId(), assetNo, ownerType, ownerId,
                            objectKey, safeFileName, detected.contentType(),
                            data.length(), publicUrl, objectStorage.providerName())
                    .compose(asset -> objectStorage.putObject(objectKey, detected.contentType(), data)
                            .recover(err -> Future.failedFuture(mapStorageFailure(err)))
                            .map(stored -> asset)));
        });
    }

    private static String buildObjectKey(MallScope scope, MediaOwnerType ownerType, long ownerId, String bizFolder, String ext) {
        String folder = (bizFolder == null || bizFolder.isBlank())
                ? "general"
                : bizFolder.strip().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "");
        if (folder.isBlank()) {
            folder = "general";
        }
        if (folder.equals("library") && !folder.equals(bizFolder)) folder = "general";
        require(folder.length() <= 64, "bizFolder", "Folder too long");
        return folder + "/" + ownerPrefix(ownerType, ownerId) + "/" + MallScope.validateTenantId(scope.tenantId()) + "/"
                + UUID.randomUUID().toString().replace("-", "") + "." + ext;
    }

    private static String ownerPrefix(MediaOwnerType ownerType, long ownerId) {
        return ownerType.name().toLowerCase(Locale.ROOT) + "-" + Long.toUnsignedString(ownerId);
    }

    private static String sanitizeFileName(String fileName) {
        String trimmed = requireNonBlank(fileName, "fileName", 255);
        int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
        String base = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
        return base.isBlank() ? "upload.bin" : base;
    }

    private static String extForContentType(String ct) {
        return switch (ct) {
            case "image/jpeg" -> "jpg";
            case "image/png" -> "png";
            case "image/gif" -> "gif";
            case "image/webp" -> "webp";
            default -> "bin";
        };
    }

    private static Throwable mapStorageFailure(Throwable err) {
        if (err instanceof MallException) {
            return err;
        }
        String msg = err.getMessage() == null ? "Object storage operation failed" : err.getMessage();
        if (msg.contains("404") || msg.contains("not found")) {
            return new MallException(MallErrorCode.MEDIA_NOT_FOUND, "objectKey", msg);
        }
        return new MallException(MallErrorCode.MEDIA_STORAGE_ERROR, "storage", msg);
    }
}
