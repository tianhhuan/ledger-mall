package io.ledgermall.core.internal;

import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ProductReview;
import io.ledgermall.core.model.ReviewStatus;
import io.ledgermall.core.model.ReviewSummary;
import io.ledgermall.core.service.SqlMerchantGuard.SqlFilterClause;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static io.ledgermall.core.internal.MallSql.*;

final class ProductReviewRepository {
    private static final String SELECT_JOINED = """
            SELECT r.id, r.tenant_id, r.review_no, r.order_id, r.order_no, r.order_item_id,
                   r.member_id, m.nickname AS member_nickname, m.avatar_url AS member_avatar_url,
                   r.merchant_id, r.spu_id, oi.spu_title AS spu_title, r.sku_id, oi.sku_name AS sku_name,
                   r.rating, r.content, r.images_json, r.is_anonymous, r.is_auto, r.status,
                   r.merchant_reply, r.replied_by, r.replied_at, r.version, r.created_at, r.updated_at
            FROM mall_product_review r
            JOIN mall_member m ON m.tenant_id = r.tenant_id AND m.id = r.member_id
            JOIN mall_order_item oi ON oi.tenant_id = r.tenant_id AND oi.id = r.order_item_id
            """;

    Future<ProductReview> findById(SqlClient client, String tenantId, long id, boolean maskAnonymous) {
        return first(client, SELECT_JOINED + " WHERE r.tenant_id = ? AND r.id = ?", tenantId, id)
                .map(row -> row == null ? null : mapRow(row, maskAnonymous));
    }

    Future<ProductReview> findByReviewNo(SqlClient client, String tenantId, String reviewNo, boolean maskAnonymous) {
        return first(client, SELECT_JOINED + " WHERE r.tenant_id = ? AND r.review_no = ?", tenantId, reviewNo)
                .map(row -> row == null ? null : mapRow(row, maskAnonymous));
    }

    Future<Row> lockRawByReviewNo(SqlConnection conn, String tenantId, String reviewNo) {
        return first(conn,
                "SELECT id, merchant_id, status, version FROM mall_product_review "
                        + "WHERE tenant_id = ? AND review_no = ? FOR UPDATE",
                tenantId, reviewNo);
    }

    Future<ProductReview> insert(SqlConnection conn, String tenantId, String reviewNo, long orderId, String orderNo,
                                 long orderItemId, long memberId, long merchantId, long spuId, long skuId,
                                 int rating, String content, List<String> images, boolean anonymous, boolean auto) {
        var ts = now();
        String imagesJson = new JsonArray(images == null ? List.of() : images).encode();
        return query(conn, """
                INSERT INTO mall_product_review (
                    tenant_id, review_no, order_id, order_no, order_item_id,
                    member_id, merchant_id, spu_id, sku_id,
                    rating, content, images_json, is_anonymous, is_auto, status,
                    version, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PUBLISHED', 1, ?, ?)
                """, tenantId, reviewNo, orderId, orderNo, orderItemId,
                memberId, merchantId, spuId, skuId,
                rating, content, imagesJson, anonymous ? 1 : 0, auto ? 1 : 0, ts, ts)
                .compose(res -> findById(conn, tenantId, insertedId(res), false));
    }

    Future<Boolean> insertAutoIgnore(SqlConnection conn, String tenantId, String reviewNo, long orderId, String orderNo,
                                     long orderItemId, long memberId, long merchantId, long spuId, long skuId) {
        var ts = now();
        return query(conn, """
                INSERT IGNORE INTO mall_product_review (
                    tenant_id, review_no, order_id, order_no, order_item_id,
                    member_id, merchant_id, spu_id, sku_id,
                    rating, content, images_json, is_anonymous, is_auto, status,
                    version, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 5, '系统默认好评', '[]', 0, 1, 'PUBLISHED', 1, ?, ?)
                """, tenantId, reviewNo, orderId, orderNo, orderItemId,
                memberId, merchantId, spuId, skuId, ts, ts)
                .map(res -> res.rowCount() > 0);
    }

    Future<Void> updateReply(SqlConnection conn, String tenantId, long id, String reply, Long repliedBy) {
        var ts = now();
        return query(conn, """
                UPDATE mall_product_review
                SET merchant_reply = ?, replied_by = ?, replied_at = ?, version = version + 1, updated_at = ?
                WHERE tenant_id = ? AND id = ?
                """, reply, repliedBy, ts, ts, tenantId, id).mapEmpty();
    }

    Future<Void> updateStatus(SqlConnection conn, String tenantId, long id, ReviewStatus status) {
        return query(conn, """
                UPDATE mall_product_review
                SET status = ?, version = version + 1, updated_at = ?
                WHERE tenant_id = ? AND id = ?
                """, status.name(), now(), tenantId, id).mapEmpty();
    }

    Future<PageResult<ProductReview>> listByMember(SqlClient client, String tenantId, long memberId,
                                                   String orderNo, int page, int pageSize) {
        var where = new StringBuilder(" WHERE r.tenant_id = ? AND r.member_id = ?");
        var args = new ArrayList<Object>();
        args.add(tenantId);
        args.add(memberId);
        if (orderNo != null && !orderNo.isBlank()) {
            where.append(" AND r.order_no = ?");
            args.add(orderNo.strip());
        }
        return queryPage(client, where.toString(), args, page, pageSize, false);
    }

    Future<PageResult<ProductReview>> listForStorefront(SqlClient client, String tenantId, long spuId,
                                                        Integer rating, int page, int pageSize) {
        var where = new StringBuilder(" WHERE r.tenant_id = ? AND r.spu_id = ? AND r.status = 'PUBLISHED'");
        var args = new ArrayList<Object>();
        args.add(tenantId);
        args.add(spuId);
        if (rating != null) {
            where.append(" AND r.rating = ?");
            args.add(rating);
        }
        return queryPage(client, where.toString(), args, page, pageSize, true);
    }

    Future<ReviewSummary> summarizeForStorefront(SqlClient client, String tenantId, long spuId) {
        return first(client, """
                SELECT COUNT(*) AS total_cnt,
                       COALESCE(ROUND(AVG(rating) * 100), 0) AS avg_x100,
                       COALESCE(SUM(CASE WHEN rating >= 4 THEN 1 ELSE 0 END), 0) AS positive_cnt
                FROM mall_product_review
                WHERE tenant_id = ? AND spu_id = ? AND status = 'PUBLISHED'
                """, tenantId, spuId).map(row -> {
            if (row == null) {
                return new ReviewSummary(0L, 0, 0L);
            }
            long total = row.getLong("total_cnt");
            int avg = total == 0 ? 0 : row.getInteger("avg_x100");
            long pos = row.getLong("positive_cnt");
            return new ReviewSummary(total, avg, pos);
        });
    }

    Future<PageResult<ProductReview>> listAdmin(SqlClient client, String tenantId, SqlFilterClause merchantFilter,
                                                Long spuId, Long merchantId, ReviewStatus status,
                                                int page, int pageSize) {
        return listAdmin(client, tenantId, merchantFilter, spuId, merchantId, status,
                null, null, null, null, page, pageSize);
    }

    Future<PageResult<ProductReview>> listAdmin(SqlClient client, String tenantId, SqlFilterClause merchantFilter,
                                                Long spuId, Long merchantId, ReviewStatus status,
                                                Integer rating, Boolean replied, Instant from, Instant to,
                                                int page, int pageSize) {
        var where = new StringBuilder(" WHERE r.tenant_id = ?");
        var args = new ArrayList<Object>();
        args.add(tenantId);
        where.append(merchantFilter.sqlFragment());
        args.addAll(merchantFilter.params());
        if (merchantId != null && merchantFilter.sqlFragment().isEmpty()) {
            where.append(" AND r.merchant_id = ?");
            args.add(merchantId);
        }
        if (spuId != null) {
            where.append(" AND r.spu_id = ?");
            args.add(spuId);
        }
        if (status != null) {
            where.append(" AND r.status = ?");
            args.add(status.name());
        }
        if (rating != null) {
            where.append(" AND r.rating = ?");
            args.add(rating);
        }
        if (replied != null) {
            where.append(replied
                    ? " AND r.merchant_reply IS NOT NULL AND TRIM(r.merchant_reply) <> ''"
                    : " AND (r.merchant_reply IS NULL OR TRIM(r.merchant_reply) = '')");
        }
        if (from != null) {
            where.append(" AND r.created_at >= ?");
            args.add(utc(from));
        }
        if (to != null) {
            where.append(" AND r.created_at <= ?");
            args.add(utc(to));
        }
        return queryPage(client, where.toString(), args, page, pageSize, false);
    }

    private Future<PageResult<ProductReview>> queryPage(SqlClient client, String where, List<Object> args,
                                                        int page, int pageSize, boolean maskAnonymous) {
        String countSql = "SELECT COUNT(*) AS cnt FROM mall_product_review r" + where;
        var listArgs = new ArrayList<Object>(args);
        listArgs.add(pageSize);
        listArgs.add((page - 1L) * pageSize);
        String listSql = SELECT_JOINED + where + " ORDER BY r.created_at DESC, r.id DESC LIMIT ? OFFSET ?";
        return first(client, countSql, args.toArray()).compose(countRow -> {
            long total = countRow == null ? 0L : countRow.getLong("cnt");
            if (total == 0L) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
            }
            return query(client, listSql, listArgs.toArray())
                    .map(rs -> new PageResult<>(rows(rs, row -> mapRow(row, maskAnonymous)), total, page, pageSize));
        });
    }

    private static ProductReview mapRow(Row row, boolean maskAnonymous) {
        boolean anon = row.getInteger("is_anonymous") != 0;
        String nickname = (maskAnonymous && anon) ? "匿名用户" : row.getString("member_nickname");
        String avatar = (maskAnonymous && anon) ? null : row.getString("member_avatar_url");
        List<String> images = parseImages(row.getValue("images_json"));
        Instant repliedAt = instant(row, "replied_at");
        return new ProductReview(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("review_no"),
                row.getLong("order_id"),
                row.getString("order_no"),
                row.getLong("order_item_id"),
                row.getLong("member_id"),
                nickname,
                avatar,
                row.getLong("merchant_id"),
                row.getLong("spu_id"),
                row.getString("spu_title"),
                row.getLong("sku_id"),
                row.getString("sku_name"),
                row.getInteger("rating"),
                row.getString("content"),
                images,
                anon,
                row.getInteger("is_auto") != 0,
                ReviewStatus.valueOf(row.getString("status")),
                row.getString("merchant_reply"),
                row.getLong("replied_by"),
                repliedAt,
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static List<String> parseImages(Object val) {
        if (val == null) {
            return List.of();
        }
        JsonArray arr;
        if (val instanceof JsonArray ja) {
            arr = ja;
        } else if (val instanceof String str) {
            arr = str.isBlank() ? new JsonArray() : new JsonArray(str);
        } else if (val instanceof List<?> list) {
            arr = new JsonArray(new ArrayList<>(list));
        } else {
            return List.of();
        }
        var out = new ArrayList<String>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            String s = arr.getString(i);
            if (s != null && !s.isBlank()) {
                out.add(s);
            }
        }
        return List.copyOf(out);
    }
}
