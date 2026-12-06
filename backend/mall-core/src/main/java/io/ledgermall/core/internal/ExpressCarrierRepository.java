package io.ledgermall.core.internal;

import io.ledgermall.core.model.ExpressCarrier;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import java.util.ArrayList;
import java.util.List;

import static io.ledgermall.core.internal.MallSql.*;

final class ExpressCarrierRepository {
    Future<List<ExpressCarrier>> listCarriers(SqlClient client, String keyword, boolean showOnly) {
        var sql = new StringBuilder("""
                SELECT id, code, name, requires_phone_tail4, is_show, enabled
                FROM mall_express_carrier
                WHERE enabled = 1
                """);
        var args = new ArrayList<Object>();
        if (showOnly) {
            sql.append(" AND is_show = 1");
        }
        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (code LIKE ? OR name LIKE ?)");
            String pattern = "%" + escapeLike(keyword.strip()) + "%";
            args.add(pattern);
            args.add(pattern);
        }
        sql.append(" ORDER BY requires_phone_tail4 DESC, sort_order DESC, id ASC");
        return query(client, sql.toString(), args.toArray()).map(rs -> rows(rs, ExpressCarrierRepository::mapRow));
    }

    private static ExpressCarrier mapRow(Row row) {
        return new ExpressCarrier(
                row.getLong("id"),
                row.getString("code"),
                row.getString("name"),
                Boolean.TRUE.equals(row.getBoolean("requires_phone_tail4")),
                Boolean.TRUE.equals(row.getBoolean("is_show")),
                Boolean.TRUE.equals(row.getBoolean("enabled")));
    }
}
