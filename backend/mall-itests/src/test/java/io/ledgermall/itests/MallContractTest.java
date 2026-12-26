package io.ledgermall.itests;

import io.adminplatform.http.Contract;
import io.adminplatform.testkit.openapi.OpenApiTool;
import io.vertx.core.json.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;
import static org.junit.jupiter.api.Assertions.*;

final class MallContractTest {
    private static final Set<String> EXPECTED_OPERATIONS = Set.of(
            "mallRegisterMember",
            "mallLoginMember",
            "mallLogoutMember",
            "mallGetCurrentMember",
            "mallListMembers",
            "mallUpdateMemberStatus",
            "mallAdminListMemberTags",
            "mallAdminCreateMemberTag",
            "mallAdminUpdateMemberTag",
            "mallAdminDeleteMemberTag",
            "mallAdminListMemberGroups",
            "mallAdminCreateMemberGroup",
            "mallAdminUpdateMemberGroup",
            "mallAdminDeleteMemberGroup",
            "mallAdminBatchBindMemberTag",
            "mallAdminBatchBindMemberGroup",
            "mallAdminListMemberAuditLogs",
            "mallAdminGetMemberDetail",
            "mallAdminListMemberOrders",
            "mallAdminListMemberAfterSales",
            "mallAdminListMemberCoupons",
            "mallAdminPreviewMemberCouponGrant",
            "mallAdminListMemberCouponGrants",
            "mallAdminCreateMemberCouponGrant",
            "mallAdminGetMemberCouponGrant",
            "mallAdminRetryMemberCouponGrant",
            "mallListStoreCategories",
            "mallListStoreSpus",
            "mallGetStoreSpuDetail",
            "mallAdminListCategories",
            "mallAdminCreateCategory",
            "mallAdminUpdateCategory",
            "mallAdminListSpus",
            "mallAdminCreateSpu",
            "mallAdminGetSpu",
            "mallAdminUpdateSpu",
            "mallAdminAddSku",
            "mallAdminPublishSpu",
            "mallAdminAuditSpu",
            "mallAdminChangeSpuSaleStatus",
            "mallAdminListSpecTemplates",
            "mallAdminCreateSpecTemplate",
            "mallAdminUpdateSpecTemplate",
            "mallAdminPreviewSpecMatrix",
            "mallAdminCopySpuDraft",
            "mallAdminBatchChangeSpuSaleStatus",
            "mallAdminGetInventory",
            "mallAdminAdjustInventory",
            "mallAdminListInventoryLogs",
            // Phase D2 WeChat OAuth (7 endpoints)
            "mallGetWechatAuthorizeUrl",
            "mallWechatMpLogin",
            "mallWechatMiniappLogin",
            "mallWechatQuickBind",
            "mallListMemberOauthBindings",
            "mallBindMemberWechat",
            "mallUnbindMemberWechat",
            // Slice 1.3 (17 endpoints)
            "mallGetCart",
            "mallUpsertCartItem",
            "mallRemoveCartItem",
            "mallAdminCreateCouponTemplate",
            "mallAdminListCouponTemplates",
            "mallListCouponTemplates",
            "mallClaimCoupon",
            "mallListMyCoupons",
            "mallPreviewOrder",
            "mallPlaceOrder",
            "mallListMyOrders",
            "mallGetMyOrder",
            "mallCancelPayOrder",
            "mallConfirmBalancePayment",
            "mallCompleteOrder",
            "mallPaymentCallback",
            "mallAdminListOrders",
            "mallAdminGetOrder",
            // Slice 1.4 (17 endpoints)
            "mallAdminCreateShippingTemplate",
            "mallAdminListShippingTemplates",
            "mallAdminUpdateShippingTemplate",
            "mallAdminCreateShipment",
            "mallAdminListOrderShipments",
            "mallListMyOrderShipments",
            "mallApplyAfterSale",
            "mallListMyAfterSales",
            "mallGetMyAfterSale",
            "mallCancelAfterSale",
            "mallSubmitReturnShipment",
            "mallEscalateAfterSale",
            "mallAdminListAfterSales",
            "mallAdminGetAfterSale",
            "mallAdminMerchantReviewAfterSale",
            "mallAdminConfirmReturnReceipt",
            "mallAdminArbitrateAfterSale",
            "mallAdminRetryAfterSaleRefund",
            // Phase 2B ops reconciliation (2 endpoints)
            "mallAdminListOpsReconcileLogs",
            "mallAdminTriggerOpsReconcile",
            // Slice S1-A real payment channels, callbacks, compensation & T+1 bills (9 endpoints)
            "mallListPaymentChannels",
            "mallGetPayOrder",
            "mallAdminListPaymentChannels",
            "mallAdminUpdatePaymentChannel",
            "mallAdminListPaymentCallbacks",
            "mallAdminTriggerPaymentCompensate",
            "mallAdminReconcileChannelBill",
            "mallAdminListChannelBills",
            "mallAdminListChannelBillItems",
            // Slice S1-B media, regions, addresses, express carriers, logistics tracks, shops & favorites (19 endpoints)
            "mallGetStoreShop",
            "mallListStoreShopSpus",
            "mallGetRegionTree",
            "mallListExpressCarriers",
            "mallListMyAddresses",
            "mallCreateMyAddress",
            "mallUpdateMyAddress",
            "mallDeleteMyAddress",
            "mallSetDefaultMyAddress",
            "mallListMyFavorites",
            "mallGetFavoriteStatus",
            "mallAddFavorite",
            "mallRemoveFavorite",
            "mallPresignMedia",
            "mallConfirmMedia",
            "mallAdminPresignMedia",
            "mallAdminConfirmMedia",
            "mallAdminListMediaLibrary",
            "mallAdminCategorizeMedia",
            "mallAdminDeleteMedia",
            "mallGetMyShipmentTracks",
            "mallAdminGetShipmentTracks",
            // Slice S2 reviews, guarantees, financial overview & streaming CSV export (14 endpoints)
            "mallCreateOrderReview",
            "mallListMyReviews",
            "mallListStoreSpuReviews",
            "mallAdminListReviews",
            "mallAdminReplyReview",
            "mallAdminUpdateReviewStatus",
            "mallListStoreGuarantees",
            "mallAdminListGuarantees",
            "mallAdminCreateGuarantee",
            "mallAdminUpdateGuarantee",
            "mallAdminBindSpuGuarantees",
            "mallAdminGetFinancialOverview",
            "mallAdminListProductSales",
            "mallRecordAnalyticsEvent",
            "mallAdminGetAnalyticsReport",
            "mallAdminRecomputeAnalytics",
            "mallGetPickupOptions",
            "mallIssuePickupCredential",
            "mallAdminLookupPickupVerification",
            "mallAdminConfirmPickupVerification",
            "mallAdminListPickupVerificationLogs",
            "mallAdminGetPickupSetting",
            "mallAdminUpdatePickupSetting",
            "mallAdminListPickupStores",
            "mallAdminCreatePickupStore",
            "mallAdminGetPickupStore",
            "mallAdminUpdatePickupStore",
            "mallAdminReplacePickupStoreProducts",
            "mallAdminCreatePickupStaff",
            "mallAdminUpdatePickupStaff",
            "mallAdminDisablePickupStaff",
            "mallAdminExportOrdersCsv",
            // Slice S3 seckill, two-level distribution, light ops slots & platform agreements (23 endpoints)
            "mallListStoreSeckillActivities",
            "mallGetStoreSeckillActivity",
            "mallPlaceSeckillOrder",
            "mallListStoreGroupBuyActivities",
            "mallGetStoreGroupBuyActivity",
            "mallGetGroupBuyGroup",
            "mallListStoreGroupBuyGroups",
            "mallGetGroupBuyGroupShare",
            "mallListMyGroupBuys",
            "mallPlaceGroupBuyOrder",
            "mallAdminListGroupBuyActivities",
            "mallAdminCreateGroupBuyActivity",
            "mallAdminUpdateGroupBuyActivity",
            "mallAdminUpsertGroupBuyItem",
            "mallAdminListGroupBuyGroups",
            "mallBindDistributorReferrer",
            "mallGetMyDistributionProfile",
            "mallListMyDistributionOrders",
            "mallGetHomeLayout", "mallPreviewHomeLayout", "mallGetShopHomeLayout", "mallPreviewShopHomeLayout",
            "mallAdminGetHomeLayout", "mallAdminSaveHomeLayout",
            "mallAdminIssueLayoutTicket", "mallAdminPublishHomeLayout",
            "mallListArticles", "mallGetArticle", "mallAdminListArticles", "mallAdminSaveArticle",
            "mallAdminChangeArticleStatus", "mallAdminSaveArticleCategory", "mallAdminDeleteArticleCategory",
            "mallListStoreOpsSlots",
            "mallListStoreAgreements",
            "mallGetStoreAgreement",
            "mallAdminListSeckillActivities",
            "mallAdminCreateSeckillActivity",
            "mallAdminUpdateSeckillActivity",
            "mallAdminUpsertSeckillItem",
            "mallAdminGetDistributionConfig",
            "mallAdminUpdateDistributionConfig",
            "mallAdminListDistributors",
            "mallAdminListDistributionOrders",
            "mallAdminListOpsSlots",
            "mallAdminCreateOpsSlot",
            "mallAdminUpdateOpsSlot",
            "mallAdminDeleteOpsSlot",
            "mallAdminListAgreements",
            "mallAdminUpsertAgreement",
            // Phase A4 Prometheus observability & Outbox dead-letter governance (4 endpoints)
            "mallAdminGetOpsHealthSummary",
            "mallAdminListOutboxEvents",
            "mallAdminRetryOutboxEvent",
            "mallAdminBatchRetryOutboxEvents",
            // Phase C1 Notification center & three-portal inbox (8 core endpoints)
            "mallGetNotificationUnreadCount",
            "mallListNotifications",
            "mallMarkNotificationRead",
            "mallMarkAllNotificationsRead",
            "mallAdminGetNotificationUnreadCount",
            "mallAdminListNotifications",
            "mallAdminMarkNotificationRead",
            "mallAdminMarkAllNotificationsRead",
            // Phase C2 Multi-channel notification templates & delivery logs (6 core endpoints)
            "mallAdminListNotificationChannels",
            "mallAdminListNotificationTemplates",
            "mallAdminUpsertNotificationTemplate",
            "mallAdminTestNotificationTemplate",
            "mallAdminListNotificationDeliveryLogs",
            "mallAdminRetryNotificationDeliveryLog",
            // Phase C3 Risk Control: Captcha, Rate Limiting, Blacklist (9 core endpoints)
            "mallIssueCaptcha",
            "mallVerifyCaptcha",
            "mallGetCaptchaPolicy",
            "mallAdminListRiskBlacklist",
            "mallAdminUpsertRiskBlacklist",
            "mallAdminDeleteRiskBlacklist",
            "mallAdminGetRiskConfig",
            "mallAdminUpdateRiskConfig",
            "mallAdminGetRiskPolicies",
            // Phase C4 Meilisearch Full-Text Search & Index Rebuild (5 core endpoints)
            "mallSearchStoreSpus",
            "mallSuggestStoreSpus",
            "mallAdminListSearchRebuildJobs",
            "mallAdminTriggerSearchRebuild",
            "mallAdminGetSearchRebuildJob",
            // Phase C5 Electronic Invoice Management (13 core endpoints)
            "mallListInvoiceTitles",
            "mallCreateInvoiceTitle",
            "mallUpdateInvoiceTitle",
            "mallDeleteInvoiceTitle",
            "mallSetDefaultInvoiceTitle",
            "mallListMyInvoices",
            "mallApplyInvoice",
            "mallGetOrderInvoice",
            "mallAdminListInvoices",
            "mallAdminGetInvoice",
            "mallAdminIssueInvoice",
            "mallAdminRedFlushInvoice",
            "mallAdminRejectInvoice");

    private static final Set<String> EXPECTED_B2C_OPERATIONS = Set.of(
            "mallB2cAdminListTiers",
            "mallB2cAdminUpdateTier",
            "mallB2cAdminGetMemberLoyalty",
            "mallB2cAdminAdjustMemberPoints",
            "mallB2cGetMyLoyalty",
            "mallB2cListMyPointsLedger",
            "mallB2cRedeemCoupon",
            "mallB2cAdminListCheckinRules",
            "mallB2cAdminCreateCheckinRule",
            "mallB2cGetMyCheckinStatus",
            "mallB2cCheckin",
            "mallB2cListMyCheckinHistory");

    private static final Set<String> EXPECTED_B2B2C_OPERATIONS = Set.of(
            "mallB2b2cSubmitOnboardingApplication",
            "mallAdminListMerchantApplications",
            "mallAdminReviewMerchantApplication",
            "mallAdminListMerchants",
            "mallAdminGetMerchant",
            "mallAdminUpdateMerchantStatus",
            "mallAdminUpdateMerchantCommission",
            "mallMerchantLogin",
            "mallMerchantLogout",
            "mallMerchantMe",
            "mallMerchantCreateOperator",
            "mallMerchantUpdateOperatorStatus",
            "mallMerchantListSpus",
            "mallMerchantCreateSpu",
            "mallMerchantGetSpu",
            "mallMerchantUpdateSpu",
            "mallMerchantAddSku",
            "mallMerchantPublishSpu",
            "mallMerchantChangeSpuSaleStatus",
            "mallMerchantListSpecTemplates",
            "mallMerchantCreateSpecTemplate",
            "mallMerchantUpdateSpecTemplate",
            "mallMerchantPreviewSpecMatrix",
            "mallMerchantCopySpuDraft",
            "mallMerchantBatchChangeSpuSaleStatus",
            "mallMerchantGetInventory",
            "mallMerchantAdjustInventory",
            "mallMerchantListInventoryLogs",
            "mallMerchantListShippingTemplates",
            "mallMerchantCreateShippingTemplate",
            "mallMerchantUpdateShippingTemplate",
            "mallMerchantListCouponTemplates",
            "mallMerchantCreateCouponTemplate",
            "mallMerchantListOrders",
            "mallMerchantGetOrder",
            "mallMerchantListOrderShipments",
            "mallMerchantCreateShipment",
            "mallMerchantListAfterSales",
            "mallMerchantGetAfterSale",
            "mallMerchantReviewAfterSale",
            "mallMerchantConfirmReturnReceipt",
            "mallMerchantRetryAfterSaleRefund",
            "mallAdminGenerateSettlement",
            "mallAdminListSettlements",
            "mallMerchantListSettlements",
            "mallMerchantConfirmSettlement",
            "mallMerchantApplyWithdrawal",
            "mallMerchantListWithdrawals",
            "mallMerchantCancelWithdrawal",
            "mallAdminListWithdrawals",
            "mallAdminApproveWithdrawalPayout",
            "mallAdminRejectWithdrawal",
            // Phase 2B category commissions & batch settlement jobs (5 endpoints)
            "mallAdminListMerchantCategoryCommissions",
            "mallAdminUpsertMerchantCategoryCommission",
            "mallAdminDeleteMerchantCategoryCommission",
            "mallAdminRunSettlementJob",
            "mallAdminListSettlementJobs",
            // Merchant clawback debt & offline repay (3 endpoints)
            "mallAdminGetMerchantDebt",
            "mallAdminRepayMerchantDebt",
            "mallMerchantGetDebt",
            // Slice S1-A merchant payout accounts & withdrawal payout sync (6 endpoints)
            "mallMerchantListPayoutAccounts",
            "mallMerchantCreatePayoutAccount",
            "mallMerchantUpdatePayoutAccount",
            "mallMerchantDisablePayoutAccount",
            "mallMerchantSetDefaultPayoutAccount",
            "mallAdminSyncWithdrawalPayout",
            // Slice S1-B merchant shipment tracks & media upload (3 endpoints)
            "mallMerchantGetShipmentTracks",
            "mallMerchantPresignMedia",
            "mallMerchantConfirmMedia",
            "mallMerchantListMediaLibrary",
            "mallMerchantGetHomeLayout",
            "mallMerchantSaveHomeLayout",
            "mallMerchantIssueLayoutTicket",
            "mallMerchantPublishHomeLayout",
            "mallMerchantCategorizeMedia",
            "mallMerchantDeleteMedia",
            // Slice S2 merchant governance, deposit, shop categories, reviews, settlement cancel & exports (19 endpoints)
            "mallAdminUpdateMerchantGovernance",
            "mallAdminGetMerchantDeposit",
            "mallAdminOperateMerchantDeposit",
            "mallMerchantGetDeposit",
            "mallMerchantListShopCategories",
            "mallMerchantCreateShopCategory",
            "mallMerchantUpdateShopCategory",
            "mallMerchantBindSpuShopCategories",
            "mallMerchantBindSpuGuarantees",
            "mallB2b2cListShopCategories",
            "mallB2b2cListShopSpus",
            "mallMerchantListReviews",
            "mallMerchantReplyReview",
            "mallAdminCancelSettlement",
            "mallAdminExportSettlementsCsv",
            "mallMerchantExportSettlementsCsv",
            "mallMerchantExportOrdersCsv",
            "mallMerchantGetFinancialOverview",
            "mallMerchantListProductSales",
            "mallMerchantGetAnalyticsReport",
            // Phase I1 merchant pickup stores
            "mallMerchantGetPickupSetting",
            "mallMerchantListPickupStores",
            "mallMerchantCreatePickupStore",
            "mallMerchantGetPickupStore",
            "mallMerchantUpdatePickupStore",
            "mallMerchantReplacePickupStoreProducts",
            "mallMerchantCreatePickupStaff",
            "mallMerchantUpdatePickupStaff",
            "mallMerchantDisablePickupStaff",
            "mallMerchantLookupPickupVerification",
            "mallMerchantConfirmPickupVerification",
            "mallMerchantListPickupVerificationLogs",
            // Slice S3 merchant seckill management (3 endpoints)
            "mallMerchantListSeckillActivities",
            "mallMerchantCreateSeckillActivity",
            "mallMerchantUpsertSeckillItem",
            // Phase H1 merchant group-buy management (4 endpoints)
            "mallMerchantListGroupBuyActivities",
            "mallMerchantCreateGroupBuyActivity",
            "mallMerchantUpdateGroupBuyActivity",
            "mallMerchantUpsertGroupBuyItem",
            "mallMerchantListGroupBuyGroups",
            // Phase C1 merchant inbox (4 endpoints)
            "mallMerchantGetNotificationUnreadCount",
            "mallMerchantListNotifications",
            "mallMerchantMarkNotificationRead",
            "mallMerchantMarkAllNotificationsRead",
            // Phase C5 merchant invoices (5 endpoints)
            "mallMerchantListInvoices",
            "mallMerchantGetInvoice",
            "mallMerchantIssueInvoice",
            "mallMerchantRedFlushInvoice",
            "mallMerchantRejectInvoice");

    @Test
    @SuppressWarnings("unchecked")
    void mallYamlMatchesBundledJsonMergesWithBaseAndAlignsPermissions(@TempDir Path tempDir) throws Exception {
        Path root = repoRoot();
        Path yamlPath = root.resolve("contracts/mall-core.yaml");
        Path b2cYamlPath = root.resolve("contracts/mall-b2c.yaml");
        Path bundledJsonPath = root.resolve("backend/mall-extension/src/main/resources/META-INF/contracts/mall-core.json");
        Path bundledB2cJsonPath = root.resolve("backend/mall-b2c/src/main/resources/META-INF/contracts/mall-b2c.json");
        assertTrue(Files.isRegularFile(yamlPath));
        assertTrue(Files.isRegularFile(b2cYamlPath));
        assertTrue(Files.isRegularFile(bundledJsonPath));
        assertTrue(Files.isRegularFile(bundledB2cJsonPath));

        Map<String, Object> parsedYaml = new Yaml().load(Files.readString(yamlPath));
        String regeneratedJson = OpenApiTool.toContractJson(parsedYaml);
        assertEquals(new JsonObject(Files.readString(bundledJsonPath)), new JsonObject(regeneratedJson),
                "mall-core.json has drifted from contracts/mall-core.yaml; re-run scripts/mall-openapi.sh");

        Map<String, Object> parsedB2cYaml = new Yaml().load(Files.readString(b2cYamlPath));
        String regeneratedB2cJson = OpenApiTool.toContractJson(parsedB2cYaml);
        assertEquals(new JsonObject(Files.readString(bundledB2cJsonPath)), new JsonObject(regeneratedB2cJson),
                "mall-b2c.json has drifted from contracts/mall-b2c.yaml; re-run scripts/mall-openapi.sh");

        Contract merged = Contract.load(List.of(
                "META-INF/contracts/mall-core.json",
                "META-INF/contracts/mall-b2c.json"));
        Map<String, Contract.Operation> byId = merged.operations().stream()
                .collect(Collectors.toMap(Contract.Operation::id, op -> op));

        assertTrue(byId.containsKey("liveness"));
        assertTrue(byId.containsKey("listSystemModules"));

        List<Contract.Operation> mallOps = merged.operations().stream()
                .filter(op -> op.extension() && op.path().startsWith("/api/v1/mall/"))
                .toList();
        assertEquals(264, mallOps.size());
        Set<String> expectedPathA = new java.util.HashSet<>(EXPECTED_OPERATIONS);
        expectedPathA.addAll(EXPECTED_B2C_OPERATIONS);
        assertEquals(expectedPathA, mallOps.stream().map(Contract.Operation::id).collect(Collectors.toSet()));

        // Slice 1.1 auth & member routes
        assertPublic(byId.get("mallRegisterMember"));
        assertPublic(byId.get("mallLoginMember"));
        assertSecured(byId.get("mallLogoutMember"), "mallBearerAuth", null);
        assertSecured(byId.get("mallGetCurrentMember"), "mallBearerAuth", null);
        assertPublic(byId.get("mallGetWechatAuthorizeUrl"));
        assertPublic(byId.get("mallWechatMpLogin"));
        assertPublic(byId.get("mallWechatMiniappLogin"));
        assertPublic(byId.get("mallWechatQuickBind"));
        assertSecured(byId.get("mallListMemberOauthBindings"), "mallBearerAuth", null);
        assertSecured(byId.get("mallBindMemberWechat"), "mallBearerAuth", null);
        assertSecured(byId.get("mallUnbindMemberWechat"), "mallBearerAuth", null);
        assertSecured(byId.get("mallListMembers"), "bearerAuth", "mall:member:read");
        assertSecured(byId.get("mallUpdateMemberStatus"), "bearerAuth", "mall:member:write");
        assertSecured(byId.get("mallAdminListMemberTags"), "bearerAuth", "mall:member:read");
        assertSecured(byId.get("mallAdminCreateMemberTag"), "bearerAuth", "mall:member:write");
        assertSecured(byId.get("mallAdminUpdateMemberTag"), "bearerAuth", "mall:member:write");
        assertSecured(byId.get("mallAdminDeleteMemberTag"), "bearerAuth", "mall:member:write");
        assertSecured(byId.get("mallAdminListMemberGroups"), "bearerAuth", "mall:member:read");
        assertSecured(byId.get("mallAdminCreateMemberGroup"), "bearerAuth", "mall:member:write");
        assertSecured(byId.get("mallAdminUpdateMemberGroup"), "bearerAuth", "mall:member:write");
        assertSecured(byId.get("mallAdminDeleteMemberGroup"), "bearerAuth", "mall:member:write");
        assertSecured(byId.get("mallAdminBatchBindMemberTag"), "bearerAuth", "mall:member:write");
        assertSecured(byId.get("mallAdminBatchBindMemberGroup"), "bearerAuth", "mall:member:write");
        assertSecured(byId.get("mallAdminListMemberAuditLogs"), "bearerAuth", "mall:member:read");
        assertSecured(byId.get("mallAdminGetMemberDetail"), "bearerAuth", "mall:member:read");
        assertSecured(byId.get("mallAdminListMemberOrders"), "bearerAuth", "mall:member:read");
        assertSecured(byId.get("mallAdminListMemberAfterSales"), "bearerAuth", "mall:member:read");
        assertSecured(byId.get("mallAdminListMemberCoupons"), "bearerAuth", "mall:member:read");
        assertSecured(byId.get("mallAdminPreviewMemberCouponGrant"), "bearerAuth", "mall:coupon:write");
        assertSecured(byId.get("mallAdminListMemberCouponGrants"), "bearerAuth", "mall:coupon:read");
        assertSecured(byId.get("mallAdminCreateMemberCouponGrant"), "bearerAuth", "mall:coupon:write");
        assertSecured(byId.get("mallAdminGetMemberCouponGrant"), "bearerAuth", "mall:coupon:read");
        assertSecured(byId.get("mallAdminRetryMemberCouponGrant"), "bearerAuth", "mall:coupon:write");

        // Slice 1.2 C-end public catalog routes
        assertPublic(byId.get("mallListStoreCategories"));
        assertPublic(byId.get("mallListStoreSpus"));
        assertPublic(byId.get("mallSearchStoreSpus"));
        assertPublic(byId.get("mallSuggestStoreSpus"));
        assertPublic(byId.get("mallGetStoreSpuDetail"));

        // Slice 1.2 B-end category, product governance, and inventory routes
        assertSecured(byId.get("mallAdminListCategories"), "bearerAuth", "mall:category:read");
        assertSecured(byId.get("mallAdminCreateCategory"), "bearerAuth", "mall:category:write");
        assertSecured(byId.get("mallAdminUpdateCategory"), "bearerAuth", "mall:category:write");
        assertSecured(byId.get("mallAdminListSpus"), "bearerAuth", "mall:product:read");
        assertSecured(byId.get("mallAdminCreateSpu"), "bearerAuth", "mall:product:write");
        assertSecured(byId.get("mallAdminGetSpu"), "bearerAuth", "mall:product:read");
        assertSecured(byId.get("mallAdminUpdateSpu"), "bearerAuth", "mall:product:write");
        assertSecured(byId.get("mallAdminAddSku"), "bearerAuth", "mall:product:write");
        assertSecured(byId.get("mallAdminPublishSpu"), "bearerAuth", "mall:product:write");

        // Phase C3 Risk Control routes
        assertPublic(byId.get("mallIssueCaptcha"));
        assertPublic(byId.get("mallVerifyCaptcha"));
        assertPublic(byId.get("mallGetCaptchaPolicy"));
        assertSecured(byId.get("mallAdminListRiskBlacklist"), "bearerAuth", "mall:risk:read");
        assertSecured(byId.get("mallAdminUpsertRiskBlacklist"), "bearerAuth", "mall:risk:write");
        assertSecured(byId.get("mallAdminDeleteRiskBlacklist"), "bearerAuth", "mall:risk:write");
        assertSecured(byId.get("mallAdminGetRiskConfig"), "bearerAuth", "mall:risk:read");
        assertSecured(byId.get("mallAdminUpdateRiskConfig"), "bearerAuth", "mall:risk:write");
        assertSecured(byId.get("mallAdminGetRiskPolicies"), "bearerAuth", "mall:risk:read");
        assertSecured(byId.get("mallAdminListSearchRebuildJobs"), "bearerAuth", "mall:search:read");
        assertSecured(byId.get("mallAdminTriggerSearchRebuild"), "bearerAuth", "mall:search:write");
        assertSecured(byId.get("mallAdminGetSearchRebuildJob"), "bearerAuth", "mall:search:read");
        assertSecured(byId.get("mallAdminAuditSpu"), "bearerAuth", "mall:product:audit");
        assertSecured(byId.get("mallAdminChangeSpuSaleStatus"), "bearerAuth", "mall:product:write");
        assertSecured(byId.get("mallAdminListSpecTemplates"), "bearerAuth", "mall:product:read");
        assertSecured(byId.get("mallAdminCreateSpecTemplate"), "bearerAuth", "mall:product:write");
        assertSecured(byId.get("mallAdminUpdateSpecTemplate"), "bearerAuth", "mall:product:write");
        assertSecured(byId.get("mallAdminPreviewSpecMatrix"), "bearerAuth", "mall:product:read");
        assertSecured(byId.get("mallAdminCopySpuDraft"), "bearerAuth", "mall:product:write");
        assertSecured(byId.get("mallAdminBatchChangeSpuSaleStatus"), "bearerAuth", "mall:product:write");
        assertSecured(byId.get("mallAdminGetInventory"), "bearerAuth", "mall:inventory:read");
        assertSecured(byId.get("mallAdminAdjustInventory"), "bearerAuth", "mall:inventory:write");
        assertSecured(byId.get("mallAdminListInventoryLogs"), "bearerAuth", "mall:inventory:read");

        // Slice 1.3 cart, coupons, orders & payments routes
        assertSecured(byId.get("mallGetCart"), "mallBearerAuth", null);
        assertSecured(byId.get("mallUpsertCartItem"), "mallBearerAuth", null);
        assertSecured(byId.get("mallRemoveCartItem"), "mallBearerAuth", null);
        assertSecured(byId.get("mallAdminCreateCouponTemplate"), "bearerAuth", "mall:coupon:write");
        assertSecured(byId.get("mallAdminListCouponTemplates"), "bearerAuth", "mall:coupon:read");
        assertPublic(byId.get("mallListCouponTemplates"));
        assertSecured(byId.get("mallClaimCoupon"), "mallBearerAuth", null);
        assertSecured(byId.get("mallListMyCoupons"), "mallBearerAuth", null);
        assertSecured(byId.get("mallPreviewOrder"), "mallBearerAuth", null);
        assertSecured(byId.get("mallPlaceOrder"), "mallBearerAuth", null);
        assertSecured(byId.get("mallListMyOrders"), "mallBearerAuth", null);
        assertSecured(byId.get("mallGetMyOrder"), "mallBearerAuth", null);
        assertSecured(byId.get("mallCancelPayOrder"), "mallBearerAuth", null);
        assertSecured(byId.get("mallConfirmBalancePayment"), "mallBearerAuth", null);
        assertSecured(byId.get("mallCompleteOrder"), "mallBearerAuth", null);
        assertPublic(byId.get("mallPaymentCallback"));
        assertSecured(byId.get("mallAdminListOrders"), "bearerAuth", "mall:order:read");
        assertSecured(byId.get("mallAdminGetOrder"), "bearerAuth", "mall:order:read");

        // Slice 1.4 shipping templates, shipments & after-sales routes
        assertSecured(byId.get("mallAdminCreateShippingTemplate"), "bearerAuth", "mall:shipping:write");
        assertSecured(byId.get("mallAdminListShippingTemplates"), "bearerAuth", "mall:shipping:read");
        assertSecured(byId.get("mallAdminUpdateShippingTemplate"), "bearerAuth", "mall:shipping:write");
        assertSecured(byId.get("mallAdminCreateShipment"), "bearerAuth", "mall:shipment:write");
        assertSecured(byId.get("mallAdminListOrderShipments"), "bearerAuth", "mall:shipment:read");
        assertSecured(byId.get("mallListMyOrderShipments"), "mallBearerAuth", null);
        assertSecured(byId.get("mallApplyAfterSale"), "mallBearerAuth", null);
        assertSecured(byId.get("mallListMyAfterSales"), "mallBearerAuth", null);
        assertSecured(byId.get("mallGetMyAfterSale"), "mallBearerAuth", null);
        assertSecured(byId.get("mallCancelAfterSale"), "mallBearerAuth", null);
        assertSecured(byId.get("mallSubmitReturnShipment"), "mallBearerAuth", null);
        assertSecured(byId.get("mallEscalateAfterSale"), "mallBearerAuth", null);
        assertSecured(byId.get("mallAdminListAfterSales"), "bearerAuth", "mall:after-sale:read");
        assertSecured(byId.get("mallAdminGetAfterSale"), "bearerAuth", "mall:after-sale:read");
        assertSecured(byId.get("mallAdminMerchantReviewAfterSale"), "bearerAuth", "mall:after-sale:write");
        assertSecured(byId.get("mallAdminConfirmReturnReceipt"), "bearerAuth", "mall:after-sale:write");
        assertSecured(byId.get("mallAdminArbitrateAfterSale"), "bearerAuth", "mall:after-sale:arbitrate");
        assertSecured(byId.get("mallAdminRetryAfterSaleRefund"), "bearerAuth", "mall:after-sale:write");
        assertSecured(byId.get("mallAdminListOpsReconcileLogs"), "bearerAuth", "mall:ops:read");
        assertSecured(byId.get("mallAdminTriggerOpsReconcile"), "bearerAuth", "mall:ops:write");

        // Slice S1-A payment channels & reconciliation (9 endpoints)
        assertPublic(byId.get("mallListPaymentChannels"));
        assertSecured(byId.get("mallGetPayOrder"), "mallBearerAuth", null);
        assertSecured(byId.get("mallAdminListPaymentChannels"), "bearerAuth", "mall:ops:read");
        assertSecured(byId.get("mallAdminUpdatePaymentChannel"), "bearerAuth", "mall:ops:write");
        assertSecured(byId.get("mallAdminListPaymentCallbacks"), "bearerAuth", "mall:ops:read");
        assertSecured(byId.get("mallAdminTriggerPaymentCompensate"), "bearerAuth", "mall:ops:write");
        assertSecured(byId.get("mallAdminReconcileChannelBill"), "bearerAuth", "mall:ops:write");
        assertSecured(byId.get("mallAdminListChannelBills"), "bearerAuth", "mall:ops:read");
        assertSecured(byId.get("mallAdminListChannelBillItems"), "bearerAuth", "mall:ops:read");

        // Slice S1-B routes (19 endpoints)
        assertPublic(byId.get("mallGetStoreShop"));
        assertPublic(byId.get("mallListStoreShopSpus"));
        assertPublic(byId.get("mallGetRegionTree"));
        assertPublic(byId.get("mallListExpressCarriers"));
        assertSecured(byId.get("mallListMyAddresses"), "mallBearerAuth", null);
        assertSecured(byId.get("mallCreateMyAddress"), "mallBearerAuth", null);
        assertSecured(byId.get("mallUpdateMyAddress"), "mallBearerAuth", null);
        assertSecured(byId.get("mallDeleteMyAddress"), "mallBearerAuth", null);
        assertSecured(byId.get("mallSetDefaultMyAddress"), "mallBearerAuth", null);
        assertSecured(byId.get("mallListMyFavorites"), "mallBearerAuth", null);
        assertSecured(byId.get("mallGetFavoriteStatus"), "mallBearerAuth", null);
        assertSecured(byId.get("mallAddFavorite"), "mallBearerAuth", null);
        assertSecured(byId.get("mallRemoveFavorite"), "mallBearerAuth", null);
        assertSecured(byId.get("mallPresignMedia"), "mallBearerAuth", null);
        assertSecured(byId.get("mallConfirmMedia"), "mallBearerAuth", null);
        assertSecured(byId.get("mallAdminPresignMedia"), "bearerAuth", "mall:media:write");
        assertSecured(byId.get("mallAdminConfirmMedia"), "bearerAuth", "mall:media:write");
        assertSecured(byId.get("mallAdminListMediaLibrary"), "bearerAuth", "mall:media:write");
        assertSecured(byId.get("mallAdminCategorizeMedia"), "bearerAuth", "mall:media:write");
        assertSecured(byId.get("mallAdminDeleteMedia"), "bearerAuth", "mall:media:write");
        assertSecured(byId.get("mallGetMyShipmentTracks"), "mallBearerAuth", null);
        assertSecured(byId.get("mallAdminGetShipmentTracks"), "bearerAuth", "mall:shipment:read");

        // Slice S2 routes (14 endpoints)
        assertSecured(byId.get("mallCreateOrderReview"), "mallBearerAuth", null);
        assertSecured(byId.get("mallListMyReviews"), "mallBearerAuth", null);
        assertPublic(byId.get("mallListStoreSpuReviews"));
        assertSecured(byId.get("mallAdminListReviews"), "bearerAuth", "mall:review:read");
        assertSecured(byId.get("mallAdminReplyReview"), "bearerAuth", "mall:review:write");
        assertSecured(byId.get("mallAdminUpdateReviewStatus"), "bearerAuth", "mall:review:write");
        assertPublic(byId.get("mallListStoreGuarantees"));
        assertSecured(byId.get("mallAdminListGuarantees"), "bearerAuth", "mall:guarantee:read");
        assertSecured(byId.get("mallAdminCreateGuarantee"), "bearerAuth", "mall:guarantee:write");
        assertSecured(byId.get("mallAdminUpdateGuarantee"), "bearerAuth", "mall:guarantee:write");
        assertSecured(byId.get("mallAdminBindSpuGuarantees"), "bearerAuth", "mall:product:write");
        assertSecured(byId.get("mallAdminGetFinancialOverview"), "bearerAuth", "mall:analytics:read");
        assertSecured(byId.get("mallAdminListProductSales"), "bearerAuth", "mall:analytics:read");
        assertPublic(byId.get("mallRecordAnalyticsEvent"));
        assertSecured(byId.get("mallAdminGetAnalyticsReport"), "bearerAuth", "mall:analytics:read");
        assertSecured(byId.get("mallAdminRecomputeAnalytics"), "bearerAuth", "mall:analytics:write");
        assertPublic(byId.get("mallGetPickupOptions"));
        assertSecured(byId.get("mallIssuePickupCredential"), "mallBearerAuth", null);
        assertSecured(byId.get("mallAdminLookupPickupVerification"), "bearerAuth", "mall:pickup:verify");
        assertSecured(byId.get("mallAdminConfirmPickupVerification"), "bearerAuth", "mall:pickup:verify");
        assertSecured(byId.get("mallAdminListPickupVerificationLogs"), "bearerAuth", "mall:pickup:verify");
        assertSecured(byId.get("mallAdminGetPickupSetting"), "bearerAuth", "mall:pickup:read");
        assertSecured(byId.get("mallAdminUpdatePickupSetting"), "bearerAuth", "mall:pickup:write");
        assertSecured(byId.get("mallAdminListPickupStores"), "bearerAuth", "mall:pickup:read");
        assertSecured(byId.get("mallAdminCreatePickupStore"), "bearerAuth", "mall:pickup:write");
        assertSecured(byId.get("mallAdminGetPickupStore"), "bearerAuth", "mall:pickup:read");
        assertSecured(byId.get("mallAdminUpdatePickupStore"), "bearerAuth", "mall:pickup:write");
        assertSecured(byId.get("mallAdminReplacePickupStoreProducts"), "bearerAuth", "mall:pickup:write");
        assertSecured(byId.get("mallAdminCreatePickupStaff"), "bearerAuth", "mall:pickup:write");
        assertSecured(byId.get("mallAdminUpdatePickupStaff"), "bearerAuth", "mall:pickup:write");
        assertSecured(byId.get("mallAdminDisablePickupStaff"), "bearerAuth", "mall:pickup:write");
        assertSecured(byId.get("mallAdminExportOrdersCsv"), "bearerAuth", "mall:order:read");
        assertTrue(byId.get("mallAdminExportOrdersCsv").noTimeout());

        // Slice S3 routes (23 endpoints)
        assertPublic(byId.get("mallListStoreSeckillActivities"));
        assertPublic(byId.get("mallGetStoreSeckillActivity"));
        assertSecured(byId.get("mallPlaceSeckillOrder"), "mallBearerAuth", null);
        assertSecured(byId.get("mallBindDistributorReferrer"), "mallBearerAuth", null);
        assertSecured(byId.get("mallGetMyDistributionProfile"), "mallBearerAuth", null);
        assertSecured(byId.get("mallListMyDistributionOrders"), "mallBearerAuth", null);
        assertPublic(byId.get("mallGetHomeLayout"));
        assertPublic(byId.get("mallPreviewHomeLayout"));
        assertPublic(byId.get("mallGetShopHomeLayout"));
        assertPublic(byId.get("mallPreviewShopHomeLayout"));
        assertSecured(byId.get("mallAdminGetHomeLayout"), "bearerAuth", "mall:ops-config:read");
        for (String op : List.of("mallAdminSaveHomeLayout", "mallAdminIssueLayoutTicket", "mallAdminPublishHomeLayout")) {
            assertSecured(byId.get(op), "bearerAuth", "mall:ops-config:write");
        }
        assertPublic(byId.get("mallListArticles"));
        assertPublic(byId.get("mallGetArticle"));
        assertSecured(byId.get("mallAdminListArticles"), "bearerAuth", "mall:ops-config:read");
        for (String op : List.of("mallAdminSaveArticle", "mallAdminChangeArticleStatus", "mallAdminSaveArticleCategory",
                "mallAdminDeleteArticleCategory")) assertSecured(byId.get(op), "bearerAuth", "mall:ops-config:write");
        assertPublic(byId.get("mallListStoreOpsSlots"));
        assertPublic(byId.get("mallListStoreAgreements"));
        assertPublic(byId.get("mallGetStoreAgreement"));
        assertSecured(byId.get("mallAdminListSeckillActivities"), "bearerAuth", "mall:seckill:read");
        assertSecured(byId.get("mallAdminCreateSeckillActivity"), "bearerAuth", "mall:seckill:write");
        assertSecured(byId.get("mallAdminUpdateSeckillActivity"), "bearerAuth", "mall:seckill:write");
        assertSecured(byId.get("mallAdminUpsertSeckillItem"), "bearerAuth", "mall:seckill:write");
        assertPublic(byId.get("mallListStoreGroupBuyActivities"));
        assertPublic(byId.get("mallGetStoreGroupBuyActivity"));
        assertPublic(byId.get("mallGetGroupBuyGroup"));
        assertPublic(byId.get("mallListStoreGroupBuyGroups"));
        assertPublic(byId.get("mallGetGroupBuyGroupShare"));
        assertSecured(byId.get("mallListMyGroupBuys"), "mallBearerAuth", null);
        assertSecured(byId.get("mallPlaceGroupBuyOrder"), "mallBearerAuth", null);
        assertSecured(byId.get("mallAdminListGroupBuyActivities"), "bearerAuth", "mall:groupbuy:read");
        assertSecured(byId.get("mallAdminCreateGroupBuyActivity"), "bearerAuth", "mall:groupbuy:write");
        assertSecured(byId.get("mallAdminUpdateGroupBuyActivity"), "bearerAuth", "mall:groupbuy:write");
        assertSecured(byId.get("mallAdminUpsertGroupBuyItem"), "bearerAuth", "mall:groupbuy:write");
        assertSecured(byId.get("mallAdminListGroupBuyGroups"), "bearerAuth", "mall:groupbuy:read");
        assertSecured(byId.get("mallAdminGetDistributionConfig"), "bearerAuth", "mall:distribution:read");
        assertSecured(byId.get("mallAdminUpdateDistributionConfig"), "bearerAuth", "mall:distribution:write");
        assertSecured(byId.get("mallAdminListDistributors"), "bearerAuth", "mall:distribution:read");
        assertSecured(byId.get("mallAdminListDistributionOrders"), "bearerAuth", "mall:distribution:read");
        assertSecured(byId.get("mallAdminListOpsSlots"), "bearerAuth", "mall:ops-config:read");
        assertSecured(byId.get("mallAdminCreateOpsSlot"), "bearerAuth", "mall:ops-config:write");
        assertSecured(byId.get("mallAdminUpdateOpsSlot"), "bearerAuth", "mall:ops-config:write");
        assertSecured(byId.get("mallAdminDeleteOpsSlot"), "bearerAuth", "mall:ops-config:write");
        assertSecured(byId.get("mallAdminListAgreements"), "bearerAuth", "mall:ops-config:read");
        assertSecured(byId.get("mallAdminUpsertAgreement"), "bearerAuth", "mall:ops-config:write");

        // Phase 2B Path A B2C loyalty routes (7 endpoints)
        assertSecured(byId.get("mallB2cAdminListTiers"), "bearerAuth", "mall:b2c-loyalty:read");
        assertSecured(byId.get("mallB2cAdminCreateCheckinRule"), "bearerAuth", "mall:b2c-loyalty:write");
        assertSecured(byId.get("mallB2cAdminListCheckinRules"), "bearerAuth", "mall:b2c-loyalty:read");
        assertSecured(byId.get("mallB2cGetMyCheckinStatus"), "mallBearerAuth", null);
        assertSecured(byId.get("mallB2cCheckin"), "mallBearerAuth", null);
        assertSecured(byId.get("mallB2cListMyCheckinHistory"), "mallBearerAuth", null);
        assertSecured(byId.get("mallB2cAdminUpdateTier"), "bearerAuth", "mall:b2c-loyalty:write");
        assertSecured(byId.get("mallB2cAdminGetMemberLoyalty"), "bearerAuth", "mall:b2c-loyalty:read");
        assertSecured(byId.get("mallB2cAdminAdjustMemberPoints"), "bearerAuth", "mall:b2c-loyalty:write");
        assertSecured(byId.get("mallB2cGetMyLoyalty"), "mallBearerAuth", null);
        assertSecured(byId.get("mallB2cListMyPointsLedger"), "mallBearerAuth", null);
        assertSecured(byId.get("mallB2cRedeemCoupon"), "mallBearerAuth", null);
        // Phase C1 buyer & admin notifications (8 endpoints)
        assertSecured(byId.get("mallGetNotificationUnreadCount"), "mallBearerAuth", null);
        assertSecured(byId.get("mallListNotifications"), "mallBearerAuth", null);
        assertSecured(byId.get("mallMarkNotificationRead"), "mallBearerAuth", null);
        assertSecured(byId.get("mallMarkAllNotificationsRead"), "mallBearerAuth", null);
        assertSecured(byId.get("mallAdminGetNotificationUnreadCount"), "bearerAuth", "mall:notification:read");
        assertSecured(byId.get("mallAdminListNotifications"), "bearerAuth", "mall:notification:read");
        assertSecured(byId.get("mallAdminMarkNotificationRead"), "bearerAuth", "mall:notification:write");
        assertSecured(byId.get("mallAdminMarkAllNotificationsRead"), "bearerAuth", "mall:notification:write");

        Path mergedYamlOut = tempDir.resolve("merged-openapi-b2c.yaml");
        OpenApiTool.mergeYamlFromClasspath(mergedYamlOut, List.of(yamlPath, b2cYamlPath));
        Map<String, Object> mergedDoc = new Yaml().load(Files.readString(mergedYamlOut));
        Map<String, Object> paths = (Map<String, Object>) mergedDoc.get("paths");
        assertTrue(paths.containsKey("/api/v1/auth/login"));
        assertTrue(paths.containsKey("/api/v1/mall/categories"));
        assertTrue(paths.containsKey("/api/v1/mall/spus/{id}"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/spus/{id}/audit"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/inventory/{skuId}/adjust"));
        assertTrue(paths.containsKey("/api/v1/mall/cart"));
        assertTrue(paths.containsKey("/api/v1/mall/coupons/templates"));
        assertTrue(paths.containsKey("/api/v1/mall/orders"));
        assertTrue(paths.containsKey("/api/v1/mall/payments/callback/{channel}"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/orders/{orderNo}"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/ops/reconcile-logs"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/ops/reconcile-now"));
        assertTrue(paths.containsKey("/api/v1/mall/analytics/events"));
        assertTrue(paths.containsKey("/api/v1/mall/pickup/options"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/pickup/stores"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/analytics/report"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/analytics/recompute"));
        assertTrue(paths.containsKey("/api/v1/mall/b2c/loyalty/me"));
        assertTrue(paths.containsKey("/api/v1/mall/b2c/loyalty/points/redeem-coupon"));
        assertTrue(paths.keySet().stream().noneMatch(p -> p.startsWith("/api/v1/mall/merchant/")));
        assertTrue(paths.keySet().stream().noneMatch(p -> p.startsWith("/api/v1/mall/b2b2c/")));

        String seedV002 = Files.readString(root.resolve("db/migrations/modules/mall-core/V002__mall_admin_seed.sql"));
        String seedV004 = Files.readString(root.resolve("db/migrations/modules/mall-core/V004__mall_catalog_admin_seed.sql"));
        String seedV006 = Files.readString(root.resolve("db/migrations/modules/mall-core/V006__mall_trade_admin_seed.sql"));
        String seedV008 = Files.readString(root.resolve("db/migrations/modules/mall-core/V008__mall_fulfillment_admin_seed.sql"));
        String seedV010 = Files.readString(root.resolve("db/migrations/modules/mall-core/V010__mall_core_ops_seed.sql"));
        String seedV017 = Files.readString(root.resolve("db/migrations/modules/mall-core/V017__mall_s1b_admin_seed.sql"));
        String seedV019 = Files.readString(root.resolve("db/migrations/modules/mall-core/V019__mall_s2_admin_seed.sql"));
        String seedV021 = Files.readString(root.resolve("db/migrations/modules/mall-core/V021__mall_s3_admin_seed.sql"));
        String seedV023 = Files.readString(root.resolve("db/migrations/modules/mall-core/V023__mall_notification_admin_seed.sql"));
        String seedV027 = Files.readString(root.resolve("db/migrations/modules/mall-core/V027__mall_risk_control_seed.sql"));
        String seedV029 = Files.readString(root.resolve("db/migrations/modules/mall-core/V029__mall_search_admin_seed.sql"));
        String seedV031 = Files.readString(root.resolve("db/migrations/modules/mall-core/V031__mall_invoice_admin_seed.sql"));
        String seedV042 = Files.readString(root.resolve("db/migrations/modules/mall-core/V042__mall_group_buy_admin_seed.sql"));
        String seedV045 = Files.readString(root.resolve("db/migrations/modules/mall-core/V045__mall_analytics_daily.sql"));
        String seedV046 = Files.readString(root.resolve("db/migrations/modules/mall-core/V046__mall_pickup_stores.sql"));
        String seedB2cV002 = Files.readString(root.resolve("db/migrations/modules/mall-b2c/V002__mall_b2c_admin_seed.sql"));
        Set<String> seededPerms = Pattern.compile("'(mall:[a-z0-9-]+(?::[a-z0-9-]+)+)'")
                .matcher(seedV002 + "\n" + seedV004 + "\n" + seedV006 + "\n" + seedV008
                        + "\n" + seedV010 + "\n" + seedV017 + "\n" + seedV019 + "\n" + seedV021
                        + "\n" + seedV023 + "\n" + seedV027 + "\n" + seedV029 + "\n" + seedV031
                        + "\n" + seedV042 + "\n" + seedV045 + "\n" + seedV046 + "\n" + seedB2cV002
                        + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V048__mall_platform_pickup_verification.sql")))
                .results()
                .map(m -> m.group(1))
                .collect(Collectors.toSet());
        Set<String> expectedPerms = Set.of(
                "mall:member:read",
                "mall:member:write",
                "mall:merchant:read",
                "mall:category:read",
                "mall:category:write",
                "mall:product:read",
                "mall:product:write",
                "mall:product:audit",
                "mall:inventory:read",
                "mall:inventory:write",
                "mall:coupon:read",
                "mall:coupon:write",
                "mall:order:read",
                "mall:order:write",
                "mall:shipping:read",
                "mall:shipping:write",
                "mall:shipment:read",
                "mall:shipment:write",
                "mall:after-sale:read",
                "mall:after-sale:write",
                "mall:after-sale:arbitrate",
                "mall:ops:read",
                "mall:ops:write",
                "mall:media:write",
                "mall:guarantee:read",
                "mall:guarantee:write",
                "mall:review:read",
                "mall:review:write",
                "mall:analytics:read",
                "mall:analytics:write",
                "mall:pickup:read",
                "mall:pickup:write",
                "mall:pickup:verify",
                "mall:seckill:read",
                "mall:seckill:write",
                "mall:groupbuy:read",
                "mall:groupbuy:write",
                "mall:distribution:read",
                "mall:distribution:write",
                "mall:ops-config:read",
                "mall:ops-config:write",
                "mall:b2c-loyalty:read",
                "mall:b2c-loyalty:write",
                "mall:notification:read",
                "mall:notification:write",
                "mall:risk:read",
                "mall:risk:write",
                "mall:search:read",
                "mall:search:write",
                "mall:invoice:read",
                "mall:invoice:write");
        assertEquals(51, seededPerms.size());
        assertEquals(expectedPerms, seededPerms);

        Set<String> contractPerms = mallOps.stream()
                .map(Contract.Operation::permission)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        assertTrue(seededPerms.containsAll(contractPerms),
                "Missing permissions in Path A seeds: " + contractPerms);

        // Path A isolation: no merchantBearerAuth, /api/v1/mall/merchant/*, or /api/v1/mall/b2b2c/*
        assertTrue(mallOps.stream().noneMatch(op -> "merchantBearerAuth".equals(op.securityScheme())));
        assertTrue(mallOps.stream().noneMatch(op -> op.path().startsWith("/api/v1/mall/merchant/")));
        assertTrue(mallOps.stream().noneMatch(op -> op.path().startsWith("/api/v1/mall/b2b2c/")));
        assertFalse(merged.specification().getJsonObject("components")
                .getJsonObject("securitySchemes").containsKey("merchantBearerAuth"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void pathBMallB2b2cYamlMatchesBundledJsonMergesAll130EndpointsAndAligns28Permissions(@TempDir Path tempDir)
            throws Exception {
        Path root = repoRoot();
        Path coreYamlPath = root.resolve("contracts/mall-core.yaml");
        Path b2b2cYamlPath = root.resolve("contracts/mall-b2b2c.yaml");
        Path bundledB2b2cJsonPath = root.resolve(
                "backend/mall-b2b2c/src/main/resources/META-INF/contracts/mall-b2b2c.json");
        assertTrue(Files.isRegularFile(b2b2cYamlPath));
        assertTrue(Files.isRegularFile(bundledB2b2cJsonPath));

        Map<String, Object> parsedB2b2cYaml = new Yaml().load(Files.readString(b2b2cYamlPath));
        String regeneratedB2b2cJson = OpenApiTool.toContractJson(parsedB2b2cYaml);
        assertEquals(new JsonObject(Files.readString(bundledB2b2cJsonPath)), new JsonObject(regeneratedB2b2cJson),
                "mall-b2b2c.json has drifted from contracts/mall-b2b2c.yaml; re-run scripts/mall-openapi.sh");

        Contract mergedB2b2c = Contract.load(List.of(
                "META-INF/contracts/mall-core.json",
                "META-INF/contracts/mall-b2b2c.json"));
        Map<String, Contract.Operation> byId = mergedB2b2c.operations().stream()
                .collect(Collectors.toMap(Contract.Operation::id, op -> op));

        List<Contract.Operation> mallOps = mergedB2b2c.operations().stream()
                .filter(op -> op.extension() && op.path().startsWith("/api/v1/mall/"))
                .toList();
        assertEquals(377, mallOps.size());

        Set<String> expectedAll = new java.util.HashSet<>(EXPECTED_OPERATIONS);
        expectedAll.addAll(EXPECTED_B2B2C_OPERATIONS);
        assertEquals(expectedAll, mallOps.stream().map(Contract.Operation::id).collect(Collectors.toSet()));

        // Verify all 28 mall-b2b2c endpoints security & permissions
        assertPublic(byId.get("mallB2b2cSubmitOnboardingApplication"));
        assertSecured(byId.get("mallAdminListMerchantApplications"), "bearerAuth", "mall:merchant:read");
        assertSecured(byId.get("mallAdminReviewMerchantApplication"), "bearerAuth", "mall:merchant:audit");
        assertSecured(byId.get("mallAdminListMerchants"), "bearerAuth", "mall:merchant:read");
        assertSecured(byId.get("mallAdminGetMerchant"), "bearerAuth", "mall:merchant:read");
        assertSecured(byId.get("mallAdminUpdateMerchantStatus"), "bearerAuth", "mall:merchant:write");
        assertSecured(byId.get("mallAdminUpdateMerchantCommission"), "bearerAuth", "mall:merchant:write");

        assertPublic(byId.get("mallMerchantLogin"));
        assertSecured(byId.get("mallMerchantLogout"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantMe"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantCreateOperator"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantUpdateOperatorStatus"), "merchantBearerAuth", null);

        assertSecured(byId.get("mallMerchantListSpus"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantCreateSpu"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantGetSpu"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantUpdateSpu"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantAddSku"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantPublishSpu"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantChangeSpuSaleStatus"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantGetInventory"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantAdjustInventory"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantListInventoryLogs"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantListShippingTemplates"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantCreateShippingTemplate"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantUpdateShippingTemplate"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantListCouponTemplates"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantCreateCouponTemplate"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantListOrders"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantGetOrder"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantListOrderShipments"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantCreateShipment"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantListAfterSales"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantGetAfterSale"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantReviewAfterSale"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantConfirmReturnReceipt"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantRetryAfterSaleRefund"), "merchantBearerAuth", null);

        assertSecured(byId.get("mallAdminGenerateSettlement"), "bearerAuth", "mall:settlement:write");
        assertSecured(byId.get("mallAdminListSettlements"), "bearerAuth", "mall:settlement:read");
        assertSecured(byId.get("mallMerchantListSettlements"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantConfirmSettlement"), "merchantBearerAuth", null);

        assertSecured(byId.get("mallMerchantApplyWithdrawal"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantListWithdrawals"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantCancelWithdrawal"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallAdminListWithdrawals"), "bearerAuth", "mall:settlement:read");
        assertSecured(byId.get("mallAdminApproveWithdrawalPayout"), "bearerAuth", "mall:settlement:payout");
        assertSecured(byId.get("mallAdminRejectWithdrawal"), "bearerAuth", "mall:settlement:payout");
        assertSecured(byId.get("mallAdminListMerchantCategoryCommissions"), "bearerAuth", "mall:merchant:read");
        assertSecured(byId.get("mallAdminUpsertMerchantCategoryCommission"), "bearerAuth", "mall:merchant:write");
        assertSecured(byId.get("mallAdminDeleteMerchantCategoryCommission"), "bearerAuth", "mall:merchant:write");
        assertSecured(byId.get("mallAdminRunSettlementJob"), "bearerAuth", "mall:settlement:write");
        assertSecured(byId.get("mallAdminListSettlementJobs"), "bearerAuth", "mall:settlement:read");
        assertSecured(byId.get("mallAdminGetMerchantDebt"), "bearerAuth", "mall:settlement:read");
        assertSecured(byId.get("mallAdminRepayMerchantDebt"), "bearerAuth", "mall:settlement:payout");
        assertSecured(byId.get("mallMerchantGetDebt"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantListPayoutAccounts"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantCreatePayoutAccount"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantUpdatePayoutAccount"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantDisablePayoutAccount"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantSetDefaultPayoutAccount"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallAdminSyncWithdrawalPayout"), "bearerAuth", "mall:settlement:payout");
        assertSecured(byId.get("mallMerchantGetShipmentTracks"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantPresignMedia"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantConfirmMedia"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantListMediaLibrary"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantGetHomeLayout"), "merchantBearerAuth", null);
        for (String op : List.of("mallMerchantSaveHomeLayout", "mallMerchantIssueLayoutTicket",
                "mallMerchantPublishHomeLayout")) assertSecured(byId.get(op), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantCategorizeMedia"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantDeleteMedia"), "merchantBearerAuth", null);

        // Slice S2 routes (19 endpoints)
        assertSecured(byId.get("mallAdminUpdateMerchantGovernance"), "bearerAuth", "mall:merchant:write");
        assertSecured(byId.get("mallAdminGetMerchantDeposit"), "bearerAuth", "mall:merchant:read");
        assertSecured(byId.get("mallAdminOperateMerchantDeposit"), "bearerAuth", "mall:merchant:write");
        assertSecured(byId.get("mallMerchantGetDeposit"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantListShopCategories"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantCreateShopCategory"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantUpdateShopCategory"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantBindSpuShopCategories"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantBindSpuGuarantees"), "merchantBearerAuth", null);
        assertPublic(byId.get("mallB2b2cListShopCategories"));
        assertPublic(byId.get("mallB2b2cListShopSpus"));
        assertSecured(byId.get("mallMerchantListReviews"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantReplyReview"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallAdminCancelSettlement"), "bearerAuth", "mall:settlement:write");
        assertSecured(byId.get("mallAdminExportSettlementsCsv"), "bearerAuth", "mall:settlement:read");
        assertTrue(byId.get("mallAdminExportSettlementsCsv").noTimeout());
        assertSecured(byId.get("mallMerchantExportSettlementsCsv"), "merchantBearerAuth", null);
        assertTrue(byId.get("mallMerchantExportSettlementsCsv").noTimeout());
        assertSecured(byId.get("mallMerchantExportOrdersCsv"), "merchantBearerAuth", null);
        assertTrue(byId.get("mallMerchantExportOrdersCsv").noTimeout());
        assertSecured(byId.get("mallMerchantGetFinancialOverview"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantListProductSales"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantGetAnalyticsReport"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantGetPickupSetting"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantListPickupStores"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantCreatePickupStore"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantGetPickupStore"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantUpdatePickupStore"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantReplacePickupStoreProducts"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantCreatePickupStaff"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantUpdatePickupStaff"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantDisablePickupStaff"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantLookupPickupVerification"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantConfirmPickupVerification"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantListPickupVerificationLogs"), "merchantBearerAuth", null);
        // Slice S3 merchant seckill routes (3 endpoints)
        assertSecured(byId.get("mallMerchantListSeckillActivities"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantCreateSeckillActivity"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantUpsertSeckillItem"), "merchantBearerAuth", null);
        // Phase H1 merchant group-buy management
        assertSecured(byId.get("mallMerchantListGroupBuyActivities"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantCreateGroupBuyActivity"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantUpdateGroupBuyActivity"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantUpsertGroupBuyItem"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantListGroupBuyGroups"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantGetNotificationUnreadCount"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantListNotifications"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantMarkNotificationRead"), "merchantBearerAuth", null);
        assertSecured(byId.get("mallMerchantMarkAllNotificationsRead"), "merchantBearerAuth", null);

        Path mergedYamlOut = tempDir.resolve("merged-openapi-b2b2c.yaml");
        OpenApiTool.mergeYamlFromClasspath(mergedYamlOut, List.of(coreYamlPath, b2b2cYamlPath));
        Map<String, Object> mergedDoc = new Yaml().load(Files.readString(mergedYamlOut));
        Map<String, Object> paths = (Map<String, Object>) mergedDoc.get("paths");
        assertTrue(paths.containsKey("/api/v1/mall/b2b2c/onboarding/applications"));
        assertTrue(paths.containsKey("/api/v1/mall/merchant/auth/login"));
        assertTrue(paths.containsKey("/api/v1/mall/merchant/withdrawals"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/withdrawals/{withdrawalNo}/approve-payout"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/merchants/{merchantId}/category-commissions"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/settlements/jobs/run"));
        assertTrue(paths.containsKey("/api/v1/mall/admin/ops/reconcile-now"));
        assertTrue(paths.keySet().stream().noneMatch(p -> p.startsWith("/api/v1/mall/b2c/")));
        assertTrue(paths.keySet().stream().noneMatch(p -> p.startsWith("/api/v1/mall/admin/b2c/")));
        assertTrue(mallOps.stream().noneMatch(op -> op.path().startsWith("/api/v1/mall/b2c/")));
        assertTrue(mallOps.stream().noneMatch(op -> op.path().startsWith("/api/v1/mall/admin/b2c/")));

        String allSeeds = Files.readString(root.resolve("db/migrations/modules/mall-core/V002__mall_admin_seed.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V004__mall_catalog_admin_seed.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V006__mall_trade_admin_seed.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V008__mall_fulfillment_admin_seed.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V010__mall_core_ops_seed.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V017__mall_s1b_admin_seed.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V019__mall_s2_admin_seed.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V021__mall_s3_admin_seed.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V023__mall_notification_admin_seed.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V027__mall_risk_control_seed.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V029__mall_search_admin_seed.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V031__mall_invoice_admin_seed.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V042__mall_group_buy_admin_seed.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V045__mall_analytics_daily.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V046__mall_pickup_stores.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-core/V048__mall_platform_pickup_verification.sql"))
                + "\n" + Files.readString(root.resolve("db/migrations/modules/mall-b2b2c/V002__mall_b2b2c_admin_seed.sql"));
        Set<String> seededPerms = Pattern.compile("'(mall:[a-z0-9-]+(?::[a-z0-9-]+)+)'")
                .matcher(allSeeds)
                .results()
                .map(m -> m.group(1))
                .collect(Collectors.toSet());
        assertEquals(54, seededPerms.size());

        Set<String> contractPerms = mallOps.stream()
                .map(Contract.Operation::permission)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        assertTrue(seededPerms.containsAll(contractPerms),
                "Missing permissions in mall-core + mall-b2b2c seeds: " + contractPerms);
    }

    private static void assertPublic(Contract.Operation op) {
        assertNotNull(op);
        assertTrue(op.extension());
        assertTrue(op.publicRoute());
        assertNull(op.securityScheme());
        assertNull(op.permission());
    }

    private static void assertSecured(Contract.Operation op, String scheme, String permission) {
        assertNotNull(op);
        assertTrue(op.extension());
        assertFalse(op.publicRoute());
        assertEquals(scheme, op.securityScheme());
        assertEquals(permission, op.permission());
    }

    static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.isRegularFile(current.resolve("contracts/mall-core.yaml"))) {
            current = current.getParent();
        }
        if (current == null) {
            throw new IllegalStateException("Could not locate ledger-mall repository root");
        }
        return current;
    }
}
