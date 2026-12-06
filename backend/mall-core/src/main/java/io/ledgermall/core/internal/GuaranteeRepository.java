package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.GuaranteeService;
import io.ledgermall.core.model.GuaranteeServiceStatus;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.Spu;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import io.vertx.sqlclient.Tuple;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static io.ledgermall.core.internal.MallSql.*;

final class GuaranteeRepository {
    private static final String COLUMNS = """
            id, tenant_id, service_code, name, description, icon, sort_order,
            status, version, created_at, updated_at
            """;

    Future<List<GuaranteeService>> list(SqlClient client, String tenantId, GuaranteeServiceStatus status) {
        if (status == null) {
            return query(client, "SELECT " + COLUMNS + " FROM mall_guarantee_service WHERE tenant_id = ? "
                            + "ORDER BY sort_order ASC, id ASC", tenantId)
                    .map(rs -> rows(rs, GuaranteeRepository::mapRow));
        }
        return query(client, "SELECT " + COLUMNS + " FROM mall_guarantee_service WHERE tenant_id = ? AND status = ? "
                        + "ORDER BY sort_order ASC, id ASC", tenantId, status.name())
                .map(rs -> rows(rs, GuaranteeRepository::mapRow));
    }

    Future<GuaranteeService> findById(SqlClient client, String tenantId, long id) {
        return first(client, "SELECT " + COLUMNS + " FROM mall_guarantee_service WHERE tenant_id = ? AND id = ?",
                tenantId, id).map(row -> row == null ? null : mapRow(row));
    }

    Future<GuaranteeService> lockById(SqlConnection conn, String tenantId, long id) {
        return first(conn,
                "SELECT " + COLUMNS + " FROM mall_guarantee_service WHERE tenant_id = ? AND id = ? FOR UPDATE",
                tenantId, id).map(row -> row == null ? null : mapRow(row));
    }

    Future<GuaranteeService> insert(SqlConnection conn, String tenantId, String serviceCode, String name,
                                    String description, String icon, int sortOrder) {
        var ts = now();
        return query(conn, """
                INSERT INTO mall_guarantee_service
                    (tenant_id, service_code, name, description, icon, sort_order, status, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE', 1, ?, ?)
                """, tenantId, serviceCode, name, description, icon, sortOrder, ts, ts)
                .compose(res -> findById(conn, tenantId, insertedId(res)));
    }

    Future<Boolean> update(SqlConnection conn, String tenantId, long id, String name, String description,
                           String icon, int sortOrder, GuaranteeServiceStatus status, long expectedVersion) {
        return query(conn, """
                UPDATE mall_guarantee_service
                SET name = ?, description = ?, icon = ?, sort_order = ?, status = ?,
                    version = version + 1, updated_at = ?
                WHERE tenant_id = ? AND id = ? AND version = ?
                """, name, description, icon, sortOrder, status.name(), now(), tenantId, id, expectedVersion)
                .map(res -> res.rowCount() > 0);
    }

    Future<Void> replaceSpuGuarantees(SqlConnection conn, String tenantId, long spuId, List<Long> rawIds) {
        List<Long> uniqueIds = normalizeIds(rawIds);
        Future<Void> verifyFuture;
        if (uniqueIds.isEmpty()) {
            verifyFuture = Future.succeededFuture();
        } else {
            String marks = String.join(",", Collections.nCopies(uniqueIds.size(), "?"));
            var args = new ArrayList<Object>(uniqueIds.size() + 1);
            args.add(tenantId);
            args.addAll(uniqueIds);
            verifyFuture = conn.preparedQuery("""
                    SELECT id FROM mall_guarantee_service
                    WHERE tenant_id = ? AND status = 'ACTIVE' AND id IN (%s)
                    """.formatted(marks)).execute(Tuple.from(args)).map(rs -> {
                if (rs.size() != uniqueIds.size()) {
                    throw new MallException(MallErrorCode.GUARANTEE_NOT_FOUND, "guaranteeIds",
                            "One or more guarantee services do not exist or are disabled");
                }
                return null;
            });
        }
        return verifyFuture
                .compose(ignored -> query(conn,
                        "DELETE FROM mall_spu_guarantee WHERE tenant_id = ? AND spu_id = ?",
                        tenantId, spuId).mapEmpty())
                .compose(ignored -> {
                    Future<Void> chain = Future.succeededFuture();
                    var ts = now();
                    for (Long gid : uniqueIds) {
                        chain = chain.compose(v -> query(conn, """
                                INSERT INTO mall_spu_guarantee (tenant_id, spu_id, guarantee_id, created_at)
                                VALUES (?, ?, ?, ?)
                                """, tenantId, spuId, gid, ts).mapEmpty());
                    }
                    return chain;
                });
    }

    Future<Map<Long, List<GuaranteeService>>> findBySpuIds(SqlClient client, String tenantId, List<Long> spuIds) {
        if (spuIds == null || spuIds.isEmpty()) {
            return Future.succeededFuture(Map.of());
        }
        List<Long> unique = normalizeIds(spuIds);
        if (unique.isEmpty()) {
            return Future.succeededFuture(Map.of());
        }
        String marks = String.join(",", Collections.nCopies(unique.size(), "?"));
        var args = new ArrayList<Object>(unique.size() + 1);
        args.add(tenantId);
        args.addAll(unique);
        return client.preparedQuery("""
                SELECT sg.spu_id, g.id, g.tenant_id, g.service_code, g.name, g.description,
                       g.icon, g.sort_order, g.status, g.version, g.created_at, g.updated_at
                FROM mall_spu_guarantee sg
                JOIN mall_guarantee_service g
                  ON g.tenant_id = sg.tenant_id AND g.id = sg.guarantee_id
                WHERE sg.tenant_id = ? AND sg.spu_id IN (%s) AND g.status = 'ACTIVE'
                ORDER BY g.sort_order ASC, g.id ASC
                """.formatted(marks)).execute(Tuple.from(args)).map(rs -> {
            var result = new LinkedHashMap<Long, List<GuaranteeService>>();
            for (Row row : rs) {
                long spuId = row.getLong("spu_id");
                result.computeIfAbsent(spuId, k -> new ArrayList<>()).add(mapRow(row));
            }
            result.replaceAll((k, v) -> List.copyOf(v));
            return result;
        });
    }

    Future<PageResult<Spu>> attachGuarantees(SqlClient client, String tenantId, PageResult<Spu> page) {
        if (page.items().isEmpty()) {
            return Future.succeededFuture(page);
        }
        List<Long> spuIds = page.items().stream().map(Spu::id).toList();
        return findBySpuIds(client, tenantId, spuIds).map(map -> {
            List<Spu> enriched = page.items().stream()
                    .map(spu -> spu.withGuarantees(map.getOrDefault(spu.id(), List.of())))
                    .toList();
            return new PageResult<>(enriched, page.total(), page.page(), page.pageSize());
        });
    }

    Future<Spu> attachGuarantees(SqlClient client, String tenantId, Spu spu) {
        if (spu == null) {
            return Future.succeededFuture(null);
        }
        return findBySpuIds(client, tenantId, List.of(spu.id()))
                .map(map -> spu.withGuarantees(map.getOrDefault(spu.id(), List.of())));
    }

    private static List<Long> normalizeIds(List<Long> rawIds) {
        if (rawIds == null || rawIds.isEmpty()) {
            return List.of();
        }
        var set = new LinkedHashSet<Long>(rawIds.size());
        for (Long id : rawIds) {
            if (id == null || id <= 0) {
                throw new MallException(MallErrorCode.INVALID_ARGUMENT, "guaranteeIds",
                        "guaranteeIds must contain positive IDs");
            }
            set.add(id);
        }
        return List.copyOf(set);
    }

    private static GuaranteeService mapRow(Row row) {
        return new GuaranteeService(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("service_code"),
                row.getString("name"),
                row.getString("description"),
                row.getString("icon"),
                row.getInteger("sort_order"),
                GuaranteeServiceStatus.valueOf(row.getString("status")),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }
}
