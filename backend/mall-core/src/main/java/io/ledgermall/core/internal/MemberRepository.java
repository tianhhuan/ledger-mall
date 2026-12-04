package io.ledgermall.core.internal;

import io.ledgermall.core.command.ListMembersQuery;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.Member;
import io.ledgermall.core.model.MemberStatus;
import io.ledgermall.core.model.PageResult;
import io.vertx.core.Future;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static io.ledgermall.core.internal.MallSql.*;

final class MemberRepository {
    private static final String COLUMNS = """
            id, tenant_id, member_no, mobile, password_hash, nickname, avatar_url,
            status, register_channel, ledger_account_no, token_version, last_login_at,
            version, created_at, updated_at
            """;

    record StoredMember(Member member, String passwordHash) {}

    Future<Member> insert(SqlConnection conn, String tenantId, String memberNo, String mobile,
                          String passwordHash, String nickname, MallChannel channel) {
        var now = now();
        return query(conn, """
                INSERT INTO mall_member
                    (tenant_id, member_no, mobile, password_hash, nickname, status, register_channel,
                     token_version, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, 'ACTIVE', ?, 1, 1, ?, ?)
                """, tenantId, memberNo, mobile, passwordHash, nickname, channel.name(), now, now)
                .compose(res -> findById(conn, tenantId, insertedId(res)));
    }

    Future<StoredMember> findByMobile(SqlClient client, String tenantId, String mobile) {
        return first(client, "SELECT " + COLUMNS + " FROM mall_member WHERE tenant_id = ? AND mobile = ?",
                tenantId, mobile).map(row -> row == null ? null : mapStored(row));
    }

    Future<Member> findById(SqlClient client, String tenantId, long memberId) {
        return first(client, "SELECT " + COLUMNS + " FROM mall_member WHERE tenant_id = ? AND id = ?",
                tenantId, memberId).map(row -> {
            if (row == null) {
                throw new MallException(MallErrorCode.MEMBER_NOT_FOUND, "Member does not exist: " + memberId);
            }
            return mapMember(row);
        });
    }

    Future<Member> touchLastLogin(SqlClient client, String tenantId, long memberId, Instant loginAt) {
        return query(client, """
                UPDATE mall_member
                SET last_login_at = ?, updated_at = ?
                WHERE tenant_id = ? AND id = ?
                """, utc(loginAt), utc(loginAt), tenantId, memberId)
                .compose(ignored -> findById(client, tenantId, memberId));
    }

    Future<PageResult<Member>> list(SqlClient client, String tenantId, ListMembersQuery querySpec) {
        var where = new StringBuilder(" WHERE tenant_id = ?");
        var args = new ArrayList<Object>();
        args.add(tenantId);
        if (querySpec.status() != null) {
            where.append(" AND status = ?");
            args.add(querySpec.status().name());
        }
        if (querySpec.mobile() != null && !querySpec.mobile().isBlank()) {
            where.append(" AND mobile = ?");
            args.add(querySpec.mobile().strip());
        }
        String countSql = "SELECT COUNT(*) AS total FROM mall_member" + where;
        var pageArgs = new ArrayList<Object>(args);
        pageArgs.add(querySpec.pageSize());
        pageArgs.add((querySpec.page() - 1L) * querySpec.pageSize());
        String dataSql = "SELECT " + COLUMNS + " FROM mall_member" + where + " ORDER BY id DESC LIMIT ? OFFSET ?";
        return first(client, countSql, args.toArray()).compose(countRow -> {
            long total = countRow == null ? 0L : countRow.getLong("total");
            return query(client, dataSql, pageArgs.toArray())
                    .map(rs -> new PageResult<>(rows(rs, MemberRepository::mapMember), total,
                            querySpec.page(), querySpec.pageSize()));
        });
    }

    Future<Member> updateStatus(SqlConnection conn, String tenantId, long memberId, MemberStatus targetStatus) {
        return first(conn, "SELECT " + COLUMNS + " FROM mall_member WHERE tenant_id = ? AND id = ? FOR UPDATE",
                tenantId, memberId).compose(row -> {
            if (row == null) {
                throw new MallException(MallErrorCode.MEMBER_NOT_FOUND, "Member does not exist: " + memberId);
            }
            Member current = mapMember(row);
            if (current.status() == targetStatus) {
                return Future.succeededFuture(current);
            }
            boolean bumpTokenVersion = targetStatus == MemberStatus.FROZEN || targetStatus == MemberStatus.DISABLED;
            String sql = bumpTokenVersion
                    ? """
                      UPDATE mall_member
                      SET status = ?, token_version = token_version + 1, version = version + 1, updated_at = ?
                      WHERE tenant_id = ? AND id = ?
                      """
                    : """
                      UPDATE mall_member
                      SET status = ?, version = version + 1, updated_at = ?
                      WHERE tenant_id = ? AND id = ?
                      """;
            return query(conn, sql, targetStatus.name(), now(), tenantId, memberId)
                    .compose(ignored -> findById(conn, tenantId, memberId));
        });
    }

    private static StoredMember mapStored(Row row) {
        return new StoredMember(mapMember(row), row.getString("password_hash"));
    }

    private static Member mapMember(Row row) {
        return new Member(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("member_no"),
                row.getString("mobile"),
                row.getString("nickname"),
                row.getString("avatar_url"),
                MemberStatus.valueOf(row.getString("status")),
                MallChannel.valueOf(row.getString("register_channel")),
                row.getString("ledger_account_no"),
                row.getLong("token_version"),
                instant(row, "last_login_at"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }
}
