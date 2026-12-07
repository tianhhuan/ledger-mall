package io.ledgermall.core.internal;

import io.ledgermall.core.command.CreateSkuSpec;
import io.ledgermall.core.command.ListAdminSpusQuery;
import io.ledgermall.core.command.ListStoreSpusQuery;
import io.ledgermall.core.model.AuditStatus;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ProductSearchModels.FacetItem;
import io.ledgermall.core.model.ProductSearchModels.ProductSuggestion;
import io.ledgermall.core.model.ProductSearchModels.SearchFacets;
import io.ledgermall.core.model.SaleStatus;
import io.ledgermall.core.model.SearchProductDocument;
import io.ledgermall.core.model.Sku;
import io.ledgermall.core.model.SkuStatus;
import io.ledgermall.core.model.SkuWithStock;
import io.ledgermall.core.model.Spu;
import io.ledgermall.core.model.SpuSortOrder;
import io.ledgermall.core.model.StoreShop;
import io.ledgermall.core.service.SqlMerchantGuard.SqlFilterClause;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.ledgermall.core.internal.MallSql.*;

final class ProductRepository {
    private static final String SPU_COLUMNS = """
            id, tenant_id, merchant_id, spu_code, category_id, title, subtitle, main_image_url,
            item_type, sale_status, audit_status, audit_remark, audited_by, audited_at,
            min_price_cents, max_price_cents, shipping_template_id, attributes_json,
            version, created_at, updated_at
            """;

    private static final String SPU_COLUMNS_ALIASED = """
            s.id, s.tenant_id, s.merchant_id, s.spu_code, s.category_id, s.title, s.subtitle, s.main_image_url,
            s.item_type, s.sale_status, s.audit_status, s.audit_remark, s.audited_by, s.audited_at,
            s.min_price_cents, s.max_price_cents, s.shipping_template_id, s.attributes_json,
            s.version, s.created_at, s.updated_at
            """;

    private static final String SKU_WITH_STOCK_COLUMNS = """
            s.id, s.tenant_id, s.merchant_id, s.spu_id, s.sku_code, s.sku_name,
            s.spec_json, s.spec_hash, s.sale_price_cents, s.market_price_cents,
            s.cost_price_cents, s.weight_grams, s.warehouse_code, s.status,
            s.version, s.created_at, s.updated_at,
            COALESCE(i.available_qty, 0) AS available_qty,
            COALESCE(i.reserved_qty, 0) AS reserved_qty,
            COALESCE(i.sold_qty, 0) AS sold_qty
            """;

    record MerchantMeta(long id, String status) {}

    record CategoryMeta(long id, String categoryCode, String status) {}

    Future<MerchantMeta> findMerchant(SqlClient client, String tenantId, long merchantId) {
        return first(client, "SELECT id, status FROM mall_merchant WHERE tenant_id = ? AND id = ?",
                tenantId, merchantId)
                .map(row -> row == null ? null : new MerchantMeta(row.getLong("id"), row.getString("status")));
    }

    Future<CategoryMeta> findCategory(SqlClient client, String tenantId, long categoryId) {
        return first(client, "SELECT id, category_code, status FROM mall_category WHERE tenant_id = ? AND id = ?",
                tenantId, categoryId)
                .map(row -> row == null ? null : new CategoryMeta(
                        row.getLong("id"), row.getString("category_code"), row.getString("status")));
    }

    Future<Spu> findSpuById(SqlClient client, String tenantId, long spuId) {
        return first(client, "SELECT " + SPU_COLUMNS + " FROM mall_spu WHERE tenant_id = ? AND id = ?",
                tenantId, spuId).map(row -> row == null ? null : mapSpu(row));
    }

    Future<Spu> lockSpuById(SqlConnection conn, String tenantId, long spuId) {
        return first(conn, "SELECT " + SPU_COLUMNS + " FROM mall_spu WHERE tenant_id = ? AND id = ? FOR UPDATE",
                tenantId, spuId).map(row -> row == null ? null : mapSpu(row));
    }

    Future<Spu> findStoreSpuById(SqlClient client, String tenantId, long spuId) {
        return first(client, "SELECT " + SPU_COLUMNS + " FROM mall_spu WHERE tenant_id = ? AND id = ? "
                        + "AND sale_status = 'ON_SALE' AND audit_status = 'APPROVED'",
                tenantId, spuId).map(row -> row == null ? null : mapSpu(row));
    }

    Future<Spu> insertSpu(SqlConnection conn, String tenantId, long merchantId, String spuCode, long categoryId,
                          String title, String subtitle, String mainImageUrl, ItemType itemType,
                          long minPriceCents, long maxPriceCents, Long shippingTemplateId,
                          Map<String, Object> attributes) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_spu
                    (tenant_id, merchant_id, spu_code, category_id, title, subtitle, main_image_url,
                     item_type, sale_status, audit_status, min_price_cents, max_price_cents,
                     shipping_template_id, attributes_json, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'DRAFT', 'NOT_SUBMITTED', ?, ?, ?, ?, 1, ?, ?)
                """, tenantId, merchantId, spuCode, categoryId, title, subtitle, mainImageUrl,
                itemType.name(), minPriceCents, maxPriceCents, shippingTemplateId,
                encodeJson(attributes), now, now)
                .compose(res -> findSpuById(conn, tenantId, insertedId(res)));
    }

    Future<SkuWithStock> insertSkuWithInventory(SqlConnection conn, String tenantId, long merchantId, long spuId,
                                                String spuCode, CreateSkuSpec spec, String specHash,
                                                String warehouseCode, Long operatorId) {
        var now = now();
        String specJson = encodeJson(spec.spec());
        return query(conn, """
                INSERT INTO mall_sku
                    (tenant_id, merchant_id, spu_id, sku_code, sku_name, spec_json, spec_hash,
                     sale_price_cents, market_price_cents, cost_price_cents, weight_grams,
                     warehouse_code, status, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', 1, ?, ?)
                """, tenantId, merchantId, spuId, spec.skuCode().strip(), spec.skuName().strip(),
                specJson, specHash, spec.salePriceCents(), spec.marketPriceCents(),
                spec.costPriceCents(), spec.weightGrams(), warehouseCode, now, now)
                .compose(res -> {
                    long skuId = insertedId(res);
                    Future<Void> invFuture = query(conn, """
                            INSERT INTO mall_inventory
                                (sku_id, tenant_id, merchant_id, warehouse_code,
                                 available_qty, reserved_qty, sold_qty, version, updated_at)
                            VALUES (?, ?, ?, ?, ?, 0, 0, 1, ?)
                            """, skuId, tenantId, merchantId, warehouseCode, spec.initialStock(), now)
                            .mapEmpty();
                    if (spec.initialStock() > 0) {
                        invFuture = invFuture.compose(ignored -> query(conn, """
                                INSERT INTO mall_inventory_log
                                    (tenant_id, merchant_id, sku_id, change_type, biz_no, idempotency_key,
                                     delta_available, delta_reserved, operator_id, remark, created_at)
                                VALUES (?, ?, ?, 'INIT', ?, ?, ?, 0, ?, 'Initial stock on SKU creation', ?)
                                """, tenantId, merchantId, skuId, spuCode, "INIT:" + skuId,
                                spec.initialStock(), operatorId, now).mapEmpty());
                    }
                    return invFuture.compose(ignored -> findSkuWithStock(conn, tenantId, skuId));
                });
    }

    Future<SkuWithStock> findSkuWithStock(SqlClient client, String tenantId, long skuId) {
        return first(client, """
                SELECT %s
                FROM mall_sku s
                LEFT JOIN mall_inventory i ON i.sku_id = s.id AND i.tenant_id = s.tenant_id
                WHERE s.tenant_id = ? AND s.id = ?
                """.formatted(SKU_WITH_STOCK_COLUMNS), tenantId, skuId)
                .map(row -> row == null ? null : mapSkuWithStock(row));
    }

    Future<List<SkuWithStock>> listSkusWithStock(SqlClient client, String tenantId, long spuId, boolean activeOnly) {
        String sql = """
                SELECT %s
                FROM mall_sku s
                LEFT JOIN mall_inventory i ON i.sku_id = s.id AND i.tenant_id = s.tenant_id
                WHERE s.tenant_id = ? AND s.spu_id = ? %s
                ORDER BY s.id ASC
                """.formatted(SKU_WITH_STOCK_COLUMNS, activeOnly ? "AND s.status = 'ACTIVE'" : "");
        return query(client, sql, tenantId, spuId).map(rs -> rows(rs, ProductRepository::mapSkuWithStock));
    }

    Future<Long> countActiveSkus(SqlClient client, String tenantId, long spuId) {
        return first(client, "SELECT COUNT(*) AS cnt FROM mall_sku WHERE tenant_id = ? AND spu_id = ? AND status = 'ACTIVE'",
                tenantId, spuId).map(row -> row == null ? 0L : row.getLong("cnt"));
    }

    Future<Boolean> updateSpu(SqlConnection conn, String tenantId, long spuId, long categoryId, String title,
                              String subtitle, String mainImageUrl, ItemType itemType, SaleStatus saleStatus,
                              AuditStatus auditStatus, String auditRemark, String auditedBy, Instant auditedAt,
                              Long shippingTemplateId, Map<String, Object> attributes, long expectedVersion) {
        var now = now();
        return query(conn, """
                UPDATE mall_spu
                SET category_id = ?, title = ?, subtitle = ?, main_image_url = ?, item_type = ?,
                    sale_status = ?, audit_status = ?, audit_remark = ?, audited_by = ?, audited_at = ?,
                    shipping_template_id = ?, attributes_json = ?, version = version + 1, updated_at = ?
                WHERE tenant_id = ? AND id = ? AND version = ?
                """, categoryId, title, subtitle, mainImageUrl, itemType.name(),
                saleStatus.name(), auditStatus.name(), auditRemark, auditedBy, utc(auditedAt),
                shippingTemplateId, encodeJson(attributes), now, tenantId, spuId, expectedVersion)
                .map(res -> res.rowCount() > 0);
    }

    Future<Void> refreshPriceRange(SqlConnection conn, String tenantId, long spuId) {
        return first(conn, """
                SELECT COALESCE(MIN(sale_price_cents), 0) AS min_p,
                       COALESCE(MAX(sale_price_cents), 0) AS max_p
                FROM mall_sku
                WHERE tenant_id = ? AND spu_id = ? AND status = 'ACTIVE'
                """, tenantId, spuId).compose(row -> {
            long minP = row.getLong("min_p");
            long maxP = row.getLong("max_p");
            return query(conn, """
                    UPDATE mall_spu
                    SET min_price_cents = ?, max_price_cents = ?, version = version + 1, updated_at = ?
                    WHERE tenant_id = ? AND id = ?
                    """, minP, maxP, now(), tenantId, spuId).mapEmpty();
        });
    }

    Future<Void> updateGovernanceState(SqlConnection conn, String tenantId, long spuId,
                                       SaleStatus saleStatus, AuditStatus auditStatus,
                                       String auditRemark, String auditedBy, Instant auditedAt) {
        var now = now();
        return query(conn, """
                UPDATE mall_spu
                SET sale_status = ?, audit_status = ?, audit_remark = ?, audited_by = ?, audited_at = ?,
                    version = version + 1, updated_at = ?
                WHERE tenant_id = ? AND id = ?
                """, saleStatus.name(), auditStatus.name(), auditRemark, auditedBy, utc(auditedAt),
                now, tenantId, spuId).mapEmpty();
    }

    Future<Void> updateSaleStatus(SqlConnection conn, String tenantId, long spuId, SaleStatus saleStatus) {
        return query(conn, """
                UPDATE mall_spu
                SET sale_status = ?, version = version + 1, updated_at = ?
                WHERE tenant_id = ? AND id = ?
                """, saleStatus.name(), now(), tenantId, spuId).mapEmpty();
    }

    Future<PageResult<Spu>> listAdmin(SqlClient client, String tenantId, SqlFilterClause merchantFilter,
                                      ListAdminSpusQuery spec) {
        var where = new StringBuilder(" WHERE tenant_id = ?");
        var args = new ArrayList<Object>();
        args.add(tenantId);
        where.append(merchantFilter.sqlFragment());
        args.addAll(merchantFilter.params());
        if (spec.merchantId() != null && merchantFilter.sqlFragment().isEmpty()) {
            where.append(" AND merchant_id = ?");
            args.add(spec.merchantId());
        }
        if (spec.saleStatus() != null) {
            where.append(" AND sale_status = ?");
            args.add(spec.saleStatus().name());
        }
        if (spec.auditStatus() != null) {
            where.append(" AND audit_status = ?");
            args.add(spec.auditStatus().name());
        }
        if (spec.categoryId() != null) {
            where.append(" AND category_id = ?");
            args.add(spec.categoryId());
        }
        if (spec.keyword() != null && !spec.keyword().isBlank()) {
            where.append(" AND title LIKE ?");
            args.add("%" + escapeLike(spec.keyword().strip()) + "%");
        }
        return queryPagedSpus(client, where.toString(), args, spec.page(), spec.pageSize());
    }

    Future<PageResult<Spu>> listStorefront(SqlClient client, String tenantId, ListStoreSpusQuery spec) {
        if (spec.categoryId() == null) {
            return executeStorefrontSearch(client, tenantId, null, spec);
        }
        return first(client, """
                SELECT path, status
                FROM mall_category
                WHERE tenant_id = ? AND id = ?
                """, tenantId, spec.categoryId()).compose(catRow -> {
            if (catRow == null || !"ACTIVE".equals(catRow.getString("status"))) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, spec.page(), spec.pageSize()));
            }
            String categoryPath = catRow.getString("path");
            if (categoryPath == null || categoryPath.isBlank()) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, spec.page(), spec.pageSize()));
            }
            return executeStorefrontSearch(client, tenantId, categoryPath, spec);
        });
    }

    private Future<PageResult<Spu>> executeStorefrontSearch(SqlClient client, String tenantId,
                                                            String categoryPath, ListStoreSpusQuery spec) {
        var from = new StringBuilder(" FROM mall_spu s");
        var where = new StringBuilder(
                " WHERE s.tenant_id = ? AND s.sale_status = 'ON_SALE' AND s.audit_status = 'APPROVED'");
        var args = new ArrayList<Object>();
        if (categoryPath != null) {
            from.append(" JOIN mall_category c ON c.id = s.category_id AND c.tenant_id = s.tenant_id");
        }
        if (spec.sortOrder() == SpuSortOrder.SALES_DESC || spec.sortOrder() == SpuSortOrder.COMPREHENSIVE) {
            from.append("""
                     LEFT JOIN (
                        SELECT k.spu_id, COALESCE(SUM(inv.sold_qty), 0) AS total_sold
                        FROM mall_sku k
                        LEFT JOIN mall_inventory inv ON inv.sku_id = k.id AND inv.tenant_id = k.tenant_id
                        WHERE k.tenant_id = ? AND k.status = 'ACTIVE'
                        GROUP BY k.spu_id
                    ) sales ON sales.spu_id = s.id
                    """);
            args.add(tenantId);
        }
        if (spec.sortOrder() == SpuSortOrder.RATING_DESC) {
            from.append("""
                     LEFT JOIN (
                        SELECT r.spu_id, COUNT(*) AS review_cnt, COALESCE(AVG(r.rating), 0) AS avg_rating
                        FROM mall_product_review r
                        WHERE r.tenant_id = ? AND r.status = 'PUBLISHED'
                        GROUP BY r.spu_id
                    ) rev ON rev.spu_id = s.id
                    """);
            args.add(tenantId);
        }
        args.add(tenantId);

        if (categoryPath != null) {
            where.append(" AND c.status = 'ACTIVE' AND c.path LIKE ?");
            args.add(escapeLike(categoryPath) + "%");
        }
        if (spec.merchantId() != null) {
            where.append(" AND s.merchant_id = ?");
            args.add(spec.merchantId());
        }
        if (spec.minPriceCents() != null) {
            where.append(" AND s.min_price_cents >= ?");
            args.add(spec.minPriceCents());
        }
        if (spec.maxPriceCents() != null) {
            where.append(" AND s.min_price_cents <= ?");
            args.add(spec.maxPriceCents());
        }
        if (spec.guaranteeIds() != null && !spec.guaranteeIds().isEmpty()) {
            String marks = String.join(",", Collections.nCopies(spec.guaranteeIds().size(), "?"));
            where.append("""
                     AND EXISTS (
                        SELECT 1 FROM mall_spu_guarantee sg
                        WHERE sg.tenant_id = s.tenant_id AND sg.spu_id = s.id
                          AND sg.guarantee_id IN (%s)
                    )
                    """.formatted(marks));
            args.addAll(spec.guaranteeIds());
        }
        if (spec.keyword() != null && !spec.keyword().isBlank()) {
            String pattern = "%" + escapeLike(spec.keyword().strip()) + "%";
            where.append(" AND (s.title LIKE ? OR s.subtitle LIKE ?)");
            args.add(pattern);
            args.add(pattern);
        }

        String orderBy = switch (spec.sortOrder()) {
            case COMPREHENSIVE -> " ORDER BY COALESCE(sales.total_sold, 0) DESC, s.id DESC";
            case PRICE_ASC -> " ORDER BY s.min_price_cents ASC, s.id DESC";
            case PRICE_DESC -> " ORDER BY s.min_price_cents DESC, s.id DESC";
            case SALES_DESC -> " ORDER BY COALESCE(sales.total_sold, 0) DESC, s.id DESC";
            case RATING_DESC -> " ORDER BY COALESCE(rev.avg_rating, 0) DESC, COALESCE(rev.review_cnt, 0) DESC, s.id DESC";
            case NEWEST -> " ORDER BY s.id DESC";
        };

        String countSql = "SELECT COUNT(*) AS total" + from + where;
        var pageArgs = new ArrayList<Object>(args);
        pageArgs.add(spec.pageSize());
        pageArgs.add((spec.page() - 1L) * spec.pageSize());
        String dataSql = "SELECT " + SPU_COLUMNS_ALIASED + from + where + orderBy + " LIMIT ? OFFSET ?";
        return first(client, countSql, args.toArray()).compose(countRow -> {
            long total = countRow == null ? 0L : countRow.getLong("total");
            if (total == 0L) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, spec.page(), spec.pageSize()));
            }
            return query(client, dataSql, pageArgs.toArray())
                    .map(rs -> new PageResult<>(rows(rs, ProductRepository::mapSpu), total, spec.page(), spec.pageSize()));
        });
    }

    Future<List<ProductSuggestion>> suggestStorefront(SqlClient client, String tenantId, String keyword, int limit) {
        if (keyword == null || keyword.isBlank()) {
            return Future.succeededFuture(List.of());
        }
        String pattern = "%" + escapeLike(keyword.strip()) + "%";
        int safeLimit = Math.max(1, Math.min(20, limit));
        return query(client, """
                SELECT s.id, s.title, s.min_price_cents, s.main_image_url
                FROM mall_spu s
                WHERE s.tenant_id = ? AND s.sale_status = 'ON_SALE' AND s.audit_status = 'APPROVED'
                  AND (s.title LIKE ? OR s.subtitle LIKE ?)
                ORDER BY s.id DESC
                LIMIT ?
                """, tenantId, pattern, pattern, safeLimit)
                .map(rs -> rows(rs, row -> new ProductSuggestion(
                        row.getLong("id"),
                        row.getString("title"),
                        row.getLong("min_price_cents"),
                        row.getString("main_image_url"))));
    }

    Future<SearchFacets> computeStoreFacets(SqlClient client, String tenantId, ListStoreSpusQuery spec) {
        var catWhere = new StringBuilder(
                " WHERE s.tenant_id = ? AND s.sale_status = 'ON_SALE' AND s.audit_status = 'APPROVED' AND c.status = 'ACTIVE'");
        var args = new ArrayList<Object>();
        args.add(tenantId);
        if (spec.keyword() != null && !spec.keyword().isBlank()) {
            String pattern = "%" + escapeLike(spec.keyword().strip()) + "%";
            catWhere.append(" AND (s.title LIKE ? OR s.subtitle LIKE ?)");
            args.add(pattern);
            args.add(pattern);
        }
        if (spec.minPriceCents() != null) {
            catWhere.append(" AND s.min_price_cents >= ?");
            args.add(spec.minPriceCents());
        }
        if (spec.maxPriceCents() != null) {
            catWhere.append(" AND s.min_price_cents <= ?");
            args.add(spec.maxPriceCents());
        }

        Future<List<FacetItem>> catFuture = query(client, """
                SELECT c.id, c.name, COUNT(DISTINCT s.id) AS cnt
                FROM mall_spu s
                JOIN mall_category c ON c.id = s.category_id AND c.tenant_id = s.tenant_id
                """ + catWhere + " GROUP BY c.id, c.name ORDER BY cnt DESC, c.id ASC LIMIT 30", args.toArray())
                .map(rs -> rows(rs, r -> new FacetItem(r.getLong("id"), r.getString("name"), r.getLong("cnt"))));

        var mchWhere = new StringBuilder(
                " WHERE s.tenant_id = ? AND s.sale_status = 'ON_SALE' AND s.audit_status = 'APPROVED'");
        var mchArgs = new ArrayList<Object>();
        mchArgs.add(tenantId);
        if (spec.keyword() != null && !spec.keyword().isBlank()) {
            String pattern = "%" + escapeLike(spec.keyword().strip()) + "%";
            mchWhere.append(" AND (s.title LIKE ? OR s.subtitle LIKE ?)");
            mchArgs.add(pattern);
            mchArgs.add(pattern);
        }
        Future<List<FacetItem>> mchFuture = query(client, """
                SELECT m.id, m.merchant_name AS name, COUNT(DISTINCT s.id) AS cnt
                FROM mall_spu s
                JOIN mall_merchant m ON m.id = s.merchant_id AND m.tenant_id = s.tenant_id
                """ + mchWhere + " GROUP BY m.id, m.merchant_name ORDER BY cnt DESC, m.id ASC LIMIT 30", mchArgs.toArray())
                .map(rs -> rows(rs, r -> new FacetItem(r.getLong("id"), r.getString("name"), r.getLong("cnt"))));

        Future<List<FacetItem>> gFuture = query(client, """
                SELECT gs.id, gs.name, COUNT(DISTINCT sg.spu_id) AS cnt
                FROM mall_spu_guarantee sg
                JOIN mall_guarantee_service gs ON gs.id = sg.guarantee_id AND gs.tenant_id = sg.tenant_id
                JOIN mall_spu s ON s.id = sg.spu_id AND s.tenant_id = sg.tenant_id
                WHERE s.tenant_id = ? AND s.sale_status = 'ON_SALE' AND s.audit_status = 'APPROVED'
                  AND gs.status = 'ACTIVE'
                GROUP BY gs.id, gs.name
                ORDER BY cnt DESC, gs.id ASC
                LIMIT 30
                """, tenantId)
                .map(rs -> rows(rs, r -> new FacetItem(r.getLong("id"), r.getString("name"), r.getLong("cnt"))));

        return Future.all(catFuture, mchFuture, gFuture)
                .map(all -> new SearchFacets(all.resultAt(0), all.resultAt(1), all.resultAt(2)));
    }

    Future<Long> countAllSpus(SqlClient client, String tenantId) {
        return first(client, "SELECT COUNT(*) AS cnt FROM mall_spu WHERE tenant_id = ?", tenantId)
                .map(row -> row == null ? 0L : row.getLong("cnt"));
    }

    Future<List<SearchProductDocument>> loadSearchDocumentsBySpuIds(SqlClient client, String tenantId, List<Long> spuIds) {
        if (spuIds == null || spuIds.isEmpty()) {
            return Future.succeededFuture(List.of());
        }
        String marks = String.join(",", Collections.nCopies(spuIds.size(), "?"));
        var args = new ArrayList<Object>(spuIds.size() + 1);
        args.add(tenantId);
        args.addAll(spuIds);
        return query(client, """
                SELECT s.id, s.tenant_id, s.merchant_id, COALESCE(m.merchant_name, '') AS merchant_name,
                       s.spu_code, s.category_id, COALESCE(c.path, '') AS category_path,
                       COALESCE(c.name, '') AS category_name, COALESCE(c.status, 'ACTIVE') AS category_status,
                       s.title, s.subtitle, s.main_image_url, s.item_type, s.sale_status, s.audit_status,
                       s.min_price_cents, s.max_price_cents, s.version, s.created_at, s.updated_at,
                       COALESCE(sales.total_sold, 0) AS sales_count,
                       COALESCE(rev.review_cnt, 0) AS review_count,
                       COALESCE(rev.avg_rating_x100, 0) AS rating_avg_x100
                FROM mall_spu s
                LEFT JOIN mall_merchant m ON m.id = s.merchant_id AND m.tenant_id = s.tenant_id
                LEFT JOIN mall_category c ON c.id = s.category_id AND c.tenant_id = s.tenant_id
                LEFT JOIN (
                    SELECT k.spu_id, COALESCE(SUM(inv.sold_qty), 0) AS total_sold
                    FROM mall_sku k
                    LEFT JOIN mall_inventory inv ON inv.sku_id = k.id AND inv.tenant_id = k.tenant_id
                    WHERE k.tenant_id = ? AND k.status = 'ACTIVE'
                    GROUP BY k.spu_id
                ) sales ON sales.spu_id = s.id
                LEFT JOIN (
                    SELECT r.spu_id, COUNT(*) AS review_cnt, CAST(ROUND(AVG(r.rating) * 100) AS SIGNED) AS avg_rating_x100
                    FROM mall_product_review r
                    WHERE r.tenant_id = ? AND r.status = 'PUBLISHED'
                    GROUP BY r.spu_id
                ) rev ON rev.spu_id = s.id
                WHERE s.tenant_id = ? AND s.id IN (%s)
                ORDER BY s.id ASC
                """.formatted(marks), prependTenantArgs(tenantId, args))
                .compose(rs -> hydrateSearchDocGuarantees(client, tenantId, rs));
    }

    Future<List<SearchProductDocument>> loadSearchDocumentBatch(SqlClient client, String tenantId,
                                                                long afterSpuId, int limit) {
        int safeLimit = Math.max(1, Math.min(500, limit));
        return query(client, """
                SELECT s.id, s.tenant_id, s.merchant_id, COALESCE(m.merchant_name, '') AS merchant_name,
                       s.spu_code, s.category_id, COALESCE(c.path, '') AS category_path,
                       COALESCE(c.name, '') AS category_name, COALESCE(c.status, 'ACTIVE') AS category_status,
                       s.title, s.subtitle, s.main_image_url, s.item_type, s.sale_status, s.audit_status,
                       s.min_price_cents, s.max_price_cents, s.version, s.created_at, s.updated_at,
                       COALESCE(sales.total_sold, 0) AS sales_count,
                       COALESCE(rev.review_cnt, 0) AS review_count,
                       COALESCE(rev.avg_rating_x100, 0) AS rating_avg_x100
                FROM mall_spu s
                LEFT JOIN mall_merchant m ON m.id = s.merchant_id AND m.tenant_id = s.tenant_id
                LEFT JOIN mall_category c ON c.id = s.category_id AND c.tenant_id = s.tenant_id
                LEFT JOIN (
                    SELECT k.spu_id, COALESCE(SUM(inv.sold_qty), 0) AS total_sold
                    FROM mall_sku k
                    LEFT JOIN mall_inventory inv ON inv.sku_id = k.id AND inv.tenant_id = k.tenant_id
                    WHERE k.tenant_id = ? AND k.status = 'ACTIVE'
                    GROUP BY k.spu_id
                ) sales ON sales.spu_id = s.id
                LEFT JOIN (
                    SELECT r.spu_id, COUNT(*) AS review_cnt, CAST(ROUND(AVG(r.rating) * 100) AS SIGNED) AS avg_rating_x100
                    FROM mall_product_review r
                    WHERE r.tenant_id = ? AND r.status = 'PUBLISHED'
                    GROUP BY r.spu_id
                ) rev ON rev.spu_id = s.id
                WHERE s.tenant_id = ? AND s.id > ?
                ORDER BY s.id ASC
                LIMIT ?
                """, tenantId, tenantId, tenantId, afterSpuId, safeLimit)
                .compose(rs -> hydrateSearchDocGuarantees(client, tenantId, rs));
    }

    private static Object[] prependTenantArgs(String tenantId, List<Object> rest) {
        var all = new ArrayList<Object>(rest.size() + 2);
        all.add(tenantId);
        all.add(tenantId);
        all.addAll(rest);
        return all.toArray();
    }

    private Future<List<SearchProductDocument>> hydrateSearchDocGuarantees(
            SqlClient client, String tenantId, io.vertx.sqlclient.RowSet<Row> rs) {
        if (rs.size() == 0) {
            return Future.succeededFuture(List.of());
        }
        var spuIds = new ArrayList<Long>(rs.size());
        var rawRows = new ArrayList<Row>(rs.size());
        for (Row row : rs) {
            rawRows.add(row);
            spuIds.add(row.getLong("id"));
        }
        String marks = String.join(",", Collections.nCopies(spuIds.size(), "?"));
        var gArgs = new ArrayList<Object>(spuIds.size() + 1);
        gArgs.add(tenantId);
        gArgs.addAll(spuIds);
        return query(client, """
                SELECT sg.spu_id, gs.id AS guarantee_id, gs.name AS guarantee_name
                FROM mall_spu_guarantee sg
                JOIN mall_guarantee_service gs ON gs.id = sg.guarantee_id AND gs.tenant_id = sg.tenant_id
                WHERE sg.tenant_id = ? AND gs.status = 'ACTIVE' AND sg.spu_id IN (%s)
                ORDER BY gs.sort_order ASC, gs.id ASC
                """.formatted(marks), gArgs.toArray()).map(gRows -> {
            Map<Long, List<Long>> gIdsMap = new LinkedHashMap<>();
            Map<Long, List<String>> gNamesMap = new LinkedHashMap<>();
            for (Row gr : gRows) {
                long spuId = gr.getLong("spu_id");
                gIdsMap.computeIfAbsent(spuId, k -> new ArrayList<>()).add(gr.getLong("guarantee_id"));
                gNamesMap.computeIfAbsent(spuId, k -> new ArrayList<>()).add(gr.getString("guarantee_name"));
            }
            var docs = new ArrayList<SearchProductDocument>(rawRows.size());
            for (Row row : rawRows) {
                long spuId = row.getLong("id");
                long categoryId = row.getLong("category_id");
                List<Long> categoryIds = parseCategoryPathIds(row.getString("category_path"), categoryId);
                Instant createdAt = instant(row, "created_at");
                Instant updatedAt = instant(row, "updated_at");
                docs.add(new SearchProductDocument(
                        spuId,
                        row.getString("tenant_id"),
                        row.getLong("merchant_id"),
                        row.getString("merchant_name"),
                        row.getString("spu_code"),
                        categoryId,
                        categoryIds,
                        row.getString("category_name"),
                        row.getString("title"),
                        row.getString("subtitle"),
                        row.getString("main_image_url"),
                        ItemType.valueOf(row.getString("item_type")),
                        SaleStatus.valueOf(row.getString("sale_status")),
                        AuditStatus.valueOf(row.getString("audit_status")),
                        row.getLong("min_price_cents"),
                        row.getLong("max_price_cents"),
                        row.getLong("sales_count"),
                        row.getLong("review_count"),
                        ((Number) row.getValue("rating_avg_x100")).intValue(),
                        gIdsMap.getOrDefault(spuId, List.of()),
                        gNamesMap.getOrDefault(spuId, List.of()),
                        row.getLong("version"),
                        createdAt == null ? 0L : createdAt.toEpochMilli(),
                        updatedAt == null ? 0L : updatedAt.toEpochMilli()));
            }
            return docs;
        });
    }

    private static List<Long> parseCategoryPathIds(String path, long selfCategoryId) {
        var ids = new ArrayList<Long>();
        if (path != null && !path.isBlank()) {
            for (String part : path.split("/")) {
                if (!part.isBlank()) {
                    try {
                        long id = Long.parseLong(part.strip());
                        if (id > 0 && !ids.contains(id)) {
                            ids.add(id);
                        }
                    } catch (NumberFormatException ignored) {
                        // ignore non-numeric segments
                    }
                }
            }
        }
        if (!ids.contains(selfCategoryId)) {
            ids.add(selfCategoryId);
        }
        return ids;
    }

    Future<StoreShop> findStoreShop(SqlClient client, String tenantId, long merchantId) {
        return first(client, """
                SELECT m.id, m.merchant_code, m.merchant_name, m.merchant_type, m.status,
                       m.logo_url, m.banner_url, m.shop_description,
                       (SELECT COUNT(*) FROM mall_spu sp
                        WHERE sp.tenant_id = m.tenant_id AND sp.merchant_id = m.id
                          AND sp.sale_status = 'ON_SALE' AND sp.audit_status = 'APPROVED') AS on_sale_spu_count,
                       (SELECT COALESCE(SUM(inv.sold_qty), 0)
                        FROM mall_sku sk
                        JOIN mall_spu sp ON sp.id = sk.spu_id AND sp.tenant_id = sk.tenant_id
                        LEFT JOIN mall_inventory inv ON inv.sku_id = sk.id AND inv.tenant_id = sk.tenant_id
                        WHERE sk.tenant_id = m.tenant_id AND sk.merchant_id = m.id
                          AND sp.sale_status = 'ON_SALE' AND sp.audit_status = 'APPROVED') AS total_sold_qty
                FROM mall_merchant m
                WHERE m.tenant_id = ? AND m.id = ?
                """, tenantId, merchantId).map(row -> {
            if (row == null) {
                return null;
            }
            return new StoreShop(
                    row.getLong("id"),
                    row.getString("merchant_code"),
                    row.getString("merchant_name"),
                    row.getString("merchant_type"),
                    row.getString("status"),
                    row.getString("logo_url"),
                    row.getString("banner_url"),
                    row.getString("shop_description"),
                    row.getLong("on_sale_spu_count"),
                    row.getLong("total_sold_qty"));
        });
    }

    private Future<PageResult<Spu>> queryPagedSpus(SqlClient client, String where, List<Object> args,
                                                   int page, int pageSize) {
        String countSql = "SELECT COUNT(*) AS total FROM mall_spu" + where;
        var pageArgs = new ArrayList<Object>(args);
        pageArgs.add(pageSize);
        pageArgs.add((page - 1L) * pageSize);
        String dataSql = "SELECT " + SPU_COLUMNS + " FROM mall_spu" + where + " ORDER BY id DESC LIMIT ? OFFSET ?";
        return first(client, countSql, args.toArray()).compose(countRow -> {
            long total = countRow == null ? 0L : countRow.getLong("total");
            return query(client, dataSql, pageArgs.toArray())
                    .map(rs -> new PageResult<>(rows(rs, ProductRepository::mapSpu), total, page, pageSize));
        });
    }

    static Spu mapSpu(Row row) {
        return new Spu(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("merchant_id"),
                row.getString("spu_code"),
                row.getLong("category_id"),
                row.getString("title"),
                row.getString("subtitle"),
                row.getString("main_image_url"),
                ItemType.valueOf(row.getString("item_type")),
                SaleStatus.valueOf(row.getString("sale_status")),
                AuditStatus.valueOf(row.getString("audit_status")),
                row.getString("audit_remark"),
                row.getString("audited_by"),
                instant(row, "audited_at"),
                row.getLong("min_price_cents"),
                row.getLong("max_price_cents"),
                row.getLong("shipping_template_id"),
                jsonMap(row, "attributes_json"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static SkuWithStock mapSkuWithStock(Row row) {
        Sku sku = new Sku(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("merchant_id"),
                row.getLong("spu_id"),
                row.getString("sku_code"),
                row.getString("sku_name"),
                jsonMap(row, "spec_json"),
                row.getString("spec_hash"),
                row.getLong("sale_price_cents"),
                row.getLong("market_price_cents"),
                row.getLong("cost_price_cents"),
                row.getInteger("weight_grams"),
                row.getString("warehouse_code"),
                SkuStatus.valueOf(row.getString("status")),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
        return new SkuWithStock(
                sku,
                row.getLong("available_qty"),
                row.getLong("reserved_qty"),
                row.getLong("sold_qty"));
    }
}
