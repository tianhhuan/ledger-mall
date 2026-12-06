package io.ledgermall.b2b2c;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.PasswordHasher;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import java.util.Objects;

import static io.ledgermall.b2b2c.B2b2cSql.*;

/**
 * Service handling MERCHANT_PORTAL login/logout, current operator profile, and sub-operator management.
 */
public final class MerchantPortalAuthService {
    private final Pool pool;
    private final PasswordHasher passwordHasher;
    private final MerchantRealmAuthenticator authenticator;
    private final MallLedgerPort ledgerPort;
    private final BizIdGenerator idGenerator;

    public MerchantPortalAuthService(Pool pool,
                                     PasswordHasher passwordHasher,
                                     MerchantRealmAuthenticator authenticator,
                                     MallLedgerPort ledgerPort,
                                     BizIdGenerator idGenerator) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.passwordHasher = Objects.requireNonNull(passwordHasher, "passwordHasher");
        this.authenticator = Objects.requireNonNull(authenticator, "authenticator");
        this.ledgerPort = Objects.requireNonNull(ledgerPort, "ledgerPort");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
    }

    public record LoginResult(MerchantRealmAuthenticator.IssuedToken token, MerchantOperator operator) {}

    public record MeResult(MerchantOperator operator, MerchantView merchant) {}

    public Future<LoginResult> login(String tenantId, String username, String rawPassword) {
        return checked(() -> {
            String tid = requireNonBlank(tenantId, "tenantId", 64);
            String uname = requireNonBlank(username, "username", 64);
            String pwd = requireNonBlank(rawPassword, "password", 128);
            return first(pool, """
                            SELECT op.*, m.status AS merchant_status, p.operate_status AS profile_status
                            FROM mall_merchant_operator op
                            JOIN mall_merchant m ON m.tenant_id = op.tenant_id AND m.id = op.merchant_id
                            LEFT JOIN mall_merchant_profile p ON p.tenant_id = op.tenant_id AND p.merchant_id = op.merchant_id
                            WHERE op.tenant_id = ? AND op.username = ?
                            """, tid, uname)
                    .compose(row -> {
                        if (row == null) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.MERCHANT_AUTH_FAILED, "Invalid merchant credentials"));
                        }
                        String passwordHash = row.getString("password_hash");
                        return passwordHasher.matches(pwd, passwordHash).compose(matched -> {
                            if (!Boolean.TRUE.equals(matched)) {
                                return Future.failedFuture(new B2b2cException(
                                        B2b2cErrorCode.MERCHANT_AUTH_FAILED, "Invalid merchant credentials"));
                            }
                            if (!"ACTIVE".equals(row.getString("status"))) {
                                return Future.failedFuture(new B2b2cException(
                                        B2b2cErrorCode.MERCHANT_FROZEN, "Merchant operator is frozen or disabled"));
                            }
                            String merchantStatus = row.getString("merchant_status");
                            String profileStatus = row.getString("profile_status");
                            if (!"ACTIVE".equals(merchantStatus)
                                    || (profileStatus != null && !"ACTIVE".equals(profileStatus))) {
                                return Future.failedFuture(new B2b2cException(
                                        B2b2cErrorCode.MERCHANT_FROZEN, "Merchant account is frozen or closed"));
                            }
                            MerchantOperator op = mapOperator(row);
                            return query(pool, "UPDATE mall_merchant_operator SET last_login_at = ? WHERE id = ?",
                                            now(), op.id())
                                    .compose(ignored -> findOperatorById(pool, tid, op.id()))
                                    .compose(fresh -> authenticator.issueSession(fresh)
                                            .map(issued -> new LoginResult(issued, fresh)));
                        });
                    });
        });
    }

    public Future<Void> logout(String sessionId) {
        return authenticator.revokeSession(sessionId);
    }

    public Future<MeResult> getMe(MallScope scope, MerchantPrincipal principal) {
        return checked(() -> {
            require(scope != null && principal != null, "principal", "Merchant authentication is required");
            return findOperatorById(pool, scope.tenantId(), principal.operatorId()).compose(op -> {
                if (op == null || op.merchantId() != principal.merchantId()) {
                    return Future.failedFuture(new B2b2cException(
                            B2b2cErrorCode.MERCHANT_OPERATOR_NOT_FOUND, "Operator not found"));
                }
                return MerchantOnboardingService.findMerchantRow(pool, scope.tenantId(), principal.merchantId())
                        .compose(mRow -> {
                            if (mRow == null) {
                                return Future.failedFuture(new B2b2cException(
                                        B2b2cErrorCode.MERCHANT_NOT_FOUND, "Merchant not found"));
                            }
                            return Future.all(
                                            ledgerPort.getAccountBalance(scope,
                                                    new AccountSpec("MERCHANT_SETTLEMENT_PAYABLE",
                                                            principal.merchantId(), "CNY")),
                                            ledgerPort.getAccountBalance(scope,
                                                    new AccountSpec("MERCHANT_DEPOSIT",
                                                            principal.merchantId(), "CNY")))
                                    .map(all -> new MeResult(op, MerchantOnboardingService.mapMerchantView(
                                            mRow, all.resultAt(0), all.resultAt(1))));
                        });
            });
        });
    }

    public Future<MerchantOperator> createOperator(MallScope scope, MerchantPrincipal actor,
                                                   String username, String rawPassword,
                                                   String displayName, String mobile, String roleCodeRaw) {
        return checked(() -> {
            require(scope != null && actor != null, "principal", "Merchant authentication is required");
            if (actor.roleCode() != MerchantRole.OWNER) {
                return Future.failedFuture(new B2b2cException(
                        B2b2cErrorCode.MERCHANT_ROLE_FORBIDDEN, "roleCode",
                        "Only OWNER can create merchant operators"));
            }
            String uname = requireNonBlank(username, "username", 64);
            require(uname.length() >= 3, "username", "username must contain at least 3 characters");
            String pwd = requireNonBlank(rawPassword, "password", 128);
            require(pwd.length() >= 6, "password", "password must contain at least 6 characters");
            String dname = requireNonBlank(displayName, "displayName", 100);
            String normMobile = normalizeOptional(mobile, "mobile", 32);
            String roleStr = requireNonBlank(roleCodeRaw, "roleCode", 24);
            MerchantRole targetRole;
            try {
                targetRole = MerchantRole.valueOf(roleStr);
            } catch (IllegalArgumentException bad) {
                throw new B2b2cException(B2b2cErrorCode.INVALID_ARGUMENT, "roleCode",
                        "Unsupported operator role: " + roleStr);
            }
            if (targetRole == MerchantRole.OWNER) {
                throw new B2b2cException(B2b2cErrorCode.INVALID_ARGUMENT, "roleCode",
                        "Sub-operator role must be OPERATOR or FINANCE");
            }
            String tenantId = scope.tenantId();
            long merchantId = actor.merchantId();
            String operatorNo = idGenerator.nextId("MOP");

            return passwordHasher.hash(pwd).compose(passwordHash ->
                    pool.withTransaction(conn -> query(conn, """
                                    INSERT INTO mall_merchant_operator (
                                        tenant_id, operator_no, merchant_id, username, password_hash,
                                        display_name, mobile, role_code, status, token_version
                                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', 1)
                                    """, tenantId, operatorNo, merchantId, uname, passwordHash,
                                    dname, normMobile, targetRole.name())
                            .recover(cause -> {
                                if (duplicateConstraint(cause, "uk_mall_m_op_username")) {
                                    return Future.failedFuture(new B2b2cException(
                                            B2b2cErrorCode.MERCHANT_USERNAME_EXISTS, "username",
                                            "Operator username already exists: " + uname));
                                }
                                return Future.failedFuture(cause);
                            })
                            .compose(res -> findOperatorById(conn, tenantId, insertedId(res)))));
        });
    }

    public Future<MerchantOperator> updateOperatorStatus(MallScope scope, MerchantPrincipal actor,
                                                         long targetOperatorId, String targetStatus) {
        return checked(() -> {
            require(scope != null && actor != null, "principal", "Merchant authentication is required");
            if (actor.roleCode() != MerchantRole.OWNER) {
                return Future.failedFuture(new B2b2cException(
                        B2b2cErrorCode.MERCHANT_ROLE_FORBIDDEN, "roleCode",
                        "Only OWNER can manage merchant operators"));
            }
            require(targetOperatorId > 0, "operatorId", "operatorId must be positive");
            if (targetOperatorId == actor.operatorId()) {
                return Future.failedFuture(new B2b2cException(
                        B2b2cErrorCode.INVALID_ARGUMENT, "operatorId",
                        "OWNER cannot freeze or disable self"));
            }
            String status = requireNonBlank(targetStatus, "status", 16);
            require("ACTIVE".equals(status) || "FROZEN".equals(status) || "DISABLED".equals(status),
                    "status", "Unsupported operator status: " + status);
            String tenantId = scope.tenantId();
            long merchantId = actor.merchantId();
            boolean kickOut = !"ACTIVE".equals(status);

            return pool.withTransaction(conn -> first(conn,
                            "SELECT * FROM mall_merchant_operator WHERE tenant_id = ? AND id = ? FOR UPDATE",
                            tenantId, targetOperatorId)
                    .compose(row -> {
                        if (row == null || row.getLong("merchant_id") != merchantId) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.MERCHANT_OPERATOR_NOT_FOUND, "operatorId",
                                    "Operator not found: " + targetOperatorId));
                        }
                        long nextTokenVersion = kickOut ? row.getLong("token_version") + 1L : row.getLong("token_version");
                        return query(conn, """
                                        UPDATE mall_merchant_operator
                                        SET status = ?, token_version = ?, version = version + 1
                                        WHERE id = ?
                                        """, status, nextTokenVersion, targetOperatorId)
                                .compose(ignored -> findOperatorById(conn, tenantId, targetOperatorId));
                    }))
                    .compose(updated -> kickOut
                            ? authenticator.revokeAllForOperator(updated.id(), updated.tokenVersion()).map(updated)
                            : Future.succeededFuture(updated));
        });
    }

    private static Future<MerchantOperator> findOperatorById(SqlClient client, String tenantId, long id) {
        return first(client, "SELECT * FROM mall_merchant_operator WHERE tenant_id = ? AND id = ?",
                tenantId, id).map(row -> row == null ? null : mapOperator(row));
    }

    static MerchantOperator mapOperator(Row row) {
        return new MerchantOperator(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("operator_no"),
                row.getLong("merchant_id"),
                row.getString("username"),
                row.getString("display_name"),
                row.getString("mobile"),
                MerchantRole.valueOf(row.getString("role_code")),
                row.getString("status"),
                row.getLong("token_version"),
                instant(row, "last_login_at"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }
}
