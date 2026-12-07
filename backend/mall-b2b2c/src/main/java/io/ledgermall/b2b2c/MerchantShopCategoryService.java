package io.ledgermall.b2b2c;

import io.ledgermall.core.model.AuditStatus;
import io.ledgermall.core.model.GuaranteeService;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.SaleStatus;
import io.ledgermall.core.model.Spu;
import io.ledgermall.core.model.SpuSortOrder;
import io.ledgermall.core.service.GuaranteeCatalogService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static io.ledgermall.b2b2c.B2b2cSql.*;

/**
 * B2B2C exclusive service managing two-level merchant shop custom categories ({@code mall_merchant_category}),
 * normalized SPU category associations ({@code mall_merchant_spu_category}), and storefront category filtering.
 */
public final class MerchantShopCategoryService {
    private final Pool pool;
    private final GuaranteeCatalogService guaranteeCatalogService;

    public MerchantShopCategoryService(Pool pool, GuaranteeCatalogService guaranteeCatalogService) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.guaranteeCatalogService = Objects.requireNonNull(guaranteeCatalogService, "guaranteeCatalogService");
    }

    public Future<List<ShopCategoryTreeNode>> listTree(MallScope scope, long merchantId, boolean activeOnly) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(merchantId > 0L, "merchantId", "merchantId must be positive");
            return queryTree(pool, scope.tenantId(), merchantId, activeOnly);
        });
    }

    public Future<ShopCategory> createCategory(MallScope scope, long merchantId, Long parentId,
                                               String name, int sortOrder) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(merchantId > 0L, "merchantId", "merchantId must be positive");
            String normName = requireNonBlank(name, "name", 100);
            long effectiveParentId = parentId == null ? 0L : parentId;
            require(effectiveParentId >= 0L, "parentId", "parentId must be >= 0");
            String tenantId = scope.tenantId();

            return pool.withTransaction(conn -> {
                Future<Integer> levelFuture;
                if (effectiveParentId == 0L) {
                    levelFuture = Future.succeededFuture(1);
                } else {
                    levelFuture = first(conn, """
                                    SELECT id, merchant_id, level
                                    FROM mall_merchant_category
                                    WHERE tenant_id = ? AND id = ?
                                    FOR UPDATE
                                    """, tenantId, effectiveParentId)
                            .map(parentRow -> {
                                if (parentRow == null || parentRow.getLong("merchant_id") != merchantId) {
                                    throw new B2b2cException(B2b2cErrorCode.SHOP_CATEGORY_NOT_FOUND, "parentId",
                                            "Parent shop category not found: " + effectiveParentId);
                                }
                                int parentLevel = parentRow.getInteger("level");
                                if (parentLevel != 1) {
                                    throw new B2b2cException(B2b2cErrorCode.SHOP_CATEGORY_DEPTH_EXCEEDED, "parentId",
                                            "Shop custom categories support at most 2 levels");
                                }
                                return 2;
                            });
                }
                return levelFuture.compose(level -> {
                    var ts = now();
                    return query(conn, """
                                    INSERT INTO mall_merchant_category (
                                        tenant_id, merchant_id, parent_id, name, level, sort_order,
                                        status, version, created_at, updated_at
                                    ) VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE', 1, ?, ?)
                                    """, tenantId, merchantId, effectiveParentId, normName, level, sortOrder, ts, ts)
                            .compose(res -> first(conn, """
                                    SELECT * FROM mall_merchant_category WHERE tenant_id = ? AND id = ?
                                    """, tenantId, insertedId(res)))
                            .map(MerchantShopCategoryService::mapCategory);
                });
            });
        });
    }

    public Future<ShopCategory> updateCategory(MallScope scope, long merchantId, long categoryId,
                                               String name, int sortOrder, String status, long expectedVersion) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(merchantId > 0L, "merchantId", "merchantId must be positive");
            require(categoryId > 0L, "id", "id must be positive");
            String normName = requireNonBlank(name, "name", 100);
            String normStatus = requireNonBlank(status, "status", 16);
            require("ACTIVE".equals(normStatus) || "DISABLED".equals(normStatus),
                    "status", "status must be ACTIVE or DISABLED");
            require(expectedVersion >= 1L, "version", "version must be >= 1");
            String tenantId = scope.tenantId();

            return pool.withTransaction(conn -> first(conn, """
                            SELECT * FROM mall_merchant_category
                            WHERE tenant_id = ? AND id = ? FOR UPDATE
                            """, tenantId, categoryId)
                    .compose(row -> {
                        if (row == null || row.getLong("merchant_id") != merchantId) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.SHOP_CATEGORY_NOT_FOUND, "id",
                                    "Shop category not found: " + categoryId));
                        }
                        return query(conn, """
                                        UPDATE mall_merchant_category
                                        SET name = ?, sort_order = ?, status = ?, version = version + 1, updated_at = ?
                                        WHERE tenant_id = ? AND id = ? AND merchant_id = ? AND version = ?
                                        """, normName, sortOrder, normStatus, now(),
                                tenantId, categoryId, merchantId, expectedVersion)
                                .compose(res -> {
                                    if (res.rowCount() == 0) {
                                        return Future.failedFuture(new B2b2cException(
                                                B2b2cErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                                "Shop category version mismatch"));
                                    }
                                    return first(conn,
                                            "SELECT * FROM mall_merchant_category WHERE tenant_id = ? AND id = ?",
                                            tenantId, categoryId).map(MerchantShopCategoryService::mapCategory);
                                });
                    }));
        });
    }

    public Future<List<ShopCategoryTreeNode>> bindSpuCategories(MallScope scope, long merchantId,
                                                                long spuId, List<Long> rawCategoryIds) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(merchantId > 0L, "merchantId", "merchantId must be positive");
            require(spuId > 0L, "spuId", "spuId must be positive");
            List<Long> uniqueIds = normalizeIds(rawCategoryIds);
            String tenantId = scope.tenantId();

            return pool.withTransaction(conn -> first(conn, """
                            SELECT id, merchant_id FROM mall_spu WHERE tenant_id = ? AND id = ? FOR UPDATE
                            """, tenantId, spuId)
                    .compose(spuRow -> {
                        if (spuRow == null) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.CATEGORY_NOT_FOUND, "spuId", "SPU not found: " + spuId));
                        }
                        if (spuRow.getLong("merchant_id") != merchantId) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.MERCHANT_SCOPE_DENIED, "spuId",
                                    "SPU does not belong to merchant " + merchantId));
                        }
                        Future<Void> verifyFuture;
                        if (uniqueIds.isEmpty()) {
                            verifyFuture = Future.succeededFuture();
                        } else {
                            String marks = String.join(",", Collections.nCopies(uniqueIds.size(), "?"));
                            var args = new ArrayList<Object>(uniqueIds.size() + 2);
                            args.add(tenantId);
                            args.add(merchantId);
                            args.addAll(uniqueIds);
                            verifyFuture = conn.preparedQuery("""
                                    SELECT id FROM mall_merchant_category
                                    WHERE tenant_id = ? AND merchant_id = ? AND status = 'ACTIVE' AND id IN (%s)
                                    """.formatted(marks)).execute(Tuple.from(args)).map(rs -> {
                                if (rs.size() != uniqueIds.size()) {
                                    throw new B2b2cException(B2b2cErrorCode.SHOP_CATEGORY_NOT_FOUND,
                                            "merchantCategoryIds",
                                            "One or more shop categories do not exist or are disabled");
                                }
                                return null;
                            });
                        }
                        return verifyFuture
                                .compose(ignored -> query(conn, """
                                        DELETE FROM mall_merchant_spu_category
                                        WHERE tenant_id = ? AND merchant_id = ? AND spu_id = ?
                                        """, tenantId, merchantId, spuId).mapEmpty())
                                .compose(ignored -> {
                                    Future<Void> chain = Future.succeededFuture();
                                    var ts = now();
                                    for (Long catId : uniqueIds) {
                                        chain = chain.compose(v -> query(conn, """
                                                INSERT INTO mall_merchant_spu_category
                                                    (tenant_id, merchant_id, spu_id, merchant_category_id, created_at)
                                                VALUES (?, ?, ?, ?, ?)
                                                """, tenantId, merchantId, spuId, catId, ts).mapEmpty());
                                    }
                                    return chain;
                                })
                                .compose(ignored -> queryTree(conn, tenantId, merchantId, false));
                    }));
        });
    }

    public Future<PageResult<Spu>> listPublicShopSpus(MallScope scope, long merchantId, Long merchantCategoryId,
                                                      String keyword, SpuSortOrder sortOrder,
                                                      int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(merchantId > 0L, "merchantId", "merchantId must be positive");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            SpuSortOrder effectiveSort = sortOrder == null ? SpuSortOrder.NEWEST : sortOrder;
            String tenantId = scope.tenantId();

            Future<List<Long>> categoryFilterFuture;
            if (merchantCategoryId == null) {
                categoryFilterFuture = Future.succeededFuture(null);
            } else {
                categoryFilterFuture = query(pool, """
                                SELECT id
                                FROM mall_merchant_category
                                WHERE tenant_id = ? AND merchant_id = ? AND status = 'ACTIVE'
                                  AND (id = ? OR parent_id = ?)
                                """, tenantId, merchantId, merchantCategoryId, merchantCategoryId)
                        .map(rs -> rows(rs, row -> row.getLong("id")));
            }

            return categoryFilterFuture.compose(matchedCategoryIds -> {
                if (matchedCategoryIds != null && matchedCategoryIds.isEmpty()) {
                    return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
                }
                var from = new StringBuilder(" FROM mall_spu s");
                var where = new StringBuilder(
                        " WHERE s.tenant_id = ? AND s.merchant_id = ? "
                                + "AND s.sale_status = 'ON_SALE' AND s.audit_status = 'APPROVED'");
                var args = new ArrayList<Object>();
                if (effectiveSort == SpuSortOrder.SALES_DESC) {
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
                args.add(tenantId);
                args.add(merchantId);

                if (matchedCategoryIds != null) {
                    String marks = String.join(",", Collections.nCopies(matchedCategoryIds.size(), "?"));
                    where.append("""
                             AND EXISTS (
                                SELECT 1 FROM mall_merchant_spu_category msc
                                WHERE msc.tenant_id = s.tenant_id
                                  AND msc.merchant_id = s.merchant_id
                                  AND msc.spu_id = s.id
                                  AND msc.merchant_category_id IN (%s)
                            )
                            """.formatted(marks));
                    args.addAll(matchedCategoryIds);
                }
                if (keyword != null && !keyword.isBlank()) {
                    String pattern = "%" + keyword.strip().replace("\\", "\\\\")
                            .replace("%", "\\%").replace("_", "\\_") + "%";
                    where.append(" AND (s.title LIKE ? OR s.subtitle LIKE ?)");
                    args.add(pattern);
                    args.add(pattern);
                }
                String orderBy = switch (effectiveSort) {
                    case PRICE_ASC -> " ORDER BY s.min_price_cents ASC, s.id DESC";
                    case PRICE_DESC -> " ORDER BY s.min_price_cents DESC, s.id DESC";
                    case SALES_DESC -> " ORDER BY COALESCE(sales.total_sold, 0) DESC, s.id DESC";
                    case COMPREHENSIVE, NEWEST, RATING_DESC -> " ORDER BY s.id DESC";
                };
                String countSql = "SELECT COUNT(*) AS cnt" + from + where;
                var pageArgs = new ArrayList<Object>(args);
                pageArgs.add(pageSize);
                pageArgs.add((page - 1L) * pageSize);
                String dataSql = """
                        SELECT s.id, s.tenant_id, s.merchant_id, s.spu_code, s.category_id, s.title, s.subtitle,
                               s.main_image_url, s.item_type, s.sale_status, s.audit_status, s.audit_remark,
                               s.audited_by, s.audited_at, s.min_price_cents, s.max_price_cents,
                               s.shipping_template_id, s.attributes_json, s.version, s.created_at, s.updated_at
                        """ + from + where + orderBy + " LIMIT ? OFFSET ?";
                return pool.preparedQuery(countSql).execute(Tuple.from(args)).compose(cntRs -> {
                    long total = cntRs.size() == 0 ? 0L : cntRs.iterator().next().getLong("cnt");
                    if (total == 0L) {
                        return Future.succeededFuture(new PageResult<>(List.of(), 0L, page, pageSize));
                    }
                    return pool.preparedQuery(dataSql).execute(Tuple.from(pageArgs)).compose(rs -> {
                        List<Spu> spus = rows(rs, MerchantShopCategoryService::mapSpu);
                        List<Long> spuIds = spus.stream().map(Spu::id).toList();
                        return guaranteeCatalogService.listGuaranteesBySpuIds(tenantId, spuIds).map(gMap -> {
                            List<Spu> enriched = spus.stream()
                                    .map(s -> s.withGuarantees(gMap.getOrDefault(s.id(), List.of())))
                                    .toList();
                            return new PageResult<>(enriched, total, page, pageSize);
                        });
                    });
                });
            });
        });
    }

    private static Future<List<ShopCategoryTreeNode>> queryTree(SqlClient client, String tenantId,
                                                                long merchantId, boolean activeOnly) {
        String sql = activeOnly
                ? """
                    SELECT * FROM mall_merchant_category
                    WHERE tenant_id = ? AND merchant_id = ? AND status = 'ACTIVE'
                    ORDER BY level ASC, sort_order ASC, id ASC
                    """
                : """
                    SELECT * FROM mall_merchant_category
                    WHERE tenant_id = ? AND merchant_id = ?
                    ORDER BY level ASC, sort_order ASC, id ASC
                    """;
        return query(client, sql, tenantId, merchantId).map(rs -> {
            List<ShopCategory> all = rows(rs, MerchantShopCategoryService::mapCategory);
            Map<Long, List<ShopCategoryTreeNode>> childrenByParent = new LinkedHashMap<>();
            var roots = new ArrayList<ShopCategory>();
            for (ShopCategory c : all) {
                if (c.level() == 1 || c.parentId() == 0L) {
                    roots.add(c);
                } else {
                    childrenByParent.computeIfAbsent(c.parentId(), k -> new ArrayList<>())
                            .add(new ShopCategoryTreeNode(c, List.of()));
                }
            }
            var tree = new ArrayList<ShopCategoryTreeNode>(roots.size());
            for (ShopCategory root : roots) {
                List<ShopCategoryTreeNode> children = childrenByParent.getOrDefault(root.id(), List.of());
                tree.add(new ShopCategoryTreeNode(root, List.copyOf(children)));
            }
            return List.copyOf(tree);
        });
    }

    private static List<Long> normalizeIds(List<Long> rawIds) {
        if (rawIds == null || rawIds.isEmpty()) {
            return List.of();
        }
        var set = new LinkedHashSet<Long>(rawIds.size());
        for (Long id : rawIds) {
            if (id == null || id <= 0L) {
                throw new B2b2cException(B2b2cErrorCode.INVALID_ARGUMENT, "merchantCategoryIds",
                        "merchantCategoryIds must contain positive IDs");
            }
            set.add(id);
        }
        return List.copyOf(set);
    }

    private static ShopCategory mapCategory(Row row) {
        return new ShopCategory(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("merchant_id"),
                row.getLong("parent_id"),
                row.getString("name"),
                row.getInteger("level"),
                row.getInteger("sort_order"),
                row.getString("status"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static Spu mapSpu(Row row) {
        Object attrVal = row.getValue("attributes_json");
        Map<String, Object> attrs = null;
        if (attrVal instanceof JsonObject jo) {
            attrs = jo.getMap();
        } else if (attrVal instanceof String s && !s.isBlank()) {
            attrs = new JsonObject(s).getMap();
        }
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
                attrs,
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"),
                List.of());
    }

    public record ShopCategory(
            long id,
            String tenantId,
            long merchantId,
            long parentId,
            String name,
            int level,
            int sortOrder,
            String status,
            long version,
            Instant createdAt,
            Instant updatedAt) {}

    public record ShopCategoryTreeNode(
            ShopCategory category,
            List<ShopCategoryTreeNode> children) {}
}
