package io.ledgermall.b2b2c;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.b2b2c.MerchantPayoutAccount.ChannelType;
import io.ledgermall.b2b2c.MerchantPayoutAccount.DecryptedAccount;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import static io.ledgermall.b2b2c.B2b2cSql.*;

/**
 * Self-service CRUD and AES-GCM persistence for merchant multi-channel payout accounts
 * ({@code BANK_CARD}, {@code WECHAT_TRANSFER}, {@code ALIPAY_TRANSFER}).
 */
public final class MerchantPayoutAccountService {
    private static final String PREFIX = "MPA";

    private final Pool pool;
    private final BankAccountCipher cipher;
    private final BizIdGenerator idGenerator;

    public MerchantPayoutAccountService(Pool pool, BankAccountCipher cipher, BizIdGenerator idGenerator) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.cipher = Objects.requireNonNull(cipher, "cipher");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
    }

    public Future<List<MerchantPayoutAccount>> listAccounts(MallScope scope, MerchantPrincipal actor) {
        return checked(() -> {
            require(scope != null && actor != null, "principal", "Merchant authentication is required");
            requireFinanceRole(actor);
            return query(pool, """
                    SELECT * FROM mall_merchant_payout_account
                    WHERE tenant_id = ? AND merchant_id = ?
                    ORDER BY is_default DESC, id DESC
                    """, scope.tenantId(), actor.merchantId())
                    .map(rs -> rows(rs, MerchantPayoutAccountService::mapRow));
        });
    }

    public Future<MerchantPayoutAccount> createAccount(MallScope scope, MerchantPrincipal actor,
                                                       ChannelType channelType,
                                                       String accountName,
                                                       String accountHolder,
                                                       String accountIdentifier,
                                                       JsonObject extraMeta,
                                                       boolean isDefault) {
        return checked(() -> {
            require(scope != null && actor != null, "principal", "Merchant authentication is required");
            requireFinanceRole(actor);
            require(channelType != null, "channelType", "channelType is required");
            String name = requireNonBlank(accountName, "accountName", 128);
            String holder = requireNonBlank(accountHolder, "accountHolder", 128);
            String plain = requireNonBlank(accountIdentifier, "accountIdentifier", 256);
            String masked = maskIdentifier(channelType, plain);
            String encrypted = cipher.encrypt(plain);
            String extraJson = extraMeta == null ? null : extraMeta.encode();
            String accountNo = idGenerator.nextId(PREFIX);
            String tenantId = scope.tenantId();
            long merchantId = actor.merchantId();
            LocalDateTime now = now();

            return pool.withTransaction(tx -> {
                Future<Void> prep = isDefault
                        ? query(tx, """
                            UPDATE mall_merchant_payout_account
                            SET is_default = 0, updated_at = ?
                            WHERE tenant_id = ? AND merchant_id = ? AND is_default = 1
                            """, now, tenantId, merchantId).mapEmpty()
                        : Future.succeededFuture();
                return prep.compose(ignored -> query(tx, """
                        INSERT INTO mall_merchant_payout_account (
                            tenant_id, account_no, merchant_id, channel_type, account_name,
                            account_holder, account_identifier_masked, account_identifier_cipher,
                            extra_meta_json, is_default, status, version, created_at, updated_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', 1, ?, ?)
                        """, tenantId, accountNo, merchantId, channelType.name(), name,
                        holder, masked, encrypted, extraJson, isDefault ? 1 : 0, now, now))
                        .compose(ignored -> requireAccountRow(tx, tenantId, merchantId, accountNo))
                        .map(MerchantPayoutAccountService::mapRow);
            });
        });
    }

    public Future<MerchantPayoutAccount> updateAccount(MallScope scope, MerchantPrincipal actor,
                                                       String accountNo,
                                                       String accountName,
                                                       String accountHolder,
                                                       String accountIdentifier,
                                                       JsonObject extraMeta,
                                                       long expectedVersion) {
        return checked(() -> {
            require(scope != null && actor != null, "principal", "Merchant authentication is required");
            requireFinanceRole(actor);
            String accNo = requireNonBlank(accountNo, "accountNo", 64);
            String name = requireNonBlank(accountName, "accountName", 128);
            String holder = requireNonBlank(accountHolder, "accountHolder", 128);
            require(expectedVersion >= 1, "version", "version must be positive");
            String tenantId = scope.tenantId();
            long merchantId = actor.merchantId();

            return pool.withTransaction(tx -> requireAccountRow(tx, tenantId, merchantId, accNo)
                    .compose(existing -> {
                        if (existing.getLong("version") != expectedVersion) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                    "Payout account version conflict"));
                        }
                        ChannelType ct = ChannelType.valueOf(existing.getString("channel_type"));
                        String masked = existing.getString("account_identifier_masked");
                        String encrypted = existing.getString("account_identifier_cipher");
                        if (accountIdentifier != null && !accountIdentifier.isBlank()) {
                            String plain = requireNonBlank(accountIdentifier, "accountIdentifier", 256);
                            masked = maskIdentifier(ct, plain);
                            encrypted = cipher.encrypt(plain);
                        }
                        String extraJson = extraMeta == null
                                ? existing.getString("extra_meta_json")
                                : extraMeta.encode();
                        LocalDateTime now = now();
                        return query(tx, """
                                UPDATE mall_merchant_payout_account
                                SET account_name = ?, account_holder = ?,
                                    account_identifier_masked = ?, account_identifier_cipher = ?,
                                    extra_meta_json = ?, version = version + 1, updated_at = ?
                                WHERE id = ? AND version = ?
                                """, name, holder, masked, encrypted, extraJson, now,
                                existing.getLong("id"), expectedVersion)
                                .compose(res -> {
                                    if (res.rowCount() == 0) {
                                        return Future.failedFuture(new B2b2cException(
                                                B2b2cErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                                "Payout account version conflict"));
                                    }
                                    return requireAccountRow(tx, tenantId, merchantId, accNo)
                                            .map(MerchantPayoutAccountService::mapRow);
                                });
                    }));
        });
    }

    public Future<MerchantPayoutAccount> disableAccount(MallScope scope, MerchantPrincipal actor, String accountNo) {
        return checked(() -> {
            require(scope != null && actor != null, "principal", "Merchant authentication is required");
            requireFinanceRole(actor);
            String accNo = requireNonBlank(accountNo, "accountNo", 64);
            String tenantId = scope.tenantId();
            long merchantId = actor.merchantId();
            return pool.withTransaction(tx -> requireAccountRow(tx, tenantId, merchantId, accNo)
                    .compose(existing -> query(tx, """
                            UPDATE mall_merchant_payout_account
                            SET status = 'DISABLED', is_default = 0, version = version + 1, updated_at = ?
                            WHERE id = ?
                            """, now(), existing.getLong("id")))
                    .compose(ignored -> requireAccountRow(tx, tenantId, merchantId, accNo)
                            .map(MerchantPayoutAccountService::mapRow)));
        });
    }

    public Future<MerchantPayoutAccount> setDefaultAccount(MallScope scope, MerchantPrincipal actor, String accountNo) {
        return checked(() -> {
            require(scope != null && actor != null, "principal", "Merchant authentication is required");
            requireFinanceRole(actor);
            String accNo = requireNonBlank(accountNo, "accountNo", 64);
            String tenantId = scope.tenantId();
            long merchantId = actor.merchantId();
            LocalDateTime now = now();
            return pool.withTransaction(tx -> requireAccountRow(tx, tenantId, merchantId, accNo)
                    .compose(existing -> {
                        if (!"ACTIVE".equals(existing.getString("status"))) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.CONFLICT, "status",
                                    "Disabled payout account cannot be set as default"));
                        }
                        return query(tx, """
                                UPDATE mall_merchant_payout_account
                                SET is_default = 0, updated_at = ?
                                WHERE tenant_id = ? AND merchant_id = ? AND is_default = 1
                                """, now, tenantId, merchantId)
                                .compose(ignored -> query(tx, """
                                        UPDATE mall_merchant_payout_account
                                        SET is_default = 1, version = version + 1, updated_at = ?
                                        WHERE id = ?
                                        """, now, existing.getLong("id")));
                    })
                    .compose(ignored -> requireAccountRow(tx, tenantId, merchantId, accNo)
                            .map(MerchantPayoutAccountService::mapRow)));
        });
    }

    /**
     * Resolves an active payout account (by explicit {@code accountNo}, or the merchant's default active account)
     * and returns its metadata plus ciphertext-decrypted plain identifier for withdrawal creation.
     */
    Future<DecryptedAccount> resolveForWithdrawal(SqlClient client, String tenantId,
                                                  long merchantId, String optionalAccountNo) {
        Future<Row> rowFuture;
        if (optionalAccountNo != null && !optionalAccountNo.isBlank()) {
            rowFuture = first(client, """
                    SELECT * FROM mall_merchant_payout_account
                    WHERE tenant_id = ? AND merchant_id = ? AND account_no = ?
                    """, tenantId, merchantId, optionalAccountNo.strip());
        } else {
            rowFuture = first(client, """
                    SELECT * FROM mall_merchant_payout_account
                    WHERE tenant_id = ? AND merchant_id = ? AND status = 'ACTIVE' AND is_default = 1
                    ORDER BY id DESC LIMIT 1
                    """, tenantId, merchantId);
        }
        return rowFuture.compose(row -> {
            if (row == null) {
                if (optionalAccountNo != null && !optionalAccountNo.isBlank()) {
                    return Future.failedFuture(new B2b2cException(
                            B2b2cErrorCode.PAYOUT_ACCOUNT_NOT_FOUND, "payoutAccountNo",
                            "Payout account not found: " + optionalAccountNo));
                }
                return Future.succeededFuture(null);
            }
            if (!"ACTIVE".equals(row.getString("status"))) {
                return Future.failedFuture(new B2b2cException(
                        B2b2cErrorCode.CONFLICT, "payoutAccountNo",
                        "Payout account is disabled: " + row.getString("account_no")));
            }
            MerchantPayoutAccount acc = mapRow(row);
            String plain = cipher.decrypt(row.getString("account_identifier_cipher"));
            return Future.succeededFuture(new DecryptedAccount(acc, plain));
        });
    }

    Future<MerchantPayoutAccount> findByAccountNo(SqlClient client, String tenantId, String accountNo) {
        if (accountNo == null || accountNo.isBlank()) {
            return Future.succeededFuture(null);
        }
        return first(client, """
                SELECT * FROM mall_merchant_payout_account
                WHERE tenant_id = ? AND account_no = ?
                """, tenantId, accountNo.strip())
                .map(row -> row == null ? null : mapRow(row));
    }

    private static Future<Row> requireAccountRow(SqlClient client, String tenantId, long merchantId, String accountNo) {
        return first(client, """
                SELECT * FROM mall_merchant_payout_account
                WHERE tenant_id = ? AND merchant_id = ? AND account_no = ?
                """, tenantId, merchantId, accountNo)
                .compose(row -> row == null
                        ? Future.failedFuture(new B2b2cException(
                                B2b2cErrorCode.PAYOUT_ACCOUNT_NOT_FOUND, "accountNo",
                                "Payout account not found: " + accountNo))
                        : Future.succeededFuture(row));
    }

    private static void requireFinanceRole(MerchantPrincipal actor) {
        if (actor.roleCode() != MerchantRole.OWNER && actor.roleCode() != MerchantRole.FINANCE) {
            throw new B2b2cException(B2b2cErrorCode.MERCHANT_ROLE_FORBIDDEN, "roleCode",
                    "Only OWNER or FINANCE can manage payout accounts");
        }
    }

    static String maskIdentifier(ChannelType channelType, String plain) {
        if (channelType == ChannelType.BANK_CARD) {
            return BankAccountCipher.mask(plain);
        }
        String trimmed = plain.strip();
        int at = trimmed.indexOf('@');
        if (at > 1) {
            String local = trimmed.substring(0, at);
            String domain = trimmed.substring(at);
            String prefix = local.length() <= 2 ? local.substring(0, 1) : local.substring(0, 2);
            return prefix + "***" + domain;
        }
        if (trimmed.length() <= 6) {
            return "****";
        }
        return trimmed.substring(0, 4) + "****" + trimmed.substring(trimmed.length() - 4);
    }

    private static MerchantPayoutAccount mapRow(Row row) {
        Object extra = row.getValue("extra_meta_json");
        String extraJson = extra == null ? null : extra.toString();
        return new MerchantPayoutAccount(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("account_no"),
                row.getLong("merchant_id"),
                row.getString("channel_type"),
                row.getString("account_name"),
                row.getString("account_holder"),
                row.getString("account_identifier_masked"),
                extraJson,
                Boolean.TRUE.equals(row.getBoolean("is_default"))
                        || Integer.valueOf(1).equals(row.getInteger("is_default")),
                row.getString("status"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }
}
