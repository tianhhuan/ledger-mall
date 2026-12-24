package io.ledgermall.core.service;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.internal.DefaultMediaService;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.MediaAsset;
import io.ledgermall.core.model.MediaOwnerType;
import io.ledgermall.core.spi.ObjectStoragePort;
import io.ledgermall.core.spi.ObjectStoragePort.PresignedUpload;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.core.buffer.Buffer;
import io.vertx.sqlclient.Pool;

public interface MediaService {

    static MediaService create(Pool pool, ObjectStoragePort objectStorage, BizIdGenerator idGenerator) {
        return new DefaultMediaService(pool, objectStorage, idGenerator);
    }

    Future<JsonObject> library(MallScope scope, String keyword, String category, int page);

    Future<JsonObject> categorize(MallScope scope, long id, String category);

    Future<JsonObject> deleteFromLibrary(MallScope scope, long id);

    Future<PresignedUpload> presignUpload(MallScope scope, MediaOwnerType ownerType, long ownerId,
                                          String fileName, String contentType, long sizeBytes, String bizFolder);

    Future<MediaAsset> confirmPresignedUpload(MallScope scope, MediaOwnerType ownerType, long ownerId,
                                              String objectKey, String fileName);

    Future<MediaAsset> streamUpload(MallScope scope, MediaOwnerType ownerType, long ownerId,
                                    String fileName, String contentType, Buffer data, String bizFolder);
}
