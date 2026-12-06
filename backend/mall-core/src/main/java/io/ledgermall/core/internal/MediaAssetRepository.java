package io.ledgermall.core.internal;

import io.ledgermall.core.model.MediaAsset;
import io.ledgermall.core.model.MediaOwnerType;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;

import static io.ledgermall.core.internal.MallSql.*;

final class MediaAssetRepository {
    private static final String COLUMNS = """
            id, tenant_id, asset_no, owner_type, owner_id, object_key, file_name,
            content_type, size_bytes, url, storage_provider, status, created_at
            """;

    Future<MediaAsset> insert(SqlConnection conn, String tenantId, String assetNo, MediaOwnerType ownerType,
                              long ownerId, String objectKey, String fileName, String contentType,
                              long sizeBytes, String url, String storageProvider) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_media_asset
                    (tenant_id, asset_no, owner_type, owner_id, object_key, file_name,
                     content_type, size_bytes, url, storage_provider, status, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?)
                """, tenantId, assetNo, ownerType.name(), ownerId, objectKey, fileName,
                contentType, sizeBytes, url, storageProvider, now)
                .compose(res -> findById(conn, tenantId, insertedId(res)));
    }

    Future<MediaAsset> findById(SqlClient client, String tenantId, long id) {
        return first(client, "SELECT " + COLUMNS + " FROM mall_media_asset WHERE tenant_id = ? AND id = ?",
                tenantId, id).map(row -> row == null ? null : mapAsset(row));
    }

    Future<MediaAsset> findByObjectKey(SqlClient client, String tenantId, String objectKey) {
        return first(client, "SELECT " + COLUMNS + " FROM mall_media_asset WHERE tenant_id = ? AND object_key = ?",
                tenantId, objectKey).map(row -> row == null ? null : mapAsset(row));
    }

    private static MediaAsset mapAsset(Row row) {
        Instant createdAt = instant(row, "created_at");
        return new MediaAsset(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("asset_no"),
                MediaOwnerType.valueOf(row.getString("owner_type")),
                row.getLong("owner_id"),
                row.getString("object_key"),
                row.getString("file_name"),
                row.getString("content_type"),
                row.getLong("size_bytes"),
                row.getString("url"),
                row.getString("storage_provider"),
                row.getString("status"),
                createdAt);
    }
}
