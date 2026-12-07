package io.ledgermall.b2b2c;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.b2b2c.MerchantApplication.ApplicationResult;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.MallLedgerPort.LedgerAccountBalance;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.PasswordHasher;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.SqlClient;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

import static io.ledgermall.b2b2c.B2b2cSql.*;

/**
 * Service handling third-party merchant onboarding applications, review approval/rejection,
 * profile governance, freeze/unfreeze synchronization, and commission policy updates.
 */
public final class MerchantOnboardingService {
    public static final String TOPIC_MERCHANT_APPROVED = "mall.merchant.approved";
    public static final String TOPIC_MERCHANT_REJECTED = "mall.merchant.rejected";

    private final Pool pool;
    private final PasswordHasher passwordHasher;
    private final BankAccountCipher bankAccountCipher;
    private final MallLedgerPort ledgerPort;
    private final MallOutboxPort outboxPort;
    private final MerchantRealmAuthenticator authenticator;
    private final BizIdGenerator idGenerator;

    public MerchantOnboardingService(Pool pool,
                                     PasswordHasher passwordHasher,
                                     BankAccountCipher bankAccountCipher,
                                     MallLedgerPort ledgerPort,
                                     MallOutboxPort outboxPort,
                                     MerchantRealmAuthenticator authenticator,
                                     BizIdGenerator idGenerator) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.passwordHasher = Objects.requireNonNull(passwordHasher, "passwordHasher");
        this.bankAccountCipher = Objects.requireNonNull(bankAccountCipher, "bankAccountCipher");
        this.ledgerPort = Objects.requireNonNull(ledgerPort, "ledgerPort");
        this.outboxPort = Objects.requireNonNull(outboxPort, "outboxPort");
        this.authenticator = Objects.requireNonNull(authenticator, "authenticator");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
    }

    public record SubmitApplicationCommand(
            String idempotencyKey,
            String merchantCode,
            String merchantName,
            String businessLicenseNo,
            String contactName,
            String contactMobile,
            String settlementBankName,
            String settlementBankAccountHolder,
            String settlementBankAccountNo,
            String ownerUsername,
            String ownerPassword,
            Integer requestedCommissionBps) {}

    public Future<ApplicationResult> submitApplication(MallScope scope, SubmitApplicationCommand cmd) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(cmd != null, "command", "command is required");
            String tenantId = scope.tenantId();
            String idemKey = requireNonBlank(cmd.idempotencyKey(), "idempotencyKey", 128);
            String merchantCode = requireNonBlank(cmd.merchantCode(), "merchantCode", 64);
            String merchantName = requireNonBlank(cmd.merchantName(), "merchantName", 128);
            String licenseNo = requireNonBlank(cmd.businessLicenseNo(), "businessLicenseNo", 64);
            String contactName = requireNonBlank(cmd.contactName(), "contactName", 64);
            String contactMobile = requireNonBlank(cmd.contactMobile(), "contactMobile", 32);
            String bankName = requireNonBlank(cmd.settlementBankName(), "settlementBankName", 128);
            String bankHolder = requireNonBlank(cmd.settlementBankAccountHolder(), "settlementBankAccountHolder", 128);
            String bankAccountNo = requireNonBlank(cmd.settlementBankAccountNo(), "settlementBankAccountNo", 32);
            require(bankAccountNo.length() >= 8, "settlementBankAccountNo",
                    "settlementBankAccountNo must contain at least 8 characters");
            String ownerUsername = requireNonBlank(cmd.ownerUsername(), "ownerUsername", 64);
            require(ownerUsername.length() >= 3, "ownerUsername", "ownerUsername must contain at least 3 characters");
            String ownerPassword = requireNonBlank(cmd.ownerPassword(), "ownerPassword", 128);
            require(ownerPassword.length() >= 6, "ownerPassword", "ownerPassword must contain at least 6 characters");
            int requestedBps = cmd.requestedCommissionBps() == null ? 500 : cmd.requestedCommissionBps();
            require(requestedBps >= 0 && requestedBps <= 5000, "requestedCommissionBps",
                    "requestedCommissionBps must be between 0 and 5000");

            return findApplicationByIdemKey(pool, tenantId, idemKey).compose(existing -> {
                if (existing != null) {
                    return Future.succeededFuture(new ApplicationResult(existing, true));
                }
                String bankMasked = BankAccountCipher.mask(bankAccountNo);
                String bankCipher = bankAccountCipher.encrypt(bankAccountNo);
                return passwordHasher.hash(ownerPassword).compose(passwordHash ->
                        precheckConflicts(tenantId, merchantCode, licenseNo, ownerUsername).compose(ignored -> {
                            String appNo = idGenerator.nextId("MAPP");
                            return pool.withTransaction(conn -> query(conn, """
                                            INSERT INTO mall_merchant_application (
                                                tenant_id, application_no, idempotency_key, merchant_code, merchant_name,
                                                business_license_no, contact_name, contact_mobile,
                                                settlement_bank_name, settlement_bank_account_holder,
                                                settlement_bank_account_masked, settlement_bank_account_cipher,
                                                owner_username, owner_password_hash, requested_commission_bps, status
                                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'SUBMITTED')
                                            """,
                                            tenantId, appNo, idemKey, merchantCode, merchantName,
                                            licenseNo, contactName, contactMobile,
                                            bankName, bankHolder, bankMasked, bankCipher,
                                            ownerUsername, passwordHash, requestedBps)
                                    .recover(cause -> {
                                        if (duplicateConstraint(cause, "uk_mall_m_app_idem")) {
                                            return Future.failedFuture(new DuplicateAppIdemSignal());
                                        }
                                        return Future.failedFuture(cause);
                                    })
                                    .compose(res -> findApplicationById(conn, tenantId, insertedId(res)))
                                    .map(app -> new ApplicationResult(app, false)))
                                    .recover(cause -> {
                                        if (cause instanceof DuplicateAppIdemSignal) {
                                            return findApplicationByIdemKey(pool, tenantId, idemKey).compose(replayed -> {
                                                if (replayed == null) {
                                                    return Future.failedFuture(new B2b2cException(
                                                            B2b2cErrorCode.CONFLICT, "idempotencyKey",
                                                            "Concurrent application conflict"));
                                                }
                                                return Future.succeededFuture(new ApplicationResult(replayed, true));
                                            });
                                        }
                                        return Future.failedFuture(cause);
                                    });
                        }));
            });
        });
    }

    private Future<Void> precheckConflicts(String tenantId, String merchantCode, String licenseNo, String username) {
        return first(pool, "SELECT id FROM mall_merchant WHERE tenant_id = ? AND merchant_code = ?",
                tenantId, merchantCode).compose(mRow -> {
            if (mRow != null) {
                return Future.failedFuture(new B2b2cException(
                        B2b2cErrorCode.MERCHANT_CODE_EXISTS, "merchantCode",
                        "Merchant code already exists: " + merchantCode));
            }
            return first(pool, "SELECT merchant_id FROM mall_merchant_profile WHERE tenant_id = ? AND business_license_no = ?",
                    tenantId, licenseNo);
        }).compose(lRow -> {
            if (lRow != null) {
                return Future.failedFuture(new B2b2cException(
                        B2b2cErrorCode.MERCHANT_LICENSE_EXISTS, "businessLicenseNo",
                        "Business license already registered: " + licenseNo));
            }
            return first(pool, "SELECT id FROM mall_merchant_operator WHERE tenant_id = ? AND username = ?",
                    tenantId, username);
        }).compose(uRow -> {
            if (uRow != null) {
                return Future.failedFuture(new B2b2cException(
                        B2b2cErrorCode.MERCHANT_USERNAME_EXISTS, "ownerUsername",
                        "Merchant operator username already exists: " + username));
            }
            return Future.succeededFuture();
        });
    }

    public Future<PageResult<MerchantApplication>> listApplications(MallScope scope, String status, int page, int pageSize) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            String normalizedStatus = normalizeOptional(status, "status", 24);
            String where = normalizedStatus == null
                    ? "WHERE tenant_id = ?"
                    : "WHERE tenant_id = ? AND status = ?";
            Object[] countArgs = normalizedStatus == null
                    ? new Object[]{scope.tenantId()}
                    : new Object[]{scope.tenantId(), normalizedStatus};
            return first(pool, "SELECT COUNT(*) AS cnt FROM mall_merchant_application " + where, countArgs)
                    .compose(countRow -> {
                        long total = countRow == null ? 0L : countRow.getLong("cnt");
                        int offset = (page - 1) * pageSize;
                        Object[] listArgs = normalizedStatus == null
                                ? new Object[]{scope.tenantId(), pageSize, offset}
                                : new Object[]{scope.tenantId(), normalizedStatus, pageSize, offset};
                        return query(pool, "SELECT * FROM mall_merchant_application " + where
                                        + " ORDER BY id DESC LIMIT ? OFFSET ?", listArgs)
                                .map(rs -> new PageResult<>(rows(rs, MerchantOnboardingService::mapApplication),
                                        total, page, pageSize));
                    });
        });
    }

    public Future<MerchantApplication> reviewApplication(MallScope scope, String applicationNo, String decision,
                                                         Integer overrideCommissionBps, String reviewRemark) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            String appNo = requireNonBlank(applicationNo, "applicationNo", 64);
            String dec = requireNonBlank(decision, "decision", 16);
            require("APPROVE".equals(dec) || "REJECT".equals(dec), "decision",
                    "decision must be APPROVE or REJECT");
            if (overrideCommissionBps != null) {
                require(overrideCommissionBps >= 0 && overrideCommissionBps <= 5000,
                        "overrideCommissionBps", "overrideCommissionBps must be between 0 and 5000");
            }
            String remark = normalizeOptional(reviewRemark, "reviewRemark", 500);
            String tenantId = scope.tenantId();
            LocalDateTime nowTime = now();

            return pool.withTransaction(conn -> first(conn,
                            "SELECT * FROM mall_merchant_application WHERE tenant_id = ? AND application_no = ? FOR UPDATE",
                            tenantId, appNo)
                    .compose(row -> {
                        if (row == null) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.MERCHANT_APPLICATION_NOT_FOUND, "applicationNo",
                                    "Application not found: " + appNo));
                        }
                        if (!"SUBMITTED".equals(row.getString("status"))) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.APPLICATION_STATE_CONFLICT, "status",
                                    "Application is already reviewed: " + row.getString("status")));
                        }
                        long appId = row.getLong("id");
                        if ("REJECT".equals(dec)) {
                            String merchantCode = row.getString("merchant_code");
                            String merchantName = row.getString("merchant_name");
                            return query(conn, """
                                            UPDATE mall_merchant_application
                                            SET status = 'REJECTED', reviewed_by = ?, reviewed_at = ?,
                                                review_remark = ?, version = version + 1
                                            WHERE id = ?
                                            """, scope.operatorId(), nowTime, remark, appId)
                                    .compose(ignored -> {
                                        JsonObject payload = new JsonObject()
                                                .put("tenantId", tenantId)
                                                .put("applicationNo", appNo)
                                                .put("merchantCode", merchantCode)
                                                .put("merchantName", merchantName);
                                        if (remark != null) {
                                            payload.put("remark", remark);
                                        }
                                        return outboxPort.publish(conn, TOPIC_MERCHANT_REJECTED,
                                                "MERCHANT_REJECTED:" + appNo, payload.encode(), Instant.now());
                                    })
                                    .compose(ignored -> findApplicationById(conn, tenantId, appId));
                        }

                        int effectiveBps = overrideCommissionBps != null
                                ? overrideCommissionBps
                                : row.getInteger("requested_commission_bps");
                        String merchantCode = row.getString("merchant_code");
                        String merchantName = row.getString("merchant_name");
                        String licenseNo = row.getString("business_license_no");
                        String contactName = row.getString("contact_name");
                        String contactMobile = row.getString("contact_mobile");
                        String bankName = row.getString("settlement_bank_name");
                        String bankHolder = row.getString("settlement_bank_account_holder");
                        String bankMasked = row.getString("settlement_bank_account_masked");
                        String bankCipher = row.getString("settlement_bank_account_cipher");
                        String ownerUsername = row.getString("owner_username");
                        String ownerPasswordHash = row.getString("owner_password_hash");
                        String operatorNo = idGenerator.nextId("MOP");

                        return query(conn, """
                                        INSERT INTO mall_merchant (
                                            tenant_id, merchant_code, merchant_name, merchant_type, status
                                        ) VALUES (?, ?, ?, 'THIRD_PARTY', 'ACTIVE')
                                        """, tenantId, merchantCode, merchantName)
                                .recover(MerchantOnboardingService::mapReviewDuplicate)
                                .compose(mRes -> {
                                    long merchantId = insertedId(mRes);
                                    return query(conn, """
                                                    INSERT INTO mall_merchant_profile (
                                                        merchant_id, tenant_id, application_no, business_license_no,
                                                        contact_name, contact_mobile, settlement_bank_name,
                                                        settlement_bank_account_holder, settlement_bank_account_masked,
                                                        settlement_bank_account_cipher, default_commission_bps,
                                                        min_withdraw_cents, operate_status
                                                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 100, 'ACTIVE')
                                                    """,
                                                    merchantId, tenantId, appNo, licenseNo,
                                                    contactName, contactMobile, bankName,
                                                    bankHolder, bankMasked, bankCipher, effectiveBps)
                                            .recover(MerchantOnboardingService::mapReviewDuplicate)
                                            .compose(ignored -> query(conn, """
                                                            INSERT INTO mall_merchant_operator (
                                                                tenant_id, operator_no, merchant_id, username,
                                                                password_hash, display_name, mobile, role_code,
                                                                status, token_version
                                                            ) VALUES (?, ?, ?, ?, ?, ?, ?, 'OWNER', 'ACTIVE', 1)
                                                            """,
                                                            tenantId, operatorNo, merchantId, ownerUsername,
                                                            ownerPasswordHash, contactName, contactMobile)
                                                    .recover(MerchantOnboardingService::mapReviewDuplicate))
                                            .compose(ignored -> query(conn, """
                                                            UPDATE mall_merchant_application
                                                            SET status = 'APPROVED', approved_merchant_id = ?,
                                                                reviewed_by = ?, reviewed_at = ?, review_remark = ?,
                                                                version = version + 1
                                                            WHERE id = ?
                                                            """,
                                                    merchantId, scope.operatorId(), nowTime, remark, appId))
                                            .compose(ignored -> {
                                                String payload = new JsonObject()
                                                        .put("tenantId", tenantId)
                                                        .put("applicationNo", appNo)
                                                        .put("merchantId", merchantId)
                                                        .put("merchantCode", merchantCode)
                                                        .put("defaultCommissionBps", effectiveBps)
                                                        .encode();
                                                return outboxPort.publish(conn, TOPIC_MERCHANT_APPROVED,
                                                        "MERCHANT_APPROVED:" + merchantId, payload, Instant.now());
                                            })
                                            .compose(ignored -> findApplicationById(conn, tenantId, appId));
                                });
                    }));
        });
    }

    public Future<PageResult<MerchantView>> listMerchants(MallScope scope, String status, int page, int pageSize) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            String normalizedStatus = normalizeOptional(status, "status", 24);
            String where = normalizedStatus == null
                    ? "WHERE m.tenant_id = ?"
                    : "WHERE m.tenant_id = ? AND m.status = ?";
            Object[] countArgs = normalizedStatus == null
                    ? new Object[]{scope.tenantId()}
                    : new Object[]{scope.tenantId(), normalizedStatus};
            return first(pool, "SELECT COUNT(*) AS cnt FROM mall_merchant m " + where, countArgs)
                    .compose(countRow -> {
                        long total = countRow == null ? 0L : countRow.getLong("cnt");
                        int offset = (page - 1) * pageSize;
                        Object[] listArgs = normalizedStatus == null
                                ? new Object[]{scope.tenantId(), pageSize, offset}
                                : new Object[]{scope.tenantId(), normalizedStatus, pageSize, offset};
                        return query(pool, """
                                        SELECT m.*, p.operate_status, p.application_no, p.business_license_no,
                                               p.contact_name, p.contact_mobile, p.settlement_bank_name,
                                               p.settlement_bank_account_holder, p.settlement_bank_account_masked,
                                               p.default_commission_bps, p.min_withdraw_cents,
                                               p.product_audit_exempt, p.settlement_delay_days,
                                               p.version AS profile_version
                                        FROM mall_merchant m
                                        LEFT JOIN mall_merchant_profile p
                                               ON p.tenant_id = m.tenant_id AND p.merchant_id = m.id
                                        """ + where + " ORDER BY m.id DESC LIMIT ? OFFSET ?", listArgs)
                                .map(rs -> new PageResult<>(
                                        rows(rs, row -> mapMerchantView(row, null, null)),
                                        total, page, pageSize));
                    });
        });
    }

    public Future<MerchantView> getMerchantDetail(MallScope scope, long merchantId) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            require(merchantId > 0, "merchantId", "merchantId must be positive");
            return findMerchantRow(pool, scope.tenantId(), merchantId).compose(row -> {
                if (row == null) {
                    return Future.failedFuture(new B2b2cException(
                            B2b2cErrorCode.MERCHANT_NOT_FOUND, "merchantId", "Merchant not found: " + merchantId));
                }
                return Future.all(
                                ledgerPort.getAccountBalance(scope,
                                        new AccountSpec("MERCHANT_SETTLEMENT_PAYABLE", merchantId, "CNY")),
                                ledgerPort.getAccountBalance(scope,
                                        new AccountSpec("MERCHANT_DEPOSIT", merchantId, "CNY")))
                        .map(all -> mapMerchantView(row, all.resultAt(0), all.resultAt(1)));
            });
        });
    }

    public Future<MerchantView> updateMerchantStatus(MallScope scope, long merchantId, String targetStatus) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            require(merchantId > 0, "merchantId", "merchantId must be positive");
            String raw = requireNonBlank(targetStatus, "status", 24);
            String merchantStatus;
            String operateStatus;
            switch (raw) {
                case "ACTIVE" -> {
                    merchantStatus = "ACTIVE";
                    operateStatus = "ACTIVE";
                }
                case "FROZEN" -> {
                    merchantStatus = "FROZEN";
                    operateStatus = "FROZEN";
                }
                case "DISABLED", "CLOSED" -> {
                    merchantStatus = "CLOSED";
                    operateStatus = "DISABLED";
                }
                default -> throw new B2b2cException(B2b2cErrorCode.INVALID_ARGUMENT, "status",
                        "Unsupported merchant status: " + raw);
            }
            String tenantId = scope.tenantId();
            return pool.withTransaction(conn -> first(conn,
                            "SELECT id FROM mall_merchant WHERE tenant_id = ? AND id = ? FOR UPDATE",
                            tenantId, merchantId)
                    .compose(existing -> {
                        if (existing == null) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.MERCHANT_NOT_FOUND, "merchantId",
                                    "Merchant not found: " + merchantId));
                        }
                        Future<Void> closeGuard = !"CLOSED".equals(merchantStatus)
                                ? Future.succeededFuture()
                                : verifyMerchantClosePreconditions(conn, scope, tenantId, merchantId);
                        return closeGuard.compose(ignored -> query(conn, """
                                        UPDATE mall_merchant
                                        SET status = ?, version = version + 1
                                        WHERE tenant_id = ? AND id = ?
                                        """, merchantStatus, tenantId, merchantId))
                                .compose(ignored -> query(conn, """
                                        UPDATE mall_merchant_profile
                                        SET operate_status = ?, version = version + 1
                                        WHERE tenant_id = ? AND merchant_id = ?
                                        """, operateStatus, tenantId, merchantId));
                    }))
                    .compose(ignored -> "ACTIVE".equals(merchantStatus)
                            ? authenticator.unfreezeMerchant(merchantId)
                            : authenticator.freezeMerchant(merchantId))
                    .compose(ignored -> getMerchantDetail(scope, merchantId));
        });
    }

    private Future<Void> verifyMerchantClosePreconditions(io.vertx.sqlclient.SqlConnection conn, MallScope scope,
                                                        String tenantId, long merchantId) {
        return first(conn, """
                        SELECT COUNT(*) AS cnt
                        FROM mall_order
                        WHERE tenant_id = ? AND merchant_id = ?
                          AND status IN ('PENDING_PAYMENT', 'PAID', 'PARTIALLY_SHIPPED', 'SHIPPED')
                        """, tenantId, merchantId)
                .compose(orderCnt -> {
                    long inFlightOrders = orderCnt == null ? 0L : orderCnt.getLong("cnt");
                    if (inFlightOrders > 0L) {
                        return Future.failedFuture(new B2b2cException(
                                B2b2cErrorCode.MERCHANT_CLOSE_BLOCKED, "status",
                                "Cannot close merchant with " + inFlightOrders + " in-flight order(s)"));
                    }
                    return first(conn, """
                            SELECT COUNT(*) AS cnt
                            FROM mall_after_sale
                            WHERE tenant_id = ? AND merchant_id = ?
                              AND status NOT IN ('REFUNDED', 'CLOSED_REJECTED', 'CANCELLED')
                            """, tenantId, merchantId);
                })
                .compose(asCnt -> {
                    long openAfterSales = asCnt == null ? 0L : asCnt.getLong("cnt");
                    if (openAfterSales > 0L) {
                        return Future.failedFuture(new B2b2cException(
                                B2b2cErrorCode.MERCHANT_CLOSE_BLOCKED, "status",
                                "Cannot close merchant with " + openAfterSales + " unresolved after-sale(s)"));
                    }
                    return ledgerPort.getAccountBalanceWithConnection(
                            conn, scope, new AccountSpec("MERCHANT_CLAWBACK_RECEIVABLE", merchantId, "CNY"));
                })
                .compose(debtBal -> {
                    long debt = Math.max(0L, debtBal.totalBalanceCents());
                    if (debt > 0L) {
                        return Future.failedFuture(new B2b2cException(
                                B2b2cErrorCode.MERCHANT_DEBT_OUTSTANDING, "status",
                                "Cannot close merchant with outstanding clawback debt: " + debt + " cents"));
                    }
                    return Future.succeededFuture();
                });
    }

    public Future<MerchantView> updateMerchantGovernance(MallScope scope, long merchantId,
                                                         boolean productAuditExempt, Integer settlementDelayDays,
                                                         long expectedVersion) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            require(merchantId > 0, "merchantId", "merchantId must be positive");
            if (settlementDelayDays != null) {
                require(settlementDelayDays >= 0 && settlementDelayDays <= 90,
                        "settlementDelayDays", "settlementDelayDays must be between 0 and 90");
            }
            require(expectedVersion >= 1, "version", "version must be >= 1");
            String tenantId = scope.tenantId();
            return pool.withTransaction(conn -> first(conn,
                            "SELECT merchant_id FROM mall_merchant_profile WHERE tenant_id = ? AND merchant_id = ? FOR UPDATE",
                            tenantId, merchantId)
                    .compose(existing -> {
                        if (existing == null) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.MERCHANT_NOT_FOUND, "merchantId",
                                    "Merchant profile not found: " + merchantId));
                        }
                        return query(conn, """
                                        UPDATE mall_merchant_profile
                                        SET product_audit_exempt = ?, settlement_delay_days = ?, version = version + 1
                                        WHERE tenant_id = ? AND merchant_id = ? AND version = ?
                                        """, productAuditExempt ? 1 : 0, settlementDelayDays,
                                tenantId, merchantId, expectedVersion)
                                .map(res -> {
                                    if (res.rowCount() == 0) {
                                        throw new B2b2cException(B2b2cErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                                "Merchant profile version mismatch");
                                    }
                                    return null;
                                });
                    }))
                    .compose(ignored -> getMerchantDetail(scope, merchantId));
        });
    }

    public Future<MerchantView> updateMerchantCommission(MallScope scope, long merchantId,
                                                         int defaultCommissionBps, long minWithdrawCents,
                                                         long expectedVersion) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            require(merchantId > 0, "merchantId", "merchantId must be positive");
            require(defaultCommissionBps >= 0 && defaultCommissionBps <= 5000,
                    "defaultCommissionBps", "defaultCommissionBps must be between 0 and 5000");
            require(minWithdrawCents >= 1, "minWithdrawCents", "minWithdrawCents must be >= 1");
            require(expectedVersion >= 1, "version", "version must be >= 1");
            String tenantId = scope.tenantId();
            return pool.withTransaction(conn -> first(conn,
                            "SELECT merchant_id FROM mall_merchant_profile WHERE tenant_id = ? AND merchant_id = ? FOR UPDATE",
                            tenantId, merchantId)
                    .compose(existing -> {
                        if (existing == null) {
                            return Future.failedFuture(new B2b2cException(
                                    B2b2cErrorCode.MERCHANT_NOT_FOUND, "merchantId",
                                    "Merchant profile not found: " + merchantId));
                        }
                        return query(conn, """
                                        UPDATE mall_merchant_profile
                                        SET default_commission_bps = ?, min_withdraw_cents = ?, version = version + 1
                                        WHERE tenant_id = ? AND merchant_id = ? AND version = ?
                                        """, defaultCommissionBps, minWithdrawCents, tenantId, merchantId, expectedVersion)
                                .map(res -> {
                                    if (res.rowCount() == 0) {
                                        throw new B2b2cException(B2b2cErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                                "Merchant profile version mismatch");
                                    }
                                    return null;
                                });
                    }))
                    .compose(ignored -> getMerchantDetail(scope, merchantId));
        });
    }

    static Future<Row> findMerchantRow(SqlClient client, String tenantId, long merchantId) {
        return first(client, """
                SELECT m.*, p.operate_status, p.application_no, p.business_license_no,
                       p.contact_name, p.contact_mobile, p.settlement_bank_name,
                       p.settlement_bank_account_holder, p.settlement_bank_account_masked,
                       p.default_commission_bps, p.min_withdraw_cents,
                       p.product_audit_exempt, p.settlement_delay_days,
                       p.version AS profile_version
                FROM mall_merchant m
                LEFT JOIN mall_merchant_profile p
                       ON p.tenant_id = m.tenant_id AND p.merchant_id = m.id
                WHERE m.tenant_id = ? AND m.id = ?
                """, tenantId, merchantId);
    }

    static MerchantView mapMerchantView(Row row, LedgerAccountBalance settlementBalance,
                                        LedgerAccountBalance depositBalance) {
        Integer exemptVal = row.getInteger("product_audit_exempt");
        boolean exempt = exemptVal != null && exemptVal != 0;
        return new MerchantView(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("merchant_code"),
                row.getString("merchant_name"),
                row.getString("merchant_type"),
                row.getString("status"),
                row.getString("operate_status"),
                row.getString("application_no"),
                row.getString("business_license_no"),
                row.getString("contact_name"),
                row.getString("contact_mobile"),
                row.getString("settlement_bank_name"),
                row.getString("settlement_bank_account_holder"),
                row.getString("settlement_bank_account_masked"),
                row.getInteger("default_commission_bps"),
                row.getLong("min_withdraw_cents"),
                row.getLong("profile_version"),
                exempt,
                row.getInteger("settlement_delay_days"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"),
                settlementBalance,
                depositBalance);
    }

    private static Future<MerchantApplication> findApplicationById(SqlClient client, String tenantId, long id) {
        return first(client, "SELECT * FROM mall_merchant_application WHERE tenant_id = ? AND id = ?",
                tenantId, id).map(row -> row == null ? null : mapApplication(row));
    }

    private static Future<MerchantApplication> findApplicationByIdemKey(SqlClient client, String tenantId,
                                                                        String idemKey) {
        return first(client, "SELECT * FROM mall_merchant_application WHERE tenant_id = ? AND idempotency_key = ?",
                tenantId, idemKey).map(row -> row == null ? null : mapApplication(row));
    }

    private static MerchantApplication mapApplication(Row row) {
        return new MerchantApplication(
                row.getLong("id"),
                row.getString("tenant_id"),
                row.getString("application_no"),
                row.getString("idempotency_key"),
                row.getString("merchant_code"),
                row.getString("merchant_name"),
                row.getString("business_license_no"),
                row.getString("contact_name"),
                row.getString("contact_mobile"),
                row.getString("settlement_bank_name"),
                row.getString("settlement_bank_account_holder"),
                row.getString("settlement_bank_account_masked"),
                row.getString("owner_username"),
                row.getInteger("requested_commission_bps"),
                row.getString("status"),
                row.getLong("approved_merchant_id"),
                row.getLong("reviewed_by"),
                instant(row, "reviewed_at"),
                row.getString("review_remark"),
                row.getLong("version"),
                instant(row, "created_at"),
                instant(row, "updated_at"));
    }

    private static <T> Future<T> mapReviewDuplicate(Throwable cause) {
        if (duplicateConstraint(cause, "uk_mall_merchant_code")) {
            return Future.failedFuture(new B2b2cException(
                    B2b2cErrorCode.MERCHANT_CODE_EXISTS, "merchantCode", "Merchant code already exists"));
        }
        if (duplicateConstraint(cause, "uk_mall_m_profile_license")) {
            return Future.failedFuture(new B2b2cException(
                    B2b2cErrorCode.MERCHANT_LICENSE_EXISTS, "businessLicenseNo",
                    "Business license already registered"));
        }
        if (duplicateConstraint(cause, "uk_mall_m_op_username")) {
            return Future.failedFuture(new B2b2cException(
                    B2b2cErrorCode.MERCHANT_USERNAME_EXISTS, "ownerUsername",
                    "Merchant operator username already exists"));
        }
        if (duplicate(cause)) {
            return Future.failedFuture(new B2b2cException(B2b2cErrorCode.CONFLICT, cause.getMessage()));
        }
        return Future.failedFuture(cause);
    }

    private static final class DuplicateAppIdemSignal extends RuntimeException {
        DuplicateAppIdemSignal() {
            super(null, null, false, false);
        }
    }
}
