package io.ledgermall.b2b2c;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.b2b2c.MerchantPayoutAccount.ChannelType;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.service.MallAnalyticsService;
import io.ledgermall.core.service.MallCoreJson;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class B2b2cFinanceHandlers {
    private final MerchantSettlementService settlementService;
    private final MerchantWithdrawalService withdrawalService;
    private final MerchantPayoutAccountService payoutAccountService;
    private final MerchantCategoryCommissionService categoryCommissionService;
    private final B2b2cSettlementBatchService settlementBatchService;
    private final B2b2cMerchantDebtService merchantDebtService;
    private final MallAnalyticsService analyticsService;

    B2b2cFinanceHandlers(MerchantSettlementService settlementService,
                         MerchantWithdrawalService withdrawalService,
                         MerchantPayoutAccountService payoutAccountService,
                         MerchantCategoryCommissionService categoryCommissionService,
                         B2b2cSettlementBatchService settlementBatchService,
                         B2b2cMerchantDebtService merchantDebtService,
                         MallAnalyticsService analyticsService) {
        this.settlementService = Objects.requireNonNull(settlementService, "settlementService");
        this.withdrawalService = Objects.requireNonNull(withdrawalService, "withdrawalService");
        this.payoutAccountService = Objects.requireNonNull(payoutAccountService, "payoutAccountService");
        this.categoryCommissionService = Objects.requireNonNull(categoryCommissionService, "categoryCommissionService");
        this.settlementBatchService = Objects.requireNonNull(settlementBatchService, "settlementBatchService");
        this.merchantDebtService = Objects.requireNonNull(merchantDebtService, "merchantDebtService");
        this.analyticsService = Objects.requireNonNull(analyticsService, "analyticsService");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.ofEntries(
                Map.entry("mallAdminGenerateSettlement", this::adminGenerateSettlement),
                Map.entry("mallAdminListSettlements", this::adminListSettlements),
                Map.entry("mallMerchantListSettlements", this::merchantListSettlements),
                Map.entry("mallMerchantConfirmSettlement", this::merchantConfirmSettlement),
                Map.entry("mallAdminCancelSettlement", this::adminCancelSettlement),
                Map.entry("mallAdminExportSettlementsCsv", this::adminExportSettlementsCsv),
                Map.entry("mallMerchantExportSettlementsCsv", this::merchantExportSettlementsCsv),
                Map.entry("mallMerchantListPayoutAccounts", this::merchantListPayoutAccounts),
                Map.entry("mallMerchantCreatePayoutAccount", this::merchantCreatePayoutAccount),
                Map.entry("mallMerchantUpdatePayoutAccount", this::merchantUpdatePayoutAccount),
                Map.entry("mallMerchantDisablePayoutAccount", this::merchantDisablePayoutAccount),
                Map.entry("mallMerchantSetDefaultPayoutAccount", this::merchantSetDefaultPayoutAccount),
                Map.entry("mallMerchantApplyWithdrawal", this::merchantApplyWithdrawal),
                Map.entry("mallMerchantListWithdrawals", this::merchantListWithdrawals),
                Map.entry("mallMerchantCancelWithdrawal", this::merchantCancelWithdrawal),
                Map.entry("mallAdminListWithdrawals", this::adminListWithdrawals),
                Map.entry("mallAdminApproveWithdrawalPayout", this::adminApproveWithdrawalPayout),
                Map.entry("mallAdminSyncWithdrawalPayout", this::adminSyncWithdrawalPayout),
                Map.entry("mallAdminRejectWithdrawal", this::adminRejectWithdrawal),
                Map.entry("mallAdminListMerchantCategoryCommissions", this::adminListCategoryCommissions),
                Map.entry("mallAdminUpsertMerchantCategoryCommission", this::adminUpsertCategoryCommission),
                Map.entry("mallAdminDeleteMerchantCategoryCommission", this::adminDeleteCategoryCommission),
                Map.entry("mallAdminRunSettlementJob", this::adminRunSettlementJob),
                Map.entry("mallAdminListSettlementJobs", this::adminListSettlementJobs),
                Map.entry("mallAdminGetMerchantDebt", this::adminGetMerchantDebt),
                Map.entry("mallAdminRepayMerchantDebt", this::adminRepayMerchantDebt),
                Map.entry("mallMerchantGetDebt", this::merchantGetDebt),
                Map.entry("mallMerchantExportOrdersCsv", this::merchantExportOrdersCsv),
                Map.entry("mallMerchantGetFinancialOverview", this::merchantGetFinancialOverview),
                Map.entry("mallMerchantListProductSales", this::merchantListProductSales),
                Map.entry("mallMerchantGetAnalyticsReport", this::merchantGetAnalyticsReport));
    }

    private Future<JsonObject> adminGenerateSettlement(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        long merchantId = B2b2cHttpSupport.parsePositiveIdFromField(body.getString("merchantId"), "merchantId");
        Instant periodStart = B2b2cHttpSupport.parseInstant(body.getString("periodStart"), "periodStart");
        Instant periodEnd = B2b2cHttpSupport.parseInstant(body.getString("periodEnd"), "periodEnd");
        return settlementService.generateSettlement(
                        B2b2cHttpSupport.adminScope(admin), merchantId, periodStart, periodEnd)
                .map(B2b2cJson::settlementDetail);
    }

    private Future<JsonObject> adminListSettlements(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = B2b2cHttpSupport.parseOptionalId((String) params.get("merchantId"), "merchantId");
        String status = (String) params.get("status");
        return settlementService.listAdminSettlements(
                        B2b2cHttpSupport.adminScope(admin), merchantId, status, page, pageSize)
                .map(B2b2cJson::settlementPage);
    }

    private Future<JsonObject> merchantListSettlements(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.FINANCE_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String status = (String) params.get("status");
        return settlementService.listMerchantSettlements(
                        B2b2cHttpSupport.merchantScope(principal), principal, status, page, pageSize)
                .map(B2b2cJson::settlementPage);
    }

    private Future<JsonObject> merchantConfirmSettlement(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.FINANCE_ROLES);
        String settlementNo = ctx.pathParam("settlementNo");
        return settlementService.confirmSettlement(B2b2cHttpSupport.merchantScope(principal), principal, settlementNo)
                .map(B2b2cJson::settlementDetail);
    }

    private Future<JsonObject> adminCancelSettlement(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        String settlementNo = ctx.pathParam("settlementNo");
        return settlementService.cancelSettlement(B2b2cHttpSupport.adminScope(admin), settlementNo)
                .map(B2b2cJson::settlementDetail);
    }

    private Future<Void> adminExportSettlementsCsv(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        Long merchantId = B2b2cHttpSupport.parseOptionalId((String) params.get("merchantId"), "merchantId");
        String status = (String) params.get("status");
        Instant from = B2b2cHttpSupport.parseOptionalInstant((String) params.get("from"), "from");
        Instant to = B2b2cHttpSupport.parseOptionalInstant((String) params.get("to"), "to");
        boolean bom = !Boolean.FALSE.equals(params.get("bom"));
        return settlementService.exportSettlementsCsv(
                B2b2cHttpSupport.adminScope(admin), merchantId, status, from, to, bom, ctx.response());
    }

    private Future<Void> merchantExportSettlementsCsv(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.FINANCE_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        String status = (String) params.get("status");
        Instant from = B2b2cHttpSupport.parseOptionalInstant((String) params.get("from"), "from");
        Instant to = B2b2cHttpSupport.parseOptionalInstant((String) params.get("to"), "to");
        boolean bom = !Boolean.FALSE.equals(params.get("bom"));
        return settlementService.exportSettlementsCsv(
                B2b2cHttpSupport.merchantScope(principal), principal.merchantId(), status, from, to, bom,
                ctx.response());
    }

    private Future<JsonObject> merchantListPayoutAccounts(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.FINANCE_ROLES);
        return payoutAccountService.listAccounts(B2b2cHttpSupport.merchantScope(principal), principal)
                .map(B2b2cJson::payoutAccountList);
    }

    private Future<JsonObject> merchantCreatePayoutAccount(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.FINANCE_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        ChannelType channelType = B2b2cHttpSupport.requireEnum(
                body.getString("channelType"), ChannelType.class, "channelType");
        boolean isDefault = Boolean.TRUE.equals(body.getBoolean("isDefault"));
        JsonObject extraMeta = body.getJsonObject("extraMeta");
        return payoutAccountService.createAccount(
                        B2b2cHttpSupport.merchantScope(principal),
                        principal,
                        channelType,
                        body.getString("accountName"),
                        body.getString("accountHolder"),
                        body.getString("accountIdentifier"),
                        extraMeta,
                        isDefault)
                .map(B2b2cJson::payoutAccount);
    }

    private Future<JsonObject> merchantUpdatePayoutAccount(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.FINANCE_ROLES);
        String accountNo = ctx.pathParam("accountNo");
        JsonObject body = B2b2cHttpSupport.body(ctx);
        long version = body.getValue("version") instanceof Number n ? n.longValue() : -1L;
        JsonObject extraMeta = body.getJsonObject("extraMeta");
        return payoutAccountService.updateAccount(
                        B2b2cHttpSupport.merchantScope(principal),
                        principal,
                        accountNo,
                        body.getString("accountName"),
                        body.getString("accountHolder"),
                        body.getString("accountIdentifier"),
                        extraMeta,
                        version)
                .map(B2b2cJson::payoutAccount);
    }

    private Future<JsonObject> merchantDisablePayoutAccount(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.FINANCE_ROLES);
        String accountNo = ctx.pathParam("accountNo");
        return payoutAccountService.disableAccount(B2b2cHttpSupport.merchantScope(principal), principal, accountNo)
                .map(B2b2cJson::payoutAccount);
    }

    private Future<JsonObject> merchantSetDefaultPayoutAccount(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.FINANCE_ROLES);
        String accountNo = ctx.pathParam("accountNo");
        return payoutAccountService.setDefaultAccount(B2b2cHttpSupport.merchantScope(principal), principal, accountNo)
                .map(B2b2cJson::payoutAccount);
    }

    private Future<JsonObject> merchantApplyWithdrawal(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.FINANCE_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        Long amountCents = body.getValue("amountCents") instanceof Number n ? n.longValue() : null;
        return withdrawalService.applyWithdrawal(B2b2cHttpSupport.merchantScope(principal), principal,
                        body.getString("idempotencyKey"),
                        body.getString("settlementNo"),
                        amountCents,
                        body.getString("payoutAccountNo"))
                .map(B2b2cJson::withdrawalDetail);
    }

    private Future<JsonObject> merchantListWithdrawals(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.FINANCE_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        String status = (String) params.get("status");
        return withdrawalService.listMerchantWithdrawals(
                        B2b2cHttpSupport.merchantScope(principal), principal, status, page, pageSize)
                .map(B2b2cJson::withdrawalPage);
    }

    private Future<JsonObject> merchantCancelWithdrawal(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.FINANCE_ROLES);
        String withdrawalNo = ctx.pathParam("withdrawalNo");
        JsonObject body = B2b2cHttpSupport.body(ctx);
        String remark = body == null ? null : body.getString("remark");
        return withdrawalService.cancelWithdrawal(
                        B2b2cHttpSupport.merchantScope(principal), principal, withdrawalNo, remark)
                .map(B2b2cJson::withdrawalDetail);
    }

    private Future<JsonObject> adminListWithdrawals(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = B2b2cHttpSupport.parseOptionalId((String) params.get("merchantId"), "merchantId");
        String status = (String) params.get("status");
        return withdrawalService.listAdminWithdrawals(
                        B2b2cHttpSupport.adminScope(admin), merchantId, status, page, pageSize)
                .map(B2b2cJson::withdrawalPage);
    }

    private Future<JsonObject> adminApproveWithdrawalPayout(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        String withdrawalNo = ctx.pathParam("withdrawalNo");
        JsonObject body = B2b2cHttpSupport.body(ctx);
        String remark = body == null ? null : body.getString("remark");
        return withdrawalService.approveAndPayout(B2b2cHttpSupport.adminScope(admin), withdrawalNo, remark)
                .map(B2b2cJson::withdrawalDetail);
    }

    private Future<JsonObject> adminSyncWithdrawalPayout(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        String withdrawalNo = ctx.pathParam("withdrawalNo");
        return withdrawalService.syncPayout(B2b2cHttpSupport.adminScope(admin), withdrawalNo)
                .map(B2b2cJson::withdrawalDetail);
    }

    private Future<JsonObject> adminRejectWithdrawal(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        String withdrawalNo = ctx.pathParam("withdrawalNo");
        JsonObject body = B2b2cHttpSupport.body(ctx);
        String remark = body == null ? null : body.getString("remark");
        return withdrawalService.rejectOrFailWithdrawal(B2b2cHttpSupport.adminScope(admin), withdrawalNo, remark)
                .map(B2b2cJson::withdrawalDetail);
    }

    private Future<JsonObject> adminListCategoryCommissions(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        long merchantId = B2b2cHttpSupport.parsePositiveIdFromField(ctx.pathParam("merchantId"), "merchantId");
        return categoryCommissionService.listRules(B2b2cHttpSupport.adminScope(admin), merchantId)
                .map(B2b2cJson::categoryCommissionList);
    }

    private Future<JsonObject> adminUpsertCategoryCommission(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        long merchantId = B2b2cHttpSupport.parsePositiveIdFromField(ctx.pathParam("merchantId"), "merchantId");
        long categoryId = B2b2cHttpSupport.parsePositiveIdFromField(ctx.pathParam("categoryId"), "categoryId");
        JsonObject body = B2b2cHttpSupport.body(ctx);
        Integer commissionBps = body.getInteger("commissionBps");
        if (commissionBps == null) {
            throw ApiException.invalid("commissionBps", "commissionBps is required");
        }
        return categoryCommissionService.upsertRule(
                        B2b2cHttpSupport.adminScope(admin),
                        merchantId,
                        categoryId,
                        commissionBps,
                        body.getString("status"),
                        body.getString("remark"))
                .map(B2b2cJson::categoryCommissionRule);
    }

    private Future<JsonObject> adminDeleteCategoryCommission(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        long merchantId = B2b2cHttpSupport.parsePositiveIdFromField(ctx.pathParam("merchantId"), "merchantId");
        long categoryId = B2b2cHttpSupport.parsePositiveIdFromField(ctx.pathParam("categoryId"), "categoryId");
        return categoryCommissionService.deleteRule(B2b2cHttpSupport.adminScope(admin), merchantId, categoryId)
                .map(deleted -> new JsonObject()
                        .put("deleted", deleted)
                        .put("merchantId", Long.toUnsignedString(merchantId))
                        .put("categoryId", Long.toUnsignedString(categoryId)));
    }

    private Future<JsonObject> adminRunSettlementJob(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        Instant start = body != null && body.getString("periodStart") != null
                ? B2b2cHttpSupport.parseInstant(body.getString("periodStart"), "periodStart") : null;
        Instant end = body != null && body.getString("periodEnd") != null
                ? B2b2cHttpSupport.parseInstant(body.getString("periodEnd"), "periodEnd") : null;
        if ((start == null) != (end == null)) {
            throw ApiException.invalid(
                    "periodStart", "periodStart and periodEnd must both be provided or both omitted");
        }
        return settlementBatchService.runManual(B2b2cHttpSupport.adminScope(admin), start, end)
                .map(B2b2cJson::settlementJobRun);
    }

    private Future<JsonObject> adminListSettlementJobs(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return settlementBatchService.listJobRuns(B2b2cHttpSupport.adminScope(admin), page, pageSize)
                .map(B2b2cJson::settlementJobRunPage);
    }

    private Future<JsonObject> adminGetMerchantDebt(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        long merchantId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("merchantId"));
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return merchantDebtService.getMerchantDebtSummaryAndLogs(
                        B2b2cHttpSupport.adminScope(admin), merchantId, page, pageSize)
                .map(B2b2cJson::merchantDebtSummary);
    }

    private Future<JsonObject> adminRepayMerchantDebt(RoutingContext ctx) {
        AuthPrincipal admin = B2b2cHttpSupport.requireAdminPrincipal(ctx);
        long merchantId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("merchantId"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        long amountCents = body.getValue("amountCents") instanceof Number n ? n.longValue() : -1L;
        return merchantDebtService.repayDebtOffline(
                        B2b2cHttpSupport.adminScope(admin),
                        merchantId,
                        body.getString("idempotencyKey"),
                        amountCents,
                        body.getString("remark"))
                .map(B2b2cJson::repayDebtResult);
    }

    private Future<JsonObject> merchantGetDebt(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.FINANCE_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return merchantDebtService.getMerchantDebtSummaryAndLogs(
                        B2b2cHttpSupport.merchantScope(principal), principal.merchantId(), page, pageSize)
                .map(B2b2cJson::merchantDebtSummary);
    }

    private Future<Void> merchantExportOrdersCsv(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        OrderStatus status = B2b2cHttpSupport.parseEnum(
                (String) params.get("status"), OrderStatus.class, "status", null);
        Instant from = B2b2cHttpSupport.parseOptionalInstant((String) params.get("from"), "from");
        Instant to = B2b2cHttpSupport.parseOptionalInstant((String) params.get("to"), "to");
        boolean bom = !Boolean.FALSE.equals(params.get("bom"));
        return analyticsService.exportOrderItemsCsv(
                B2b2cHttpSupport.merchantScope(principal), status, principal.merchantId(), from, to, bom,
                ctx.response());
    }

    private Future<JsonObject> merchantGetFinancialOverview(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        Instant from = B2b2cHttpSupport.parseOptionalInstant((String) params.get("from"), "from");
        Instant to = B2b2cHttpSupport.parseOptionalInstant((String) params.get("to"), "to");
        return analyticsService.getFinancialOverview(
                        B2b2cHttpSupport.merchantScope(principal), from, to, principal.merchantId())
                .map(MallCoreJson::financialOverview);
    }

    private Future<JsonObject> merchantGetAnalyticsReport(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        Instant from = B2b2cHttpSupport.parseOptionalInstant((String) params.get("from"), "from");
        Instant to = B2b2cHttpSupport.parseOptionalInstant((String) params.get("to"), "to");
        return analyticsService.getAnalyticsReport(
                        B2b2cHttpSupport.merchantScope(principal), from, to, principal.merchantId())
                .map(MallCoreJson::analyticsReport);
    }

    private Future<JsonObject> merchantListProductSales(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        Instant from = B2b2cHttpSupport.parseOptionalInstant((String) params.get("from"), "from");
        Instant to = B2b2cHttpSupport.parseOptionalInstant((String) params.get("to"), "to");
        int limit = ((Number) params.getOrDefault("limit", 10)).intValue();
        return analyticsService.listProductSalesRank(
                        B2b2cHttpSupport.merchantScope(principal), from, to, principal.merchantId(), limit)
                .map(MallCoreJson::productSalesRankResponse);
    }
}
