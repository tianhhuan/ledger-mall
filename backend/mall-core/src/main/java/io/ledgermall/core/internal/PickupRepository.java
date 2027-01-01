package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.PickupModels;
import io.ledgermall.core.model.PickupModels.BusinessHours;
import io.ledgermall.core.model.PickupModels.Setting;
import io.ledgermall.core.model.PickupModels.Staff;
import io.ledgermall.core.model.PickupModels.StaffRole;
import io.ledgermall.core.model.PickupModels.StaffStatus;
import io.ledgermall.core.model.PickupModels.Store;
import io.ledgermall.core.model.PickupModels.StoreSnapshot;
import io.ledgermall.core.model.PickupModels.StoreStatus;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.ledgermall.core.internal.MallSql.*;

final class PickupRepository {
    private static final String STORE_COLUMNS = """
            id, tenant_id, merchant_id, store_no, name, contact_name, contact_mobile,
            province_name, city_name, district_name, detail_address, region_code,
            business_hours_json, status, version, created_at, updated_at
            """;

    private static final String STAFF_COLUMNS = """
            id, tenant_id, merchant_id, store_id, staff_no, name, mobile, role_code,
            operator_id, status, version, created_at, updated_at
            """;

    Future<Setting> findSetting(SqlClient client, String tenantId) {
        return first(client, """
                SELECT pickup_enabled, version, updated_at
                FROM mall_pickup_config
                WHERE tenant_id = ?
                """, tenantId).map(row -> {
            if (row == null) {
                return new Setting(false, 0L, null);
            }
            return new Setting(row.getInteger("pickup_enabled") != 0,
                    row.getLong("version"), instant(row, "updated_at"));
        });
    }

    Future<Setting> lockSetting(SqlConnection conn, String tenantId) {
        return first(conn, """
                SELECT pickup_enabled, version, updated_at
                FROM mall_pickup_config
                WHERE tenant_id = ? FOR UPDATE
                """, tenantId).map(row -> {
            if (row == null) {
                return new Setting(false, 0L, null);
            }
            return new Setting(row.getInteger("pickup_enabled") != 0,
                    row.getLong("version"), instant(row, "updated_at"));
        });
    }

    Future<Setting> updateSetting(SqlConnection conn, String tenantId, boolean enabled, long nextVersion) {
        return query(conn, """
                INSERT INTO mall_pickup_config (tenant_id, pickup_enabled, version, updated_at)
                VALUES (?, ?, ?, UTC_TIMESTAMP(3))
                ON DUPLICATE KEY UPDATE
                    pickup_enabled = VALUES(pickup_enabled),
                    version = VALUES(version),
                    updated_at = UTC_TIMESTAMP(3)
                """, tenantId, enabled ? 1 : 0, nextVersion)
                .compose(ignored -> findSetting(conn, tenantId));
    }

    Future<PageResult<Store>> listStores(SqlClient client, String tenantId, Long merchantId,
                                         StoreStatus status, int page, int pageSize) {
        StringBuilder where = new StringBuilder(" WHERE tenant_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        if (merchantId != null) {
            where.append(" AND merchant_id = ?");
            params.add(merchantId);
        }
        if (status != null) {
            where.append(" AND status = ?");
            params.add(status.name());
        }
        String countSql = "SELECT COUNT(*) AS total FROM mall_pickup_store" + where;
        List<Object> dataParams = new ArrayList<>(params);
        dataParams.add(pageSize);
        dataParams.add((page - 1) * pageSize);
        String dataSql = "SELECT " + STORE_COLUMNS + " FROM mall_pickup_store" + where
                + " ORDER BY id DESC LIMIT ? OFFSET ?";
        return first(client, countSql, params.toArray()).compose(countRow -> {
            long total = countRow == null ? 0L : countRow.getLong("total");
            if (total == 0L) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
            }
            return query(client, dataSql, dataParams.toArray()).compose(rs -> {
                Future<List<Store>> chain = Future.succeededFuture(new ArrayList<>());
                for (Row row : rs) {
                    Store base = mapStore(row);
                    chain = chain.compose(list -> loadRelations(client, tenantId, base).map(enriched -> {
                        list.add(enriched);
                        return list;
                    }));
                }
                return chain.map(list -> new PageResult<>(list, total, page, pageSize));
            });
        });
    }

    Future<List<Store>> listActiveStores(SqlClient client, String tenantId, Long merchantId) {
        StringBuilder sql = new StringBuilder("SELECT " + STORE_COLUMNS
                + " FROM mall_pickup_store WHERE tenant_id = ? AND status = 'ACTIVE'");
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        if (merchantId != null) {
            sql.append(" AND merchant_id = ?");
            params.add(merchantId);
        }
        sql.append(" ORDER BY id ASC");
        return query(client, sql.toString(), params.toArray()).compose(rs -> {
            Future<List<Store>> chain = Future.succeededFuture(new ArrayList<>());
            for (Row row : rs) {
                Store base = mapStore(row);
                chain = chain.compose(list -> loadRelations(client, tenantId, base, false).map(enriched -> {
                    list.add(enriched);
                    return list;
                }));
            }
            return chain;
        });
    }

    Future<Store> findStoreById(SqlClient client, String tenantId, long storeId, boolean withRelations) {
        return first(client, "SELECT " + STORE_COLUMNS
                + " FROM mall_pickup_store WHERE tenant_id = ? AND id = ?", tenantId, storeId)
                .compose(row -> {
                    if (row == null) {
                        return Future.succeededFuture(null);
                    }
                    Store base = mapStore(row);
                    return withRelations ? loadRelations(client, tenantId, base) : Future.succeededFuture(base);
                });
    }

    Future<Store> lockStoreById(SqlConnection conn, String tenantId, long storeId) {
        return first(conn, "SELECT " + STORE_COLUMNS
                + " FROM mall_pickup_store WHERE tenant_id = ? AND id = ? FOR UPDATE", tenantId, storeId)
                .map(row -> row == null ? null : mapStore(row));
    }

    Future<Store> insertStore(SqlConnection conn, String tenantId, long merchantId, String storeNo,
                              String name, String contactName, String contactMobile,
                              String provinceName, String cityName, String districtName,
                              String detailAddress, String regionCode,
                              List<BusinessHours> hours, StoreStatus status) {
        return query(conn, """
                INSERT INTO mall_pickup_store
                    (tenant_id, merchant_id, store_no, name, contact_name, contact_mobile,
                     province_name, city_name, district_name, detail_address, region_code,
                     business_hours_json, status, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, tenantId, merchantId, storeNo, name, contactName, contactMobile,
                provinceName, cityName, districtName, detailAddress, regionCode,
                encodeHours(hours), status.name())
                .compose(ignored -> {
                    long id = insertedId(ignored);
                    return findStoreById(conn, tenantId, id, false);
                });
    }

    Future<Store> updateStore(SqlConnection conn, String tenantId, long storeId, long nextVersion,
                              String name, String contactName, String contactMobile,
                              String provinceName, String cityName, String districtName,
                              String detailAddress, String regionCode,
                              List<BusinessHours> hours, StoreStatus status) {
        return query(conn, """
                UPDATE mall_pickup_store
                SET name = ?, contact_name = ?, contact_mobile = ?,
                    province_name = ?, city_name = ?, district_name = ?, detail_address = ?,
                    region_code = ?, business_hours_json = ?, status = ?, version = ?,
                    updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, name, contactName, contactMobile, provinceName, cityName, districtName,
                detailAddress, regionCode, encodeHours(hours), status.name(), nextVersion,
                tenantId, storeId).compose(ignored -> findStoreById(conn, tenantId, storeId, false));
    }

    Future<List<Long>> findProductSpuIds(SqlClient client, String tenantId, long storeId) {
        return query(client, """
                SELECT spu_id FROM mall_pickup_store_product
                WHERE tenant_id = ? AND store_id = ?
                ORDER BY spu_id ASC
                """, tenantId, storeId).map(rs -> rows(rs, row -> row.getLong("spu_id")));
    }

    Future<List<Staff>> findStaffByStore(SqlClient client, String tenantId, long storeId) {
        return query(client, "SELECT " + STAFF_COLUMNS + """
                FROM mall_pickup_staff
                WHERE tenant_id = ? AND store_id = ?
                ORDER BY id ASC
                """, tenantId, storeId).map(rs -> rows(rs, PickupRepository::mapStaff));
    }

    Future<Store> loadRelations(SqlClient client, String tenantId, Store base) {
        return loadRelations(client, tenantId, base, true);
    }

    private Future<Store> loadRelations(SqlClient client, String tenantId, Store base, boolean includeStaff) {
        return Future.all(findProductSpuIds(client, tenantId, base.id()),
                        includeStaff ? findStaffByStore(client, tenantId, base.id()) : Future.succeededFuture(List.of()))
                .map(all -> new Store(
                        base.id(), base.tenantId(), base.merchantId(), base.storeNo(), base.name(),
                        base.contactName(), base.contactMobile(), base.provinceName(), base.cityName(),
                        base.districtName(), base.detailAddress(), base.regionCode(),
                        base.businessHours(), base.status(), base.version(),
                        base.createdAt(), base.updatedAt(),
                        all.resultAt(0), all.resultAt(1)));
    }

    Future<Void> replaceProducts(SqlConnection conn, String tenantId, long storeId, List<Long> spuIds) {
        return query(conn, "DELETE FROM mall_pickup_store_product WHERE tenant_id = ? AND store_id = ?",
                tenantId, storeId).compose(ignored -> {
            if (spuIds.isEmpty()) {
                return Future.succeededFuture();
            }
            Future<Void> chain = Future.succeededFuture();
            for (Long spuId : spuIds) {
                chain = chain.compose(v -> query(conn, """
                        INSERT INTO mall_pickup_store_product (tenant_id, store_id, spu_id, created_at)
                        VALUES (?, ?, ?, UTC_TIMESTAMP(3))
                        """, tenantId, storeId, spuId).mapEmpty());
            }
            return chain;
        });
    }

    Future<Map<Long, Long>> findSpuMerchants(SqlClient client, String tenantId, List<Long> spuIds) {
        if (spuIds.isEmpty()) {
            return Future.succeededFuture(Map.of());
        }
        String marks = String.join(",", java.util.Collections.nCopies(spuIds.size(), "?"));
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        params.addAll(spuIds);
        return query(client, "SELECT id, merchant_id FROM mall_spu WHERE tenant_id = ? AND id IN (" + marks + ")",
                params.toArray()).map(rs -> {
            Map<Long, Long> map = new LinkedHashMap<>();
            for (Row row : rs) {
                map.put(row.getLong("id"), row.getLong("merchant_id"));
            }
            return map;
        });
    }

    Future<Staff> findStaffById(SqlClient client, String tenantId, long staffId) {
        return first(client, "SELECT " + STAFF_COLUMNS
                + " FROM mall_pickup_staff WHERE tenant_id = ? AND id = ?", tenantId, staffId)
                .map(row -> row == null ? null : mapStaff(row));
    }

    Future<Staff> lockStaffById(SqlConnection conn, String tenantId, long staffId) {
        return first(conn, "SELECT " + STAFF_COLUMNS
                + " FROM mall_pickup_staff WHERE tenant_id = ? AND id = ? FOR UPDATE", tenantId, staffId)
                .map(row -> row == null ? null : mapStaff(row));
    }

    Future<Staff> insertStaff(SqlConnection conn, String tenantId, long merchantId, long storeId,
                              String staffNo, String name, String mobile, StaffRole roleCode,
                              Long operatorId, StaffStatus status) {
        return query(conn, """
                INSERT INTO mall_pickup_staff
                    (tenant_id, merchant_id, store_id, staff_no, name, mobile, role_code,
                     operator_id, status, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, tenantId, merchantId, storeId, staffNo, name, mobile, roleCode.name(),
                operatorId, status.name())
                .compose(ignored -> findStaffById(conn, tenantId, insertedId(ignored)));
    }

    Future<Staff> updateStaff(SqlConnection conn, String tenantId, long staffId, long nextVersion,
                              String name, String mobile, StaffRole roleCode,
                              Long operatorId, StaffStatus status) {
        return query(conn, """
                UPDATE mall_pickup_staff
                SET name = ?, mobile = ?, role_code = ?, operator_id = ?, status = ?,
                    version = ?, updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, name, mobile, roleCode.name(), operatorId, status.name(), nextVersion,
                tenantId, staffId).compose(ignored -> findStaffById(conn, tenantId, staffId));
    }

    Future<Staff> disableStaff(SqlConnection conn, String tenantId, long staffId, long nextVersion) {
        return query(conn, """
                UPDATE mall_pickup_staff
                SET status = 'DISABLED', version = ?, updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ?
                """, nextVersion, tenantId, staffId).compose(ignored -> findStaffById(conn, tenantId, staffId));
    }

    record CredentialRow(
            long id,
            long orderId,
            String orderNo,
            long storeId,
            long memberId,
            String tokenHash,
            String shortCodeHash,
            String shortCodeSalt,
            String status,
            int attempts,
            int maxAttempts,
            Instant expiresAt,
            Instant usedAt,
            Long usedByStaffId,
            Long usedByOperatorId,
            Instant createdAt) {}

    record StaffBinding(long staffId, long storeId, long staffVersion, long storeVersion) {}

    Future<CredentialRow> findCredentialByTokenHash(SqlClient client, String tenantId, String tokenHash) {
        return first(client, """
                SELECT id, order_id, order_no, store_id, member_id, token_hash, short_code_hash,
                       short_code_salt, status, attempts, max_attempts, expires_at, used_at,
                       used_by_staff_id, used_by_operator_id, created_at
                FROM mall_pickup_credential
                WHERE tenant_id = ? AND token_hash = ?
                """, tenantId, tokenHash).map(row -> row == null ? null : mapCredential(row));
    }

    Future<List<CredentialRow>> listActiveCredentialsForStores(SqlClient client, String tenantId,
                                                               List<Long> storeIds) {
        if (storeIds.isEmpty()) {
            return Future.succeededFuture(List.of());
        }
        String marks = String.join(",", java.util.Collections.nCopies(storeIds.size(), "?"));
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        params.addAll(storeIds);
        return query(client, """
                SELECT id, order_id, order_no, store_id, member_id, token_hash, short_code_hash,
                       short_code_salt, status, attempts, max_attempts, expires_at, used_at,
                       used_by_staff_id, used_by_operator_id, created_at
                FROM mall_pickup_credential
                WHERE tenant_id = ? AND status = 'ACTIVE' AND expires_at > UTC_TIMESTAMP(3) AND store_id IN (""" + marks + """
                )
                ORDER BY id DESC
                """, params.toArray()).map(rs -> rows(rs, PickupRepository::mapCredential));
    }

    Future<Long> insertCredential(SqlConnection conn, String tenantId, long orderId, String orderNo,
                                  long storeId, long memberId, String tokenHash, String shortCodeHash,
                                  String shortCodeSalt, Instant expiresAt, int maxAttempts) {
        LocalDateTime expiresUtc = utc(expiresAt);
        return query(conn, """
                INSERT INTO mall_pickup_credential
                    (tenant_id, order_id, order_no, store_id, member_id, token_hash, short_code_hash,
                     short_code_salt, status, attempts, max_attempts, expires_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', 0, ?, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, tenantId, orderId, orderNo, storeId, memberId, tokenHash, shortCodeHash,
                shortCodeSalt, maxAttempts, expiresUtc).map(MallSql::insertedId);
    }

    Future<Void> revokeActiveCredentials(SqlConnection conn, String tenantId, String orderNo) {
        return query(conn, """
                UPDATE mall_pickup_credential
                SET status = 'REVOKED', updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND order_no = ? AND status = 'ACTIVE'
                """, tenantId, orderNo).mapEmpty();
    }

    Future<Void> markCredentialExpired(SqlClient client, String tenantId, long credentialId) {
        return query(client, """
                UPDATE mall_pickup_credential
                SET status = 'EXPIRED', updated_at = UTC_TIMESTAMP(3)
                WHERE tenant_id = ? AND id = ? AND status = 'ACTIVE'
                """, tenantId, credentialId).mapEmpty();
    }

    // Store owner 0 is the platform; merchant 1 is the self-operated catalog in both paths.
    static long productMerchant(long storeOwner) {
        return storeOwner == 0L ? 1L : storeOwner;
    }

    static void requireVerifier(MallScope scope) {
        if (scope.operatorId() == null || !(scope.isAdminPlatform() && scope.merchantId() == null
                || scope.channel() == MallChannel.MERCHANT_PORTAL && scope.merchantId() != null
                    && scope.merchantId() > 1L)) {
            throw new MallException(MallErrorCode.PICKUP_STAFF_NOT_AUTHORIZED, "scope", "Invalid verifier scope");
        }
    }

    static boolean ownsOrder(MallScope scope, MallOrder order) {
        Long owner = order.pickupStoreMerchantId();
        return owner != null && productMerchant(owner) == order.merchantId()
                && (scope.isAdminPlatform() ? owner <= 1L : owner.equals(scope.merchantId()));
    }

    private static final String ACTIVE_BINDING = """
            SELECT st.id AS staff_id, st.store_id, st.version AS staff_version, s.version AS store_version
            FROM mall_pickup_staff st
            JOIN mall_pickup_store s ON s.tenant_id = st.tenant_id AND s.id = st.store_id
              AND s.merchant_id = st.merchant_id
            WHERE st.tenant_id = ? AND st.operator_id = ? AND st.status = 'ACTIVE' AND s.status = 'ACTIVE'
            """;

    Future<List<StaffBinding>> findActiveStaffBindings(SqlClient client, MallScope scope) {
        requireVerifier(scope);
        String owners = scope.isAdminPlatform() ? " AND st.merchant_id IN (0, 1)" : " AND st.merchant_id = ?";
        Tuple args = Tuple.of(scope.tenantId(), scope.operatorId());
        if (!scope.isAdminPlatform()) args.addLong(scope.merchantId());
        return client.preparedQuery(ACTIVE_BINDING + owners + " ORDER BY st.id ASC").execute(args)
                .map(rs -> rows(rs, row -> new StaffBinding(
                        row.getLong("staff_id"), row.getLong("store_id"),
                        row.getLong("staff_version"), row.getLong("store_version"))));
    }

    Future<Long> recordPreview(SqlClient client, MallScope scope, MallOrder order, StaffBinding binding,
                               long credentialId, String channel) {
        return query(client, """
                INSERT INTO mall_pickup_verify_log
                    (tenant_id, store_id, staff_id, operator_id, actor_merchant_id, order_no, credential_id,
                     order_version, staff_version, store_version, action, result, channel, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'LOOKUP', 'SUCCESS', ?, UTC_TIMESTAMP(3))
                """, scope.tenantId(), binding.storeId(), binding.staffId(), scope.operatorId(), scope.merchantId(),
                order.orderNo(), credentialId, order.version(), binding.staffVersion(), binding.storeVersion(), channel)
                .map(MallSql::insertedId);
    }

    Future<Void> lockVerifier(SqlConnection conn, MallScope scope, MallOrder order, long staffId,
                              long credentialId, Long previewId) {
        requireVerifier(scope);
        if (!ownsOrder(scope, order)) {
            return Future.failedFuture(new MallException(MallErrorCode.PICKUP_STAFF_NOT_AUTHORIZED,
                    "storeId", "Pickup order outside verifier scope"));
        }
        return first(conn, ACTIVE_BINDING + " AND st.merchant_id = ? AND st.store_id = ? AND st.id = ? FOR SHARE",
                scope.tenantId(), scope.operatorId(), order.pickupStoreMerchantId(), order.pickupStoreId(), staffId)
                .compose(binding -> {
                    if (binding == null) throw new MallException(MallErrorCode.PICKUP_STAFF_NOT_AUTHORIZED,
                            "staffId", "Pickup verification authorization is no longer active");
                    // Never search backwards by code/order for a legacy request: only the latest lookup counts.
                    String sql = """
                            SELECT result, order_no, store_id, credential_id, staff_id, order_version,
                                   staff_version, store_version
                            FROM mall_pickup_verify_log
                            WHERE tenant_id = ? AND actor_merchant_id <=> ? AND operator_id = ? AND action = 'LOOKUP'
                            """;
                    Tuple args = Tuple.of(scope.tenantId(), scope.merchantId(), scope.operatorId());
                    if (previewId == null) {
                        sql += " ORDER BY id DESC LIMIT 1";
                    } else {
                        sql += " AND id = ?";
                        args.addLong(previewId);
                    }
                    return conn.preparedQuery(sql).execute(args).map(rows -> {
                        Row row = rows.iterator().hasNext() ? rows.iterator().next() : null;
                        if (row == null || !"SUCCESS".equals(row.getString("result"))
                                || !order.orderNo().equals(row.getString("order_no"))
                                || !order.pickupStoreId().equals(row.getLong("store_id"))
                                || !Long.valueOf(credentialId).equals(row.getLong("credential_id"))
                                || !Long.valueOf(staffId).equals(row.getLong("staff_id"))
                                || !Long.valueOf(order.version()).equals(row.getLong("order_version"))
                                || !binding.getLong("staff_version").equals(row.getLong("staff_version"))
                                || !binding.getLong("store_version").equals(row.getLong("store_version"))) {
                            throw new MallException(MallErrorCode.PICKUP_CREDENTIAL_INVALID,
                                    "previewId", "Pickup preview is stale or mismatched; look up the order again");
                        }
                        return null;
                    });
                });
    }

    Future<Void> insertVerifyLog(SqlClient client, MallScope scope, long storeId, Long staffId,
                                 String orderNo, Long credentialId,
                                 String action, String result, String reasonCode, String channel) {
        return query(client, """
                INSERT INTO mall_pickup_verify_log
                    (tenant_id, store_id, staff_id, operator_id, actor_merchant_id, order_no, credential_id,
                     action, result, reason_code, channel, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3))
                """, scope.tenantId(), storeId, staffId, scope.operatorId(), scope.merchantId(), orderNo, credentialId,
                action, result, reasonCode, channel).mapEmpty();
    }

    Future<Long> countFailedLogsSince(SqlClient client, MallScope scope, Instant since) {
        return first(client, """
                SELECT COUNT(*) AS c
                FROM mall_pickup_verify_log
                WHERE tenant_id = ? AND actor_merchant_id <=> ? AND operator_id = ?
                  AND result = 'FAILED' AND created_at >= ?
                """, scope.tenantId(), scope.merchantId(), scope.operatorId(), utc(since))
                .map(row -> row == null ? 0L : row.getLong("c"));
    }

    Future<PageResult<PickupModels.VerifyLog>> listVerifyLogs(SqlClient client, MallScope scope,
                                                              List<Long> storeIds,
                                                              int page, int pageSize) {
        if (storeIds.isEmpty()) {
            return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
        }
        String marks = String.join(",", java.util.Collections.nCopies(storeIds.size(), "?"));
        List<Object> baseArgs = new ArrayList<>();
        baseArgs.add(scope.tenantId());
        baseArgs.add(scope.merchantId());
        baseArgs.addAll(storeIds);
        String where = " WHERE tenant_id = ? AND actor_merchant_id <=> ? AND store_id IN (" + marks + ")";
        List<Object> dataArgs = new ArrayList<>(baseArgs);
        dataArgs.add(pageSize);
        dataArgs.add((page - 1) * pageSize);
        return first(client, "SELECT COUNT(*) AS total FROM mall_pickup_verify_log" + where,
                baseArgs.toArray()).compose(countRow -> {
            long total = countRow == null ? 0L : countRow.getLong("total");
            if (total == 0L) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
            }
            return query(client, """
                    SELECT id, tenant_id, store_id, staff_id, operator_id, order_no,
                           action, result, reason_code, channel, created_at
                    FROM mall_pickup_verify_log
                    """ + where + " ORDER BY id DESC LIMIT ? OFFSET ?", dataArgs.toArray())
                    .map(rs -> new PageResult<>(rows(rs, PickupRepository::mapVerifyLog),
                            total, page, pageSize));
        });
    }

    private static CredentialRow mapCredential(Row row) {
        return new CredentialRow(
                row.getLong("id"),
                row.getLong("order_id"),
                row.getString("order_no"),
                row.getLong("store_id"),
                row.getLong("member_id"),
                row.getString("token_hash"),
                row.getString("short_code_hash"),
                row.getString("short_code_salt"),
                row.getString("status"),
                row.getInteger("attempts"),
                row.getInteger("max_attempts"),
                instant(row, "expires_at"),
                instant(row, "used_at"),
                nullableLong(row, "used_by_staff_id"),
                nullableLong(row, "used_by_operator_id"),
                instant(row, "created_at"));
    }

    private static PickupModels.VerifyLog mapVerifyLog(Row row) {
        return new PickupModels.VerifyLog(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("store_id"),
                nullableLong(row, "staff_id"),
                nullableLong(row, "operator_id"),
                row.getString("order_no"),
                row.getString("action"),
                row.getString("result"),
                row.getString("reason_code"),
                row.getString("channel"),
                instant(row, "created_at"));
    }

    private static Long nullableLong(Row row, String column) {
        Object value = row.getValue(column);
        return value == null ? null : ((Number) value).longValue();
    }

    static List<BusinessHours> decodeHours(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        JsonArray array;
        try {
            array = new JsonArray(raw);
        } catch (RuntimeException bad) {
            return List.of();
        }
        List<BusinessHours> out = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JsonObject o = array.getJsonObject(i);
            if (o == null) continue;
            out.add(new BusinessHours(
                    o.getInteger("dayOfWeek", 0),
                    o.getString("openTime", "00:00"),
                    o.getString("closeTime", "00:00"),
                    Boolean.TRUE.equals(o.getBoolean("closed"))));
        }
        return List.copyOf(out);
    }

    static String encodeHours(List<BusinessHours> hours) {
        JsonArray array = new JsonArray();
        for (BusinessHours h : hours) {
            array.add(new JsonObject()
                    .put("dayOfWeek", h.dayOfWeek())
                    .put("openTime", h.openTime())
                    .put("closeTime", h.closeTime())
                    .put("closed", h.closed()));
        }
        return array.encode();
    }

    static StoreSnapshot snapshotOf(Store store) {
        return new StoreSnapshot(
                store.id(), store.storeNo(), store.merchantId(), store.name(),
                store.contactName(), store.contactMobile(),
                store.provinceName(), store.cityName(), store.districtName(),
                store.detailAddress(), store.regionCode(), store.businessHours());
    }

    private static Store mapStore(Row row) {
        return new Store(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("merchant_id"),
                row.getString("store_no"),
                row.getString("name"),
                row.getString("contact_name"),
                row.getString("contact_mobile"),
                row.getString("province_name"),
                row.getString("city_name"),
                row.getString("district_name"),
                row.getString("detail_address"),
                row.getString("region_code"),
                decodeHours(jsonString(row, "business_hours_json")),
                StoreStatus.valueOf(row.getString("status")),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"),
                List.of(),
                List.of());
    }

    private static String jsonString(Row row, String column) {
        Object value = row.getValue(column);
        if (value == null) {
            return null;
        }
        if (value instanceof JsonArray arr) {
            return arr.encode();
        }
        if (value instanceof String str) {
            return str;
        }
        if (value instanceof byte[] bytes) {
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        }
        return String.valueOf(value);
    }

    private static Staff mapStaff(Row row) {
        Object op = row.getValue("operator_id");
        Long operatorId = op == null ? null : ((Number) op).longValue();
        return new Staff(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("merchant_id"),
                row.getLong("store_id"),
                row.getString("staff_no"),
                row.getString("name"),
                row.getString("mobile"),
                StaffRole.valueOf(row.getString("role_code")),
                operatorId,
                StaffStatus.valueOf(row.getString("status")),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }
}
