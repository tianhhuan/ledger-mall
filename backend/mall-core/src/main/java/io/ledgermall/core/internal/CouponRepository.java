package io.ledgermall.core.internal;

import io.ledgermall.core.command.ListCouponTemplatesQuery;
import io.ledgermall.core.model.CouponDiscountType;
import io.ledgermall.core.model.CouponTemplate;
import io.ledgermall.core.model.CouponTemplateStatus;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.UserCoupon;
import io.ledgermall.core.model.UserCouponStatus;
import io.ledgermall.core.service.SqlMerchantGuard.SqlFilterClause;
import io.ledgermall.core.spi.PromoAllocationStrategy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static io.ledgermall.core.internal.MallSql.*;

final class CouponRepository {
    private static final String TEMPLATE_COLUMNS = """
            id, tenant_id, merchant_id, template_code, name, discount_type, funding_party,
            platform_share_bps, threshold_cents, discount_value, max_discount_cents,
            total_quota, issued_qty, per_member_limit, valid_from, valid_to, status,
            version, created_at, updated_at
            """;

    private static final String USER_COUPON_COLUMNS = """
            uc.id, uc.tenant_id, uc.coupon_no, uc.template_id, uc.member_id, uc.merchant_id,
            uc.funding_party, uc.platform_share_bps,
            tpl.discount_type, tpl.threshold_cents, tpl.discount_value, tpl.max_discount_cents,
            tpl.name AS template_name,
            uc.status, uc.locked_pay_order_no, uc.used_pay_order_no, uc.locked_at, uc.used_at,
            uc.valid_from, uc.valid_to, uc.version, uc.created_at, uc.updated_at
            """;

    Future<Boolean> merchantExists(SqlClient client, String tenantId, long merchantId) {
        return first(client, "SELECT id FROM mall_merchant WHERE tenant_id = ? AND id = ?", tenantId, merchantId)
                .map(row -> row != null);
    }

    Future<CouponTemplate> insertTemplate(SqlConnection conn, String tenantId, long merchantId, String templateCode,
                                          String name, CouponDiscountType discountType,
                                          PromoAllocationStrategy.FundingParty fundingParty, int platformShareBps,
                                          long thresholdCents, long discountValue, long maxDiscountCents,
                                          int totalQuota, int perMemberLimit, Instant validFrom, Instant validTo) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_coupon_template
                    (tenant_id, merchant_id, template_code, name, discount_type, funding_party,
                     platform_share_bps, threshold_cents, discount_value, max_discount_cents,
                     total_quota, issued_qty, per_member_limit, valid_from, valid_to, status,
                     version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, 'ACTIVE', 1, ?, ?)
                """, tenantId, merchantId, templateCode, name, discountType.name(), fundingParty.name(),
                platformShareBps, thresholdCents, discountValue, maxDiscountCents,
                totalQuota, perMemberLimit, utc(validFrom), utc(validTo), now, now)
                .compose(res -> findTemplateById(conn, tenantId, insertedId(res)));
    }

    Future<CouponTemplate> findTemplateById(SqlClient client, String tenantId, long id) {
        return first(client, "SELECT " + TEMPLATE_COLUMNS + " FROM mall_coupon_template WHERE tenant_id = ? AND id = ?",
                tenantId, id).map(row -> row == null ? null : mapTemplate(row));
    }

    Future<Integer> incrementIssuedQuota(SqlConnection conn, String tenantId, long templateId) {
        return query(conn, """
                UPDATE mall_coupon_template
                SET issued_qty = issued_qty + 1, version = version + 1, updated_at = UTC_TIMESTAMP(3)
                WHERE id = ? AND tenant_id = ? AND status = 'ACTIVE' AND issued_qty + 1 <= total_quota
                """, templateId, tenantId).map(res -> res.rowCount());
    }

    Future<Long> countMemberClaims(SqlConnection conn, String tenantId, long templateId, long memberId) {
        return first(conn, """
                SELECT COUNT(*) FROM mall_user_coupon
                WHERE tenant_id = ? AND template_id = ? AND member_id = ?
                """, tenantId, templateId, memberId).map(row -> row.getLong(0));
    }

    Future<UserCoupon> insertUserCoupon(SqlConnection conn, String tenantId, String couponNo, CouponTemplate tpl,
                                        long memberId) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_user_coupon
                    (tenant_id, coupon_no, template_id, member_id, merchant_id, funding_party,
                     platform_share_bps, status, valid_from, valid_to, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'AVAILABLE', ?, ?, 1, ?, ?)
                """, tenantId, couponNo, tpl.id(), memberId, tpl.merchantId(), tpl.fundingParty().name(),
                tpl.platformShareBps(), utc(tpl.validFrom()), utc(tpl.validTo()), now, now)
                .compose(res -> findUserCouponById(conn, tenantId, insertedId(res)));
    }

    Future<UserCoupon> findUserCouponById(SqlClient client, String tenantId, long id) {
        return first(client, """
                SELECT %s
                FROM mall_user_coupon uc
                JOIN mall_coupon_template tpl ON tpl.id = uc.template_id AND tpl.tenant_id = uc.tenant_id
                WHERE uc.tenant_id = ? AND uc.id = ?
                """.formatted(USER_COUPON_COLUMNS), tenantId, id)
                .map(row -> row == null ? null : mapUserCoupon(row));
    }

    Future<UserCoupon> findUserCouponByNo(SqlClient client, String tenantId, String couponNo) {
        return first(client, """
                SELECT %s
                FROM mall_user_coupon uc
                JOIN mall_coupon_template tpl ON tpl.id = uc.template_id AND tpl.tenant_id = uc.tenant_id
                WHERE uc.tenant_id = ? AND uc.coupon_no = ?
                """.formatted(USER_COUPON_COLUMNS), tenantId, couponNo)
                .map(row -> row == null ? null : mapUserCoupon(row));
    }

    Future<List<UserCoupon>> findUserCouponsByNos(SqlClient client, String tenantId, List<String> couponNos) {
        if (couponNos == null || couponNos.isEmpty()) {
            return Future.succeededFuture(List.of());
        }
        String marks = String.join(",", Collections.nCopies(couponNos.size(), "?"));
        var params = new ArrayList<Object>(couponNos.size() + 1);
        params.add(tenantId);
        params.addAll(couponNos);
        return client.preparedQuery("""
                SELECT %s
                FROM mall_user_coupon uc
                JOIN mall_coupon_template tpl ON tpl.id = uc.template_id AND tpl.tenant_id = uc.tenant_id
                WHERE uc.tenant_id = ? AND uc.coupon_no IN (%s)
                ORDER BY uc.id ASC
                """.formatted(USER_COUPON_COLUMNS, marks))
                .execute(io.vertx.sqlclient.Tuple.from(params))
                .map(rs -> rows(rs, CouponRepository::mapUserCoupon));
    }

    Future<List<UserCoupon>> listMemberCoupons(SqlClient client, String tenantId, long memberId,
                                               UserCouponStatus optionalStatus) {
        var sql = new StringBuilder("""
                SELECT %s
                FROM mall_user_coupon uc
                JOIN mall_coupon_template tpl ON tpl.id = uc.template_id AND tpl.tenant_id = uc.tenant_id
                WHERE uc.tenant_id = ? AND uc.member_id = ?
                """.formatted(USER_COUPON_COLUMNS));
        var args = new ArrayList<Object>();
        args.add(tenantId);
        args.add(memberId);
        if (optionalStatus != null) {
            sql.append(" AND uc.status = ?");
            args.add(optionalStatus.name());
        }
        sql.append(" ORDER BY uc.id DESC");
        return client.preparedQuery(sql.toString()).execute(io.vertx.sqlclient.Tuple.from(args))
                .map(rs -> rows(rs, CouponRepository::mapUserCoupon));
    }

    Future<PageResult<CouponTemplate>> listTemplates(SqlClient client, String tenantId, SqlFilterClause scopeFilter,
                                                     ListCouponTemplatesQuery query) {
        var where = new StringBuilder(" WHERE tenant_id = ?").append(scopeFilter.sqlFragment());
        var params = new ArrayList<Object>();
        params.add(tenantId);
        params.addAll(scopeFilter.params());
        if (query.merchantId() != null) {
            where.append(" AND merchant_id = ?");
            params.add(query.merchantId());
        }
        if (query.status() != null) {
            where.append(" AND status = ?");
            params.add(query.status().name());
        }
        String countSql = "SELECT COUNT(*) FROM mall_coupon_template" + where;
        int offset = (query.page() - 1) * query.pageSize();
        var dataParams = new ArrayList<Object>(params);
        dataParams.add(query.pageSize());
        dataParams.add(offset);
        String dataSql = "SELECT " + TEMPLATE_COLUMNS + " FROM mall_coupon_template" + where
                + " ORDER BY id DESC LIMIT ? OFFSET ?";
        return client.preparedQuery(countSql).execute(io.vertx.sqlclient.Tuple.from(params)).compose(countRs -> {
            long total = countRs.iterator().next().getLong(0);
            if (total == 0) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, query.page(), query.pageSize()));
            }
            return client.preparedQuery(dataSql).execute(io.vertx.sqlclient.Tuple.from(dataParams))
                    .map(rs -> new PageResult<>(rows(rs, CouponRepository::mapTemplate),
                            total, query.page(), query.pageSize()));
        });
    }

    Future<PageResult<CouponTemplate>> listStoreTemplates(SqlClient client, String tenantId, Long merchantId,
                                                          int page, int pageSize) {
        var where = new StringBuilder(
                " WHERE tenant_id = ? AND status = 'ACTIVE' AND valid_to > UTC_TIMESTAMP(3) AND issued_qty < total_quota");
        var params = new ArrayList<Object>();
        params.add(tenantId);
        if (merchantId != null) {
            where.append(" AND merchant_id = ?");
            params.add(merchantId);
        }
        String countSql = "SELECT COUNT(*) FROM mall_coupon_template" + where;
        int offset = (page - 1) * pageSize;
        var dataParams = new ArrayList<Object>(params);
        dataParams.add(pageSize);
        dataParams.add(offset);
        String dataSql = "SELECT " + TEMPLATE_COLUMNS + " FROM mall_coupon_template" + where
                + " ORDER BY id DESC LIMIT ? OFFSET ?";
        return client.preparedQuery(countSql).execute(io.vertx.sqlclient.Tuple.from(params)).compose(countRs -> {
            long total = countRs.iterator().next().getLong(0);
            if (total == 0) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
            }
            return client.preparedQuery(dataSql).execute(io.vertx.sqlclient.Tuple.from(dataParams))
                    .map(rs -> new PageResult<>(rows(rs, CouponRepository::mapTemplate),
                            total, page, pageSize));
        });
    }

    static CouponTemplate mapTemplate(Row row) {
        return new CouponTemplate(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("merchant_id"),
                row.getString("template_code"),
                row.getString("name"),
                CouponDiscountType.valueOf(row.getString("discount_type")),
                PromoAllocationStrategy.FundingParty.valueOf(row.getString("funding_party")),
                row.getInteger("platform_share_bps"),
                row.getLong("threshold_cents"),
                row.getLong("discount_value"),
                row.getLong("max_discount_cents"),
                row.getInteger("total_quota"),
                row.getInteger("issued_qty"),
                row.getInteger("per_member_limit"),
                instant(row, "valid_from"),
                instant(row, "valid_to"),
                CouponTemplateStatus.valueOf(row.getString("status")),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    static UserCoupon mapUserCoupon(Row row) {
        return new UserCoupon(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("coupon_no"),
                row.getLong("template_id"),
                row.getLong("member_id"),
                row.getLong("merchant_id"),
                PromoAllocationStrategy.FundingParty.valueOf(row.getString("funding_party")),
                row.getInteger("platform_share_bps"),
                CouponDiscountType.valueOf(row.getString("discount_type")),
                row.getLong("threshold_cents"),
                row.getLong("discount_value"),
                row.getLong("max_discount_cents"),
                row.getString("template_name"),
                UserCouponStatus.valueOf(row.getString("status")),
                row.getString("locked_pay_order_no"),
                row.getString("used_pay_order_no"),
                instant(row, "locked_at"),
                instant(row, "used_at"),
                instant(row, "valid_from"),
                instant(row, "valid_to"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }
}
