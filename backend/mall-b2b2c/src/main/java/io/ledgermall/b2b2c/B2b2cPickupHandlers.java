package io.ledgermall.b2b2c;

import io.ledgermall.core.model.PickupModels;
import io.ledgermall.core.service.MallCoreJson;
import io.ledgermall.core.service.PickupRequests;
import io.ledgermall.core.service.PickupService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class B2b2cPickupHandlers {
    private final PickupService pickupService;

    B2b2cPickupHandlers(PickupService pickupService) {
        this.pickupService = Objects.requireNonNull(pickupService, "pickupService");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.ofEntries(
                Map.entry("mallMerchantGetPickupSetting", this::merchantGetSetting),
                Map.entry("mallMerchantListPickupStores", this::merchantListStores),
                Map.entry("mallMerchantCreatePickupStore", this::merchantCreateStore),
                Map.entry("mallMerchantGetPickupStore", this::merchantGetStore),
                Map.entry("mallMerchantUpdatePickupStore", this::merchantUpdateStore),
                Map.entry("mallMerchantReplacePickupStoreProducts", this::merchantReplaceProducts),
                Map.entry("mallMerchantCreatePickupStaff", this::merchantCreateStaff),
                Map.entry("mallMerchantUpdatePickupStaff", this::merchantUpdateStaff),
                Map.entry("mallMerchantDisablePickupStaff", this::merchantDisableStaff),
                Map.entry("mallMerchantLookupPickupVerification", this::merchantLookupVerification),
                Map.entry("mallMerchantConfirmPickupVerification", this::merchantConfirmVerification),
                Map.entry("mallMerchantListPickupVerificationLogs", this::merchantListVerificationLogs));
    }

    private Future<JsonObject> merchantLookupVerification(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        String code = body == null ? null : body.getString("code");
        Long storeId = B2b2cHttpSupport.parseOptionalId(
                body == null ? null : body.getString("storeId"), "storeId");
        return pickupService.lookupPickupVerification(
                        B2b2cHttpSupport.merchantScope(principal), code, storeId)
                .map(MallCoreJson::pickupVerificationPreview);
    }

    private Future<JsonObject> merchantConfirmVerification(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        String code = body == null ? null : body.getString("code");
        Long storeId = B2b2cHttpSupport.parseOptionalId(
                body == null ? null : body.getString("storeId"), "storeId");
        return pickupService.confirmPickupVerification(
                        B2b2cHttpSupport.merchantScope(principal), code, storeId, body.getString("orderNo"),
                        B2b2cHttpSupport.parseOptionalId(body.getString("previewId"), "previewId"))
                .map(B2b2cJson::orderDetail);
    }

    private Future<JsonObject> merchantListVerificationLogs(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        Long storeId = B2b2cHttpSupport.parseOptionalId((String) params.get("storeId"), "storeId");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return pickupService.listPickupVerificationLogs(
                        B2b2cHttpSupport.merchantScope(principal), storeId, page, pageSize)
                .map(MallCoreJson::pickupVerifyLogPage);
    }

    private Future<JsonObject> merchantGetSetting(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        return pickupService.getSetting(B2b2cHttpSupport.merchantScope(principal))
                .map(MallCoreJson::pickupSetting);
    }

    private Future<JsonObject> merchantListStores(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        PickupModels.StoreStatus status = B2b2cHttpSupport.parseEnum((String) params.get("status"),
                PickupModels.StoreStatus.class, "status", null);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return pickupService.listStores(B2b2cHttpSupport.merchantScope(principal),
                        principal.merchantId(), status, page, pageSize)
                .map(MallCoreJson::pickupStorePage);
    }

    private Future<JsonObject> merchantCreateStore(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        return pickupService.createStore(B2b2cHttpSupport.merchantScope(principal), principal.merchantId(),
                        PickupRequests.parseStoreCommand(body))
                .map(MallCoreJson::pickupStore);
    }

    private Future<JsonObject> merchantGetStore(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long storeId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("storeId"));
        return pickupService.getStore(B2b2cHttpSupport.merchantScope(principal), storeId)
                .map(MallCoreJson::pickupStore);
    }

    private Future<JsonObject> merchantUpdateStore(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long storeId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("storeId"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        long version = requirePositiveVersion(body);
        return pickupService.updateStore(B2b2cHttpSupport.merchantScope(principal), storeId, version,
                        PickupRequests.parseStoreCommand(body))
                .map(MallCoreJson::pickupStore);
    }

    private Future<JsonObject> merchantReplaceProducts(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long storeId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("storeId"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        List<Long> spuIds = B2b2cHttpSupport.parseRequiredIdList(body, "spuIds");
        return pickupService.replaceStoreProducts(B2b2cHttpSupport.merchantScope(principal), storeId, spuIds)
                .map(MallCoreJson::pickupStore);
    }

    private Future<JsonObject> merchantCreateStaff(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long storeId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("storeId"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        return pickupService.createStaff(B2b2cHttpSupport.merchantScope(principal), storeId,
                        PickupRequests.parseStaffCommand(body))
                .map(MallCoreJson::pickupStaff);
    }

    private Future<JsonObject> merchantUpdateStaff(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long staffId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("staffId"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        long version = requirePositiveVersion(body);
        return pickupService.updateStaff(B2b2cHttpSupport.merchantScope(principal), staffId, version,
                        PickupRequests.parseStaffCommand(body))
                .map(MallCoreJson::pickupStaff);
    }

    private Future<JsonObject> merchantDisableStaff(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long staffId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("staffId"));
        return pickupService.disableStaff(B2b2cHttpSupport.merchantScope(principal), staffId)
                .map(MallCoreJson::pickupStaff);
    }

    private static long requirePositiveVersion(JsonObject body) {
        Integer version = body == null ? null : body.getInteger("version");
        if (version == null || version < 1) {
            throw new B2b2cException(B2b2cErrorCode.INVALID_ARGUMENT, "version", "version must be >= 1");
        }
        return version;
    }
}
