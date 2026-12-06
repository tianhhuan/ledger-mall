package io.ledgermall.core.internal;

import io.ledgermall.core.model.MemberAddress;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import java.util.List;

import static io.ledgermall.core.internal.MallSql.*;

final class MemberAddressRepository {
    private static final String COLUMNS = """
            id, tenant_id, member_id, receiver_name, receiver_mobile,
            province_id, province_name, province_code,
            city_id, city_name, city_code,
            district_id, district_name, district_code,
            detail_address, postal_code, is_default, version,
            deleted_at, created_at, updated_at
            """;

    Future<Boolean> lockMember(SqlConnection conn, String tenantId, long memberId) {
        return first(conn, "SELECT id FROM mall_member WHERE tenant_id = ? AND id = ? FOR UPDATE",
                tenantId, memberId).map(row -> row != null);
    }

    Future<List<MemberAddress>> listActiveByMember(SqlClient client, String tenantId, long memberId) {
        return query(client, """
                SELECT %s
                FROM mall_member_address
                WHERE tenant_id = ? AND member_id = ? AND deleted_at IS NULL
                ORDER BY is_default DESC, updated_at DESC, id DESC
                """.formatted(COLUMNS), tenantId, memberId)
                .map(rs -> rows(rs, MemberAddressRepository::mapAddress));
    }

    Future<MemberAddress> findActiveById(SqlClient client, String tenantId, long memberId, long addressId) {
        return first(client, """
                SELECT %s
                FROM mall_member_address
                WHERE tenant_id = ? AND member_id = ? AND id = ? AND deleted_at IS NULL
                """.formatted(COLUMNS), tenantId, memberId, addressId)
                .map(row -> row == null ? null : mapAddress(row));
    }

    Future<Long> countActiveByMember(SqlConnection conn, String tenantId, long memberId) {
        return first(conn, """
                SELECT COUNT(*) AS cnt
                FROM mall_member_address
                WHERE tenant_id = ? AND member_id = ? AND deleted_at IS NULL
                """, tenantId, memberId).map(row -> row == null ? 0L : row.getLong("cnt"));
    }

    Future<Void> clearDefaultForMember(SqlConnection conn, String tenantId, long memberId) {
        return query(conn, """
                UPDATE mall_member_address
                SET is_default = 0, version = version + 1, updated_at = ?
                WHERE tenant_id = ? AND member_id = ? AND deleted_at IS NULL AND is_default = 1
                """, now(), tenantId, memberId).mapEmpty();
    }

    Future<MemberAddress> insert(SqlConnection conn, String tenantId, long memberId,
                                 String receiverName, String receiverMobile,
                                 long provinceId, String provinceName, String provinceCode,
                                 long cityId, String cityName, String cityCode,
                                 long districtId, String districtName, String districtCode,
                                 String detailAddress, String postalCode, boolean isDefault) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_member_address
                    (tenant_id, member_id, receiver_name, receiver_mobile,
                     province_id, province_name, province_code,
                     city_id, city_name, city_code,
                     district_id, district_name, district_code,
                     detail_address, postal_code, is_default, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)
                """, tenantId, memberId, receiverName, receiverMobile,
                provinceId, provinceName, provinceCode,
                cityId, cityName, cityCode,
                districtId, districtName, districtCode,
                detailAddress, postalCode, isDefault ? 1 : 0, now, now)
                .compose(res -> findActiveById(conn, tenantId, memberId, insertedId(res)));
    }

    Future<MemberAddress> update(SqlConnection conn, String tenantId, long memberId, long addressId,
                                 String receiverName, String receiverMobile,
                                 long provinceId, String provinceName, String provinceCode,
                                 long cityId, String cityName, String cityCode,
                                 long districtId, String districtName, String districtCode,
                                 String detailAddress, String postalCode, boolean isDefault) {
        return query(conn, """
                UPDATE mall_member_address
                SET receiver_name = ?, receiver_mobile = ?,
                    province_id = ?, province_name = ?, province_code = ?,
                    city_id = ?, city_name = ?, city_code = ?,
                    district_id = ?, district_name = ?, district_code = ?,
                    detail_address = ?, postal_code = ?, is_default = ?,
                    version = version + 1, updated_at = ?
                WHERE tenant_id = ? AND member_id = ? AND id = ? AND deleted_at IS NULL
                """, receiverName, receiverMobile,
                provinceId, provinceName, provinceCode,
                cityId, cityName, cityCode,
                districtId, districtName, districtCode,
                detailAddress, postalCode, isDefault ? 1 : 0, now(),
                tenantId, memberId, addressId)
                .compose(ignored -> findActiveById(conn, tenantId, memberId, addressId));
    }

    Future<Void> softDelete(SqlConnection conn, String tenantId, long memberId, long addressId) {
        var now = now();
        return query(conn, """
                UPDATE mall_member_address
                SET deleted_at = ?, is_default = 0, version = version + 1, updated_at = ?
                WHERE tenant_id = ? AND member_id = ? AND id = ? AND deleted_at IS NULL
                """, now, now, tenantId, memberId, addressId).mapEmpty();
    }

    Future<MemberAddress> findLatestActive(SqlConnection conn, String tenantId, long memberId) {
        return first(conn, """
                SELECT %s
                FROM mall_member_address
                WHERE tenant_id = ? AND member_id = ? AND deleted_at IS NULL
                ORDER BY updated_at DESC, id DESC
                LIMIT 1
                """.formatted(COLUMNS), tenantId, memberId)
                .map(row -> row == null ? null : mapAddress(row));
    }

    Future<MemberAddress> findLatestActiveExcluding(SqlConnection conn, String tenantId, long memberId, long excludeId) {
        return first(conn, """
                SELECT %s
                FROM mall_member_address
                WHERE tenant_id = ? AND member_id = ? AND id <> ? AND deleted_at IS NULL
                ORDER BY updated_at DESC, id DESC
                LIMIT 1
                """.formatted(COLUMNS), tenantId, memberId, excludeId)
                .map(row -> row == null ? null : mapAddress(row));
    }

    Future<Void> markAsDefault(SqlConnection conn, String tenantId, long memberId, long addressId) {
        return query(conn, """
                UPDATE mall_member_address
                SET is_default = 1, version = version + 1, updated_at = ?
                WHERE tenant_id = ? AND member_id = ? AND id = ? AND deleted_at IS NULL
                """, now(), tenantId, memberId, addressId).mapEmpty();
    }

    private static MemberAddress mapAddress(Row row) {
        return new MemberAddress(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("member_id"),
                row.getString("receiver_name"),
                row.getString("receiver_mobile"),
                row.getLong("province_id"),
                row.getString("province_name"),
                row.getString("province_code") == null ? "" : row.getString("province_code"),
                row.getLong("city_id"),
                row.getString("city_name"),
                row.getString("city_code") == null ? "" : row.getString("city_code"),
                row.getLong("district_id"),
                row.getString("district_name"),
                row.getString("district_code") == null ? "" : row.getString("district_code"),
                row.getString("detail_address"),
                row.getString("postal_code"),
                Boolean.TRUE.equals(row.getBoolean("is_default")),
                row.getLong("version"),
                instant(row, "deleted_at"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }
}
