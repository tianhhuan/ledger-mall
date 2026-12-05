package io.ledgermall.core.internal;

import io.ledgermall.core.command.ListShippingTemplatesQuery;
import io.ledgermall.core.command.ShippingTemplateRuleSpec;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ShippingChargeType;
import io.ledgermall.core.model.ShippingTemplate;
import io.ledgermall.core.model.ShippingTemplateDetail;
import io.ledgermall.core.model.ShippingTemplateRule;
import io.ledgermall.core.model.ShippingTemplateStatus;
import io.ledgermall.core.service.SqlMerchantGuard.SqlFilterClause;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import io.vertx.sqlclient.Tuple;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.ledgermall.core.internal.MallSql.*;

final class ShippingTemplateRepository {
    private static final String TEMPLATE_COLUMNS = """
            id, tenant_id, merchant_id, template_code, name, charge_type, free_threshold_cents,
            status, version, created_at, updated_at
            """;

    private static final String RULE_COLUMNS = """
            id, tenant_id, template_id, region_code, first_unit, first_fee_cents,
            extra_unit, extra_fee_cents, created_at, updated_at
            """;

    Future<ShippingTemplate> findById(SqlClient client, String tenantId, long templateId) {
        return first(client, "SELECT " + TEMPLATE_COLUMNS
                        + " FROM mall_shipping_template WHERE tenant_id = ? AND id = ?",
                tenantId, templateId).map(row -> row == null ? null : mapTemplate(row));
    }

    Future<ShippingTemplate> lockById(SqlConnection conn, String tenantId, long templateId) {
        return first(conn, "SELECT " + TEMPLATE_COLUMNS
                        + " FROM mall_shipping_template WHERE tenant_id = ? AND id = ? FOR UPDATE",
                tenantId, templateId).map(row -> row == null ? null : mapTemplate(row));
    }

    Future<ShippingTemplate> insertTemplate(SqlConnection conn, String tenantId, long merchantId, String templateCode,
                                            String name, ShippingChargeType chargeType, long freeThresholdCents) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_shipping_template
                    (tenant_id, merchant_id, template_code, name, charge_type, free_threshold_cents,
                     status, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE', 1, ?, ?)
                """, tenantId, merchantId, templateCode, name, chargeType.name(), freeThresholdCents, now, now)
                .compose(res -> findById(conn, tenantId, insertedId(res)));
    }

    Future<Boolean> updateTemplate(SqlConnection conn, String tenantId, long templateId, String name,
                                   ShippingChargeType chargeType, long freeThresholdCents,
                                   ShippingTemplateStatus status, long expectedVersion) {
        return query(conn, """
                UPDATE mall_shipping_template
                SET name = ?, charge_type = ?, free_threshold_cents = ?, status = ?,
                    version = version + 1, updated_at = ?
                WHERE tenant_id = ? AND id = ? AND version = ?
                """, name, chargeType.name(), freeThresholdCents, status.name(), now(),
                tenantId, templateId, expectedVersion).map(res -> res.rowCount() > 0);
    }

    Future<Void> replaceRules(SqlConnection conn, String tenantId, long templateId,
                              List<ShippingTemplateRuleSpec> rules) {
        return query(conn, "DELETE FROM mall_shipping_template_rule WHERE tenant_id = ? AND template_id = ?",
                tenantId, templateId).compose(ignored -> {
            var now = now();
            Future<Void> chain = Future.succeededFuture();
            for (ShippingTemplateRuleSpec rule : rules) {
                chain = chain.compose(v -> query(conn, """
                        INSERT INTO mall_shipping_template_rule
                            (tenant_id, template_id, region_code, first_unit, first_fee_cents,
                             extra_unit, extra_fee_cents, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, tenantId, templateId, rule.regionCode(), rule.firstUnit(), rule.firstFeeCents(),
                        rule.extraUnit(), rule.extraFeeCents(), now, now).mapEmpty());
            }
            return chain;
        });
    }

    Future<List<ShippingTemplateRule>> findRulesByTemplateId(SqlClient client, String tenantId, long templateId) {
        return query(client, "SELECT " + RULE_COLUMNS
                        + " FROM mall_shipping_template_rule WHERE tenant_id = ? AND template_id = ? ORDER BY id ASC",
                tenantId, templateId).map(rs -> rows(rs, ShippingTemplateRepository::mapRule));
    }

    Future<Map<Long, List<ShippingTemplateRule>>> findRulesByTemplateIds(SqlClient client, String tenantId,
                                                                         List<Long> templateIds) {
        if (templateIds.isEmpty()) {
            return Future.succeededFuture(Map.of());
        }
        String marks = String.join(",", Collections.nCopies(templateIds.size(), "?"));
        var params = new ArrayList<Object>(templateIds.size() + 1);
        params.add(tenantId);
        params.addAll(templateIds);
        return client.preparedQuery("SELECT " + RULE_COLUMNS
                        + " FROM mall_shipping_template_rule WHERE tenant_id = ? AND template_id IN (" + marks
                        + ") ORDER BY id ASC")
                .execute(Tuple.from(params)).map(rs -> {
                    var map = new LinkedHashMap<Long, List<ShippingTemplateRule>>();
                    for (Row row : rs) {
                        ShippingTemplateRule rule = mapRule(row);
                        map.computeIfAbsent(rule.templateId(), ignored -> new ArrayList<>()).add(rule);
                    }
                    return map;
                });
    }

    Future<Map<Long, ShippingTemplateDetail>> findDetailsByIds(SqlClient client, String tenantId,
                                                               Collection<Long> templateIds) {
        if (templateIds == null || templateIds.isEmpty()) {
            return Future.succeededFuture(Map.of());
        }
        List<Long> idList = List.copyOf(templateIds);
        String marks = String.join(",", Collections.nCopies(idList.size(), "?"));
        var params = new ArrayList<Object>(idList.size() + 1);
        params.add(tenantId);
        params.addAll(idList);
        return client.preparedQuery("SELECT " + TEMPLATE_COLUMNS
                        + " FROM mall_shipping_template WHERE tenant_id = ? AND id IN (" + marks + ")")
                .execute(Tuple.from(params)).compose(rs -> {
                    List<ShippingTemplate> templates = rows(rs, ShippingTemplateRepository::mapTemplate);
                    if (templates.isEmpty()) {
                        return Future.succeededFuture(Map.of());
                    }
                    return findRulesByTemplateIds(client, tenantId, idList).map(rulesByTpl -> {
                        var details = new LinkedHashMap<Long, ShippingTemplateDetail>(templates.size());
                        for (ShippingTemplate tpl : templates) {
                            details.put(tpl.id(), new ShippingTemplateDetail(
                                    tpl, rulesByTpl.getOrDefault(tpl.id(), List.of())));
                        }
                        return details;
                    });
                });
    }

    Future<PageResult<ShippingTemplateDetail>> listAdmin(SqlClient client, String tenantId,
                                                         SqlFilterClause scopeFilter,
                                                         ListShippingTemplatesQuery query) {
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
        String countSql = "SELECT COUNT(*) FROM mall_shipping_template" + where;
        int offset = (query.page() - 1) * query.pageSize();
        var dataParams = new ArrayList<Object>(params);
        dataParams.add(query.pageSize());
        dataParams.add(offset);
        String dataSql = "SELECT " + TEMPLATE_COLUMNS + " FROM mall_shipping_template" + where
                + " ORDER BY id DESC LIMIT ? OFFSET ?";
        return client.preparedQuery(countSql).execute(Tuple.from(params)).compose(countRs -> {
            long total = countRs.iterator().next().getLong(0);
            if (total == 0) {
                return Future.succeededFuture(new PageResult<>(List.of(), 0L, query.page(), query.pageSize()));
            }
            return client.preparedQuery(dataSql).execute(Tuple.from(dataParams)).compose(rs -> {
                List<ShippingTemplate> templates = rows(rs, ShippingTemplateRepository::mapTemplate);
                List<Long> ids = templates.stream().map(ShippingTemplate::id).toList();
                return findRulesByTemplateIds(client, tenantId, ids).map(rulesByTpl -> {
                    var details = new ArrayList<ShippingTemplateDetail>(templates.size());
                    for (ShippingTemplate tpl : templates) {
                        details.add(new ShippingTemplateDetail(
                                tpl, rulesByTpl.getOrDefault(tpl.id(), List.of())));
                    }
                    return new PageResult<>(details, total, query.page(), query.pageSize());
                });
            });
        });
    }

    private static ShippingTemplate mapTemplate(Row row) {
        return new ShippingTemplate(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("merchant_id"),
                row.getString("template_code"),
                row.getString("name"),
                ShippingChargeType.valueOf(row.getString("charge_type")),
                row.getLong("free_threshold_cents"),
                ShippingTemplateStatus.valueOf(row.getString("status")),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static ShippingTemplateRule mapRule(Row row) {
        return new ShippingTemplateRule(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("template_id"),
                row.getString("region_code"),
                row.getLong("first_unit"),
                row.getLong("first_fee_cents"),
                row.getLong("extra_unit"),
                row.getLong("extra_fee_cents"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }
}
