package io.ledgermall.extension;

import io.ledger.core.LedgerFacade;
import io.ledger.core.command.AccountQuery;
import io.ledger.core.command.CreateAccountCommand;
import io.ledger.core.command.CreateHoldCommand;
import io.ledger.core.command.EntryCommand;
import io.ledger.core.command.HoldQuery;
import io.ledger.core.command.PostTxCommand;
import io.ledger.core.command.RegisterAssetCommand;
import io.ledger.core.command.SettleHoldCommand;
import io.ledger.core.command.VoidHoldCommand;
import io.ledger.core.error.LedgerErrorCode;
import io.ledger.core.error.LedgerException;
import io.ledger.core.model.Account;
import io.ledger.core.model.AccountType;
import io.ledger.core.model.Direction;
import io.ledger.core.model.Hold;
import io.ledger.core.model.HoldStatus;
import io.ledger.core.model.OverdraftPolicy;
import io.ledger.core.model.ReconcileReport;
import io.ledger.core.model.TxType;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.SettlementStrategy.SettlementLeg;
import io.ledgermall.core.spi.SettlementStrategy.SettlementPlan;
import io.ledgermall.core.spi.SettlementStrategy.SettlementSide;
import io.vertx.core.Future;
import io.vertx.sqlclient.SqlConnection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Adapter bridging {@link MallLedgerPort} to LedgerGate's {@link LedgerFacade}, including
 * out-of-transaction asset/account provisioning and single-connection transactional posting &amp; hold capture.
 */
public final class LedgerGateMallLedgerPort implements MallLedgerPort {
    private static final String DEFAULT_LEDGER_PREFIX = "mall-";

    private final LedgerFacade ledgerFacade;
    private final String ledgerCodeOverride;
    private final Set<String> registeredAssets = ConcurrentHashMap.newKeySet();

    public LedgerGateMallLedgerPort(LedgerFacade ledgerFacade, String ledgerCodeOverride) {
        this.ledgerFacade = Objects.requireNonNull(ledgerFacade, "ledgerFacade");
        this.ledgerCodeOverride = (ledgerCodeOverride == null || ledgerCodeOverride.isBlank())
                ? null : ledgerCodeOverride.strip();
    }

    public String ledgerCode(MallScope scope) {
        return ledgerCodeOverride != null ? ledgerCodeOverride : ledgerCodeForTenant(scope.tenantId());
    }

    public static String ledgerCodeForTenant(String tenantId) {
        return DEFAULT_LEDGER_PREFIX + tenantId;
    }

    public static String accountCode(String accountRole, long ownerId) {
        return "MALL:" + accountRole + ":" + ownerId;
    }

    @Override
    public Future<Map<String, String>> ensureAccounts(MallScope scope, List<AccountSpec> accounts) {
        if (scope == null || accounts == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope/accounts required"));
        }
        if (accounts.isEmpty()) {
            return Future.succeededFuture(Map.of());
        }
        String ledgerCode = ledgerCode(scope);
        var currencies = new LinkedHashSet<String>();
        for (AccountSpec spec : accounts) {
            currencies.add(spec.currency());
        }
        Future<Void> assetsReady = Future.succeededFuture();
        for (String currency : currencies) {
            assetsReady = assetsReady.compose(ignored -> ensureAsset(currency));
        }

        return assetsReady.compose(ignored -> {
            Future<Map<String, String>> chain = Future.succeededFuture(new LinkedHashMap<>());
            for (AccountSpec spec : accounts) {
                AccountDefinition def = resolveAccountDefinition(spec.accountRole(), spec.ownerId());
                chain = chain.compose(map -> ledgerFacade.accounts().createOrGetAccount(new CreateAccountCommand(
                                ledgerCode,
                                def.accountCode(),
                                def.name(),
                                spec.currency(),
                                def.accountType(),
                                def.normalSide(),
                                def.ownerType(),
                                def.ownerId(),
                                def.overdraftPolicy(),
                                null))
                        .map(account -> {
                            map.put(spec.key(), Long.toString(account.id()));
                            return map;
                        }));
            }
            return chain.map(Map::copyOf);
        }).recover(LedgerGateMallLedgerPort::mapLedgerFailure);
    }

    @Override
    public Future<LedgerAccountBalance> getAccountBalance(MallScope scope, AccountSpec spec) {
        return queryAccountBalance(null, scope, spec);
    }

    @Override
    public Future<LedgerAccountBalance> getAccountBalanceWithConnection(SqlConnection conn, MallScope scope,
                                                                        AccountSpec spec) {
        if (conn == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "conn is required"));
        }
        return queryAccountBalance(conn, scope, spec);
    }

    private Future<LedgerAccountBalance> queryAccountBalance(SqlConnection conn, MallScope scope, AccountSpec spec) {
        if (scope == null || spec == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "scope/spec required"));
        }
        String ledgerCode = ledgerCode(scope);
        AccountDefinition def = resolveAccountDefinition(spec.accountRole(), spec.ownerId());
        LedgerFacade target = conn == null ? ledgerFacade : ledgerFacade.withConnection(conn);
        return target.accounts().listAccounts(new AccountQuery(
                        ledgerCode, spec.currency(), def.accountType(), def.ownerType(), def.ownerId(),
                        null, def.accountCode(), 1, 20))
                .map(page -> page.items().stream()
                        .filter(account -> account.accountCode().equals(def.accountCode()))
                        .findFirst()
                        .map(account -> new LedgerAccountBalance(
                                account.balance(),
                                account.frozen(),
                                account.balance() - account.frozen()))
                        .orElse(new LedgerAccountBalance(0L, 0L, 0L)))
                .recover(LedgerGateMallLedgerPort::mapLedgerFailure);
    }

    @Override
    public Future<String> holdWithConnection(SqlConnection conn, MallScope scope, LedgerHoldRequest request,
                                             Map<String, String> resolvedAccounts) {
        if (conn == null || scope == null || request == null || resolvedAccounts == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "Invalid hold arguments"));
        }
        String accountKey = request.account().key();
        String accountIdStr = resolvedAccounts.get(accountKey);
        if (accountIdStr == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "resolvedAccounts",
                    "Missing resolved account for " + accountKey));
        }
        long accountId = Long.parseLong(accountIdStr);
        String ledgerCode = ledgerCode(scope);
        return ledgerFacade.withConnection(conn).holds().createHold(new CreateHoldCommand(
                        ledgerCode,
                        request.idempotencyKey(),
                        accountId,
                        request.currency(),
                        request.amountCents(),
                        request.expiresAt(),
                        request.bizType(),
                        request.bizRefId(),
                        request.memo(),
                        null))
                .map(hold -> Long.toString(hold.id()))
                .recover(LedgerGateMallLedgerPort::mapLedgerFailure);
    }

    @Override
    public Future<Void> releaseHoldWithConnection(SqlConnection conn, MallScope scope, String holdIdStr,
                                                  String idempotencyKey, String reason) {
        if (conn == null || scope == null || holdIdStr == null || holdIdStr.isBlank()) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "holdId is required"));
        }
        long holdId = Long.parseLong(holdIdStr);
        String ledgerCode = ledgerCode(scope);
        LedgerFacade bound = ledgerFacade.withConnection(conn);
        return bound.holds().voidHold(new VoidHoldCommand(ledgerCode, holdId, idempotencyKey, reason))
                .<Void>mapEmpty()
                .recover(failure -> {
                    if (failure instanceof LedgerException err
                            && (err.code() == LedgerErrorCode.LEDGER_HOLD_INVALID_STATE
                            || err.code() == LedgerErrorCode.LEDGER_IDEMPOTENCY_CONFLICT)) {
                        return bound.holds().getHold(ledgerCode, holdId).compose(hold -> {
                            if (hold.status() == HoldStatus.VOIDED || hold.status() == HoldStatus.EXPIRED) {
                                return Future.<Void>succeededFuture();
                            }
                            return LedgerGateMallLedgerPort.<Void>mapLedgerFailure(failure);
                        });
                    }
                    return LedgerGateMallLedgerPort.<Void>mapLedgerFailure(failure);
                });
    }

    @Override
    public Future<Boolean> hasOpenHoldForBizRefWithConnection(SqlConnection conn, MallScope scope, AccountSpec account,
                                                              String bizType, String bizRefId) {
        if (conn == null || scope == null || account == null || bizType == null || bizType.isBlank()
                || bizRefId == null || bizRefId.isBlank()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "Invalid hold lookup arguments"));
        }
        return findHoldByBizRefWithConnection(conn, scope, account, bizType, bizRefId)
                .map(hold -> hold != null && hold.status() == HoldStatus.OPEN)
                .recover(LedgerGateMallLedgerPort::mapLedgerFailure);
    }

    @Override
    public Future<Void> releaseHoldByBizRefIfPresentWithConnection(SqlConnection conn, MallScope scope,
                                                                   AccountSpec account, String bizType,
                                                                   String bizRefId, String idempotencyKey,
                                                                   String reason) {
        if (conn == null || scope == null || account == null || bizType == null || bizType.isBlank()
                || bizRefId == null || bizRefId.isBlank()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "Invalid hold lookup arguments"));
        }
        return findHoldByBizRefWithConnection(conn, scope, account, bizType, bizRefId)
                .compose(hold -> {
                    if (hold == null || hold.status() == HoldStatus.VOIDED || hold.status() == HoldStatus.EXPIRED) {
                        return Future.succeededFuture();
                    }
                    return releaseHoldWithConnection(conn, scope, Long.toString(hold.id()), idempotencyKey, reason);
                });
    }

    private Future<Hold> findHoldByBizRefWithConnection(SqlConnection conn, MallScope scope, AccountSpec account,
                                                        String bizType, String bizRefId) {
        String ledgerCode = ledgerCode(scope);
        AccountDefinition def = resolveAccountDefinition(account.accountRole(), account.ownerId());
        LedgerFacade bound = ledgerFacade.withConnection(conn);
        return bound.accounts().listAccounts(new AccountQuery(
                        ledgerCode, account.currency(), def.accountType(), def.ownerType(), def.ownerId(),
                        null, def.accountCode(), 1, 20))
                .compose(page -> {
                    Account matched = page.items().stream()
                            .filter(a -> a.accountCode().equals(def.accountCode()))
                            .findFirst()
                            .orElse(null);
                    if (matched == null) {
                        return Future.succeededFuture(null);
                    }
                    return bound.holds().listHolds(new HoldQuery(
                                    ledgerCode, matched.id(), null, bizType, bizRefId, 1, 10))
                            .map(holds -> holds.items().stream()
                                    .filter(h -> h.status() == HoldStatus.OPEN)
                                    .findFirst()
                                    .orElse(holds.items().isEmpty() ? null : holds.items().getFirst()));
                });
    }

    @Override
    public Future<String> settleHoldDirectWithConnection(SqlConnection conn, MallScope scope, String holdIdStr,
                                                         AccountSpec targetAccount, long amountCents,
                                                         String idempotencyKey, String memo) {
        if (conn == null || scope == null || holdIdStr == null || holdIdStr.isBlank()
                || targetAccount == null || amountCents <= 0
                || idempotencyKey == null || idempotencyKey.isBlank()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "Invalid direct settle hold arguments"));
        }
        long holdId = Long.parseLong(holdIdStr);
        String ledgerCode = ledgerCode(scope);
        String actor = scope.operatorId() != null ? "mall:" + scope.operatorId() : scope.channel().name();
        AccountDefinition targetDef = resolveAccountDefinition(targetAccount.accountRole(), targetAccount.ownerId());
        LedgerFacade bound = ledgerFacade.withConnection(conn);
        return bound.accounts().listAccounts(new AccountQuery(
                        ledgerCode, targetAccount.currency(), targetDef.accountType(),
                        targetDef.ownerType(), targetDef.ownerId(), null, targetDef.accountCode(), 1, 20))
                .compose(page -> {
                    Account target = page.items().stream()
                            .filter(account -> account.accountCode().equals(targetDef.accountCode()))
                            .findFirst()
                            .orElseThrow(() -> new MallException(MallErrorCode.INVALID_ARGUMENT, "targetAccount",
                                    "Target ledger account is not provisioned: " + targetDef.accountCode()));
                    return bound.holds().getHold(ledgerCode, holdId).compose(hold ->
                            bound.accounts().getAccount(ledgerCode, hold.accountId()).compose(source ->
                                    bound.holds().settleHold(new SettleHoldCommand(
                                            ledgerCode,
                                            holdId,
                                            idempotencyKey,
                                            amountCents,
                                            List.of(new EntryCommand(
                                                    target.id(),
                                                    targetAccount.currency(),
                                                    source.normalSide(),
                                                    amountCents)),
                                            memo,
                                            null,
                                            actor))))
                            .map(settled -> settled.settleTxId() == null
                                    ? null
                                    : Long.toString(settled.settleTxId()));
                })
                .recover(LedgerGateMallLedgerPort::mapLedgerFailure);
    }

    @Override
    public Future<Long> postSettlementWithConnection(SqlConnection conn, MallScope scope, SettlementPlan plan,
                                                     Map<String, String> resolvedAccounts, String captureHoldId) {
        if (conn == null || scope == null || plan == null || resolvedAccounts == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "Invalid settlement args"));
        }
        LedgerFacade bound = ledgerFacade.withConnection(conn);
        String ledgerCode = ledgerCode(scope);
        String actor = scope.operatorId() != null ? "mall:" + scope.operatorId() : scope.channel().name();

        Future<Void> settleHoldStep = Future.succeededFuture();
        if (captureHoldId != null && !captureHoldId.isBlank()) {
            long holdId = Long.parseLong(captureHoldId);
            long clearingAccountId = resolveClearingAccountId(plan, resolvedAccounts);
            settleHoldStep = bound.holds().getHold(ledgerCode, holdId).compose(hold ->
                    bound.holds().settleHold(new SettleHoldCommand(
                            ledgerCode,
                            holdId,
                            "MALL:SETTLE_HOLD:" + holdId,
                            hold.holdAmount(),
                            List.of(new EntryCommand(clearingAccountId, hold.assetCode(),
                                    Direction.CREDIT, hold.holdAmount())),
                            "Capture buyer balance hold for " + plan.orderNo(),
                            null,
                            actor)).mapEmpty());
        }

        return settleHoldStep.compose(ignored -> {
            String txIdemKey = (plan.txIdempotencyKey() != null && !plan.txIdempotencyKey().isBlank())
                    ? plan.txIdempotencyKey()
                    : "MALL:" + plan.eventType().name() + ":" + plan.orderNo();
            return postLegsInternal(
                    bound, ledgerCode, actor, txIdemKey, "MALL_ORDER", plan.orderNo(),
                    plan.eventType().name() + " for " + plan.orderNo(), plan.legs(), resolvedAccounts);
        }).recover(LedgerGateMallLedgerPort::mapLedgerFailure);
    }

    @Override
    public Future<Long> postTransferWithConnection(SqlConnection conn, MallScope scope,
                                                   String idempotencyKey, String bizType, String bizRefId,
                                                   String memo, List<SettlementLeg> legs,
                                                   Map<String, String> resolvedAccounts) {
        if (conn == null || scope == null || idempotencyKey == null || idempotencyKey.isBlank()
                || bizType == null || bizType.isBlank() || bizRefId == null || bizRefId.isBlank()
                || legs == null || legs.isEmpty() || resolvedAccounts == null) {
            return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "Invalid transfer args"));
        }
        LedgerFacade bound = ledgerFacade.withConnection(conn);
        String ledgerCode = ledgerCode(scope);
        String actor = scope.operatorId() != null ? "mall:" + scope.operatorId() : scope.channel().name();
        return postLegsInternal(bound, ledgerCode, actor, idempotencyKey, bizType, bizRefId, memo, legs,
                resolvedAccounts).recover(LedgerGateMallLedgerPort::mapLedgerFailure);
    }

    private static Future<Long> postLegsInternal(LedgerFacade bound, String ledgerCode, String actor,
                                                 String txIdemKey, String bizType, String bizRefId, String memo,
                                                 List<SettlementLeg> legs, Map<String, String> resolvedAccounts) {
        var entries = new ArrayList<EntryCommand>(legs.size());
        String assetCode = resolveCurrencyFromPlan();
        for (SettlementLeg leg : legs) {
            long ownerId = leg.ledgerOwnerId();
            String accountIdStr = resolvedAccounts.get(
                    MallLedgerPort.accountKey(leg.accountRole(), ownerId));
            if (accountIdStr == null) {
                return Future.failedFuture(new MallException(MallErrorCode.INVALID_ARGUMENT, "resolvedAccounts",
                        "Missing resolved account for " + leg.accountRole() + ":" + ownerId));
            }
            entries.add(new EntryCommand(
                    Long.parseLong(accountIdStr),
                    assetCode,
                    leg.side() == SettlementSide.DEBIT ? Direction.DEBIT : Direction.CREDIT,
                    leg.amountCents()));
        }
        return bound.posting().postTransaction(new PostTxCommand(
                        ledgerCode,
                        txIdemKey,
                        TxType.TRANSFER,
                        entries,
                        bizType,
                        bizRefId,
                        memo,
                        null,
                        actor))
                .map(posting -> posting.transaction().id());
    }

    @Override
    public Future<LedgerReconcileSummary> reconcile(String ledgerCode) {
        if (ledgerCode == null || ledgerCode.isBlank()) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.INVALID_ARGUMENT, "ledgerCode", "ledgerCode is required"));
        }
        String normalized = ledgerCode.strip();
        return ledgerFacade.reconciliation().reconcile(normalized)
                .compose(report -> ledgerFacade.accounts().listAccounts(new AccountQuery(
                                normalized, null, null, null, null, null, null, 1, 1))
                        .map(page -> toSummary(report, Math.toIntExact(Math.min(Integer.MAX_VALUE, page.total())))))
                .recover(LedgerGateMallLedgerPort::mapLedgerFailure);
    }

    private static LedgerReconcileSummary toSummary(ReconcileReport report, int accountCount) {
        var trialBalances = report.trialBalances().stream()
                .map(tb -> new TrialBalanceSummary(
                        tb.assetCode(), tb.debit().toString(), tb.credit().toString(), tb.balanced()))
                .toList();
        var balanceMismatches = report.balanceMismatches().stream()
                .map(m -> new AccountMismatchSummary(
                        m.accountId(), m.assetCode(), m.actual(), m.expected().toString()))
                .toList();
        var frozenMismatches = report.frozenMismatches().stream()
                .map(m -> new AccountMismatchSummary(
                        m.accountId(), m.assetCode(), m.actual(), m.expected().toString()))
                .toList();
        int unbalancedTrials = (int) report.trialBalances().stream().filter(tb -> !tb.balanced()).count();
        int discrepancyCount = unbalancedTrials + balanceMismatches.size() + frozenMismatches.size();
        return new LedgerReconcileSummary(
                report.ledgerCode(),
                report.balanced(),
                accountCount,
                discrepancyCount,
                trialBalances,
                balanceMismatches,
                frozenMismatches);
    }

    private static long resolveClearingAccountId(SettlementPlan plan, Map<String, String> resolvedAccounts) {
        for (SettlementLeg leg : plan.legs()) {
            if (leg.side() == SettlementSide.DEBIT && "PLATFORM_CASH_CLEARING".equals(leg.accountRole())) {
                String id = resolvedAccounts.get(MallLedgerPort.accountKey(leg.accountRole(), leg.merchantId()));
                if (id != null) {
                    return Long.parseLong(id);
                }
            }
        }
        String fallback = resolvedAccounts.get(MallLedgerPort.accountKey("PLATFORM_CASH_CLEARING", 1L));
        if (fallback == null) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "resolvedAccounts",
                    "Missing PLATFORM_CASH_CLEARING account for hold capture");
        }
        return Long.parseLong(fallback);
    }

    private static String resolveCurrencyFromPlan() {
        // Default currency CNY; verified against account's asset in ledger-core postTransaction
        return "CNY";
    }

    private Future<Void> ensureAsset(String assetCode) {
        if (registeredAssets.contains(assetCode)) {
            return Future.succeededFuture();
        }
        String name = "CNY".equals(assetCode) ? "Chinese Yuan" : assetCode;
        String symbol = "CNY".equals(assetCode) ? "¥" : assetCode;
        return ledgerFacade.assets()
                .registerAsset(new RegisterAssetCommand(assetCode, name, 2, symbol))
                .map(asset -> {
                    registeredAssets.add(assetCode);
                    return null;
                });
    }

    private static AccountDefinition resolveAccountDefinition(String accountRole, long ownerId) {
        String code = accountCode(accountRole, ownerId);
        return switch (accountRole) {
            case "PLATFORM_CASH_CLEARING" -> new AccountDefinition(
                    code, "Platform Cash Clearing #" + ownerId,
                    AccountType.ASSET, Direction.DEBIT, OverdraftPolicy.ALLOW, "PLATFORM", Long.toString(ownerId));
            case "PLATFORM_PAYOUT_CLEARING" -> new AccountDefinition(
                    code, "Platform Payout Clearing #" + ownerId,
                    AccountType.ASSET, Direction.DEBIT, OverdraftPolicy.ALLOW, "PLATFORM", Long.toString(ownerId));
            case "PLATFORM_ESCROW_PAYABLE" -> new AccountDefinition(
                    code, "Platform Escrow Payable #" + ownerId,
                    AccountType.LIABILITY, Direction.CREDIT, OverdraftPolicy.FORBID, "MERCHANT", Long.toString(ownerId));
            case "MERCHANT_SETTLEMENT_PAYABLE" -> new AccountDefinition(
                    code, "Merchant Settlement Payable #" + ownerId,
                    AccountType.LIABILITY, Direction.CREDIT, OverdraftPolicy.FORBID, "MERCHANT", Long.toString(ownerId));
            case "MERCHANT_CLAWBACK_RECEIVABLE" -> new AccountDefinition(
                    code, "Merchant Clawback Receivable #" + ownerId,
                    AccountType.ASSET, Direction.DEBIT, OverdraftPolicy.FORBID, "MERCHANT", Long.toString(ownerId));
            case "MERCHANT_DEPOSIT" -> new AccountDefinition(
                    code, "Merchant Security Deposit #" + ownerId,
                    AccountType.LIABILITY, Direction.CREDIT, OverdraftPolicy.FORBID, "MERCHANT", Long.toString(ownerId));
            case "SELF_OPERATED_REVENUE" -> new AccountDefinition(
                    code, "Self-Operated Revenue #" + ownerId,
                    AccountType.REVENUE, Direction.CREDIT, OverdraftPolicy.FORBID, "PLATFORM", Long.toString(ownerId));
            case "PLATFORM_COMMISSION_REVENUE" -> new AccountDefinition(
                    code, "Platform Commission Revenue #" + ownerId,
                    AccountType.REVENUE, Direction.CREDIT, OverdraftPolicy.FORBID, "PLATFORM", Long.toString(ownerId));
            case "PLATFORM_PENALTY_REVENUE" -> new AccountDefinition(
                    code, "Platform Penalty Revenue #" + ownerId,
                    AccountType.REVENUE, Direction.CREDIT, OverdraftPolicy.FORBID, "PLATFORM", Long.toString(ownerId));
            case "PLATFORM_PROMO_EXPENSE" -> new AccountDefinition(
                    code, "Platform Promo Expense #" + ownerId,
                    AccountType.EXPENSE, Direction.DEBIT, OverdraftPolicy.ALLOW, "PLATFORM", Long.toString(ownerId));
            case "PLATFORM_DISTRIBUTION_EXPENSE" -> new AccountDefinition(
                    code, "Platform Distribution Expense #" + ownerId,
                    AccountType.EXPENSE, Direction.DEBIT, OverdraftPolicy.ALLOW, "PLATFORM", Long.toString(ownerId));
            case "PLATFORM_DISTRIBUTION_POOL" -> new AccountDefinition(
                    code, "Platform Distribution Pool #" + ownerId,
                    AccountType.LIABILITY, Direction.CREDIT, OverdraftPolicy.FORBID, "PLATFORM", Long.toString(ownerId));
            case "DISTRIBUTOR_COMMISSION_PAYABLE" -> new AccountDefinition(
                    code, "Distributor Commission Payable #" + ownerId,
                    AccountType.LIABILITY, Direction.CREDIT, OverdraftPolicy.FORBID, "MEMBER", Long.toString(ownerId));
            case "PLATFORM_REFUND_PAYABLE" -> new AccountDefinition(
                    code, "Platform Refund Payable #" + ownerId,
                    AccountType.LIABILITY, Direction.CREDIT, OverdraftPolicy.FORBID, "PLATFORM", Long.toString(ownerId));
            case "BUYER_BALANCE" -> new AccountDefinition(
                    code, "Buyer Balance Member #" + ownerId,
                    AccountType.LIABILITY, Direction.CREDIT, OverdraftPolicy.FORBID, "MEMBER", Long.toString(ownerId));
            default -> throw new MallException(MallErrorCode.INVALID_ARGUMENT, "accountRole",
                    "Unsupported ledger account role: " + accountRole);
        };
    }

    private static <T> Future<T> mapLedgerFailure(Throwable failure) {
        if (failure instanceof LedgerException err) {
            return switch (err.code()) {
                case LEDGER_INSUFFICIENT_BALANCE -> Future.failedFuture(
                        new MallException(MallErrorCode.INSUFFICIENT_BALANCE, "payOrder", err.getMessage()));
                case LEDGER_HOLD_INVALID_STATE -> Future.failedFuture(
                        new MallException(MallErrorCode.ORDER_STATE_CONFLICT, "ledgerHoldId", err.getMessage()));
                case LEDGER_ACCOUNT_NOT_ACTIVE, LEDGER_ACCOUNT_CONFLICT, LEDGER_IDEMPOTENCY_CONFLICT ->
                        Future.failedFuture(new MallException(MallErrorCode.CONFLICT, err.getMessage()));
                default -> Future.failedFuture(failure);
            };
        }
        return Future.failedFuture(failure);
    }

    private record AccountDefinition(String accountCode, String name, AccountType accountType,
                                     Direction normalSide, OverdraftPolicy overdraftPolicy,
                                     String ownerType, String ownerId) {}
}
