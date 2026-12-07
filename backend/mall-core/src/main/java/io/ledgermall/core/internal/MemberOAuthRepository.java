package io.ledgermall.core.internal;

import io.ledgermall.core.model.MemberOAuthBinding;
import io.ledgermall.core.model.OAuthProvider;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import java.util.List;

import static io.ledgermall.core.internal.MallSql.*;

final class MemberOAuthRepository {
    private static final String COLUMNS = """
            id, tenant_id, member_id, provider, app_id, open_id, union_id,
            nickname, avatar_url, created_at, updated_at
            """;

    Future<MemberOAuthBinding> findByProviderOpenId(SqlClient client, String tenantId, OAuthProvider provider,
                                                    String appId, String openId) {
        return first(client, """
                SELECT %s FROM mall_member_oauth_binding
                WHERE tenant_id = ? AND provider = ? AND app_id = ? AND open_id = ?
                """.formatted(COLUMNS), tenantId, provider.name(), appId, openId)
                .map(row -> row == null ? null : mapRow(row));
    }

    Future<List<MemberOAuthBinding>> listByMember(SqlClient client, String tenantId, long memberId) {
        return query(client, """
                SELECT %s FROM mall_member_oauth_binding
                WHERE tenant_id = ? AND member_id = ?
                ORDER BY id DESC
                """.formatted(COLUMNS), tenantId, memberId)
                .map(rs -> rows(rs, MemberOAuthRepository::mapRow));
    }

    Future<String> findOpenIdByMemberAndProvider(SqlClient client, String tenantId, long memberId,
                                                 OAuthProvider provider) {
        return first(client, """
                SELECT open_id FROM mall_member_oauth_binding
                WHERE tenant_id = ? AND member_id = ? AND provider = ?
                ORDER BY id DESC LIMIT 1
                """, tenantId, memberId, provider.name())
                .map(row -> row == null ? null : row.getString("open_id"));
    }

    Future<MemberOAuthBinding> insert(SqlConnection conn, String tenantId, long memberId, OAuthProvider provider,
                                      String appId, String openId, String unionId,
                                      String nickname, String avatarUrl) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_member_oauth_binding
                    (tenant_id, member_id, provider, app_id, open_id, union_id, nickname, avatar_url,
                     created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, tenantId, memberId, provider.name(), appId, openId, unionId, nickname, avatarUrl, now, now)
                .compose(res -> first(conn, "SELECT " + COLUMNS + " FROM mall_member_oauth_binding WHERE id = ?",
                        insertedId(res)))
                .map(MemberOAuthRepository::mapRow);
    }

    Future<Boolean> deleteByMemberAndProvider(SqlConnection conn, String tenantId, long memberId,
                                              OAuthProvider provider) {
        return query(conn, """
                DELETE FROM mall_member_oauth_binding
                WHERE tenant_id = ? AND member_id = ? AND provider = ?
                """, tenantId, memberId, provider.name())
                .map(rs -> rs.rowCount() > 0);
    }

    private static MemberOAuthBinding mapRow(Row row) {
        return new MemberOAuthBinding(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getLong("member_id"),
                OAuthProvider.valueOf(row.getString("provider")),
                row.getString("app_id"),
                row.getString("open_id"),
                row.getString("union_id"),
                row.getString("nickname"),
                row.getString("avatar_url"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }
}
