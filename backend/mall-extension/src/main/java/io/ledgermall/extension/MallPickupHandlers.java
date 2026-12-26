package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PickupModels;
import io.ledgermall.core.service.MallCoreJson;
import io.ledgermall.core.service.PickupRequests;
import io.ledgermall.core.service.PickupService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class MallPickupHandlers {
    private final PickupService pickupService;

    MallPickupHandlers(PickupService pickupService) {
        this.pickupService = Objects.requireNonNull(pickupService, "pickupService");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.ofEntries(
                Map.entry("mallGetPickupOptions", this::getPublicOptions),
                Map.entry("mallIssuePickupCredential", this::issuePickupCredential),
                Map.entry("mallAdminLookupPickupVerification", this::adminLookup),
                Map.entry("mallAdminConfirmPickupVerification", this::adminConfirm),
                Map.entry("mallAdminListPickupVerificationLogs", this::adminLogs),
                Map.entry("mallAdminGetPickupSetting", this::adminGetSetting),
                Map.entry("mallAdminUpdatePickupSetting", this::adminUpdateSetting),
                Map.entry("mallAdminListPickupStores", this::adminListStores),
                Map.entry("mallAdminCreatePickupStore", this::adminCreateStore),
                Map.entry("mallAdminGetPickupStore", this::adminGetStore),
                Map.entry("mallAdminUpdatePickupStore", this::adminUpdateStore),
                Map.entry("mallAdminReplacePickupStoreProducts", this::adminReplaceProducts),
                Map.entry("mallAdminCreatePickupStaff", this::adminCreateStaff),
                Map.entry("mallAdminUpdatePickupStaff", this::adminUpdateStaff),
                Map.entry("mallAdminDisablePickupStaff", this::adminDisableStaff));
    }

    private Future<JsonObject> issuePickupCredential(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        return pickupService.issuePickupCredential(
                        MallHttpSupport.memberScope(principal), principal.id(), orderNo)
                .map(MallCoreJson::pickupCredential);
    }

    private Future<JsonObject> getPublicOptions(RoutingContext ctx) {
        MallScope scope = MallHttpSupport.storefrontScope(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        Long merchantId = MallHttpSupport.parseOptionalNonNegativeId((String) params.get("merchantId"), "merchantId");
        List<Long> spuIds = parseSpuIdsCsv((String) params.get("spuIds"));
        return pickupService.getStorefrontOptions(scope, merchantId, spuIds)
                .map(MallCoreJson::pickupOptions);
    }

    private static MallScope adminScope(RoutingContext ctx, AuthPrincipal principal) {
        MallScope trusted = MallHttpSupport.adminScope(principal);
        if (!trusted.isAdminPlatform() || !trusted.tenantId().equals(MallHttpSupport.resolveTenant(ctx, principal))) {
            throw new ApiException(403, "MALL_MERCHANT_SCOPE_DENIED", "Invalid platform pickup scope");
        }
        return trusted;
    }

    private Future<JsonObject> adminLookup(RoutingContext ctx) {
        MallScope scope = adminScope(ctx, MallHttpSupport.requireAdminPrincipal(ctx));
        JsonObject body = MallHttpSupport.body(ctx);
        return pickupService.lookupPickupVerification(scope, body.getString("code"),
                        MallHttpSupport.parseOptionalId(body.getString("storeId"), "storeId"))
                .map(MallCoreJson::pickupVerificationPreview);
    }

    private Future<JsonObject> adminConfirm(RoutingContext ctx) {
        MallScope scope = adminScope(ctx, MallHttpSupport.requireAdminPrincipal(ctx));
        JsonObject body = MallHttpSupport.body(ctx);
        return pickupService.confirmPickupVerification(scope, body.getString("code"),
                        MallHttpSupport.parseOptionalId(body.getString("storeId"), "storeId"),
                        body.getString("orderNo"), MallHttpSupport.parseOptionalId(body.getString("previewId"), "previewId"))
                .map(MallJson::orderDetail);
    }

    private Future<JsonObject> adminLogs(RoutingContext ctx) {
        MallScope scope = adminScope(ctx, MallHttpSupport.requireAdminPrincipal(ctx));
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        return pickupService.listPickupVerificationLogs(scope,
                        MallHttpSupport.parseOptionalId((String) params.get("storeId"), "storeId"),
                        ((Number) params.getOrDefault("page", 1)).intValue(),
                        ((Number) params.getOrDefault("pageSize", 20)).intValue())
                .map(MallCoreJson::pickupVerifyLogPage);
    }

    private Future<JsonObject> adminGetSetting(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        return pickupService.getSetting(adminScope(ctx, principal))
                .map(MallCoreJson::pickupSetting);
    }

    private Future<JsonObject> adminUpdateSetting(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        if (body == null || !body.containsKey("enabled") || body.getValue("enabled") == null) {
            return MallHttpSupport.mapFailure(new io.ledgermall.core.error.MallException(
                    io.ledgermall.core.error.MallErrorCode.INVALID_ARGUMENT, "enabled", "enabled is required"));
        }
        boolean enabled = Boolean.TRUE.equals(body.getBoolean("enabled"));
        Long version = body.getValue("version") == null ? null : body.getLong("version");
        return pickupService.updateSetting(adminScope(ctx, principal), enabled, version)
                .map(MallCoreJson::pickupSetting);
    }

    private Future<JsonObject> adminListStores(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        Long merchantId = MallHttpSupport.parseOptionalNonNegativeId((String) params.get("merchantId"), "merchantId");
        PickupModels.StoreStatus status = MallHttpSupport.parseEnum((String) params.get("status"),
                PickupModels.StoreStatus.class, "status", null);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return pickupService.listStores(adminScope(ctx, principal), merchantId, status, page, pageSize)
                .map(MallCoreJson::pickupStorePage);
    }

    private Future<JsonObject> adminCreateStore(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        Long merchantId = MallHttpSupport.parseOptionalNonNegativeId(
                body == null ? null : body.getString("merchantId"), "merchantId");
        return pickupService.createStore(adminScope(ctx, principal), merchantId,
                        PickupRequests.parseStoreCommand(body))
                .map(MallCoreJson::pickupStore);
    }

    private Future<JsonObject> adminGetStore(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long storeId = MallHttpSupport.parsePositiveId(ctx.pathParam("storeId"));
        return pickupService.getStore(adminScope(ctx, principal), storeId)
                .map(MallCoreJson::pickupStore);
    }

    private Future<JsonObject> adminUpdateStore(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long storeId = MallHttpSupport.parsePositiveId(ctx.pathParam("storeId"));
        JsonObject body = MallHttpSupport.body(ctx);
        long version = requirePositiveVersion(body);
        return pickupService.updateStore(adminScope(ctx, principal), storeId, version,
                        PickupRequests.parseStoreCommand(body))
                .map(MallCoreJson::pickupStore);
    }

    private Future<JsonObject> adminReplaceProducts(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long storeId = MallHttpSupport.parsePositiveId(ctx.pathParam("storeId"));
        JsonObject body = MallHttpSupport.body(ctx);
        List<Long> spuIds = MallHttpSupport.parseRequiredIdList(body, "spuIds");
        return pickupService.replaceStoreProducts(adminScope(ctx, principal), storeId, spuIds)
                .map(MallCoreJson::pickupStore);
    }

    private Future<JsonObject> adminCreateStaff(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long storeId = MallHttpSupport.parsePositiveId(ctx.pathParam("storeId"));
        JsonObject body = MallHttpSupport.body(ctx);
        return pickupService.createStaff(adminScope(ctx, principal), storeId,
                        PickupRequests.parseStaffCommand(body))
                .map(MallCoreJson::pickupStaff);
    }

    private Future<JsonObject> adminUpdateStaff(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long staffId = MallHttpSupport.parsePositiveId(ctx.pathParam("staffId"));
        JsonObject body = MallHttpSupport.body(ctx);
        long version = requirePositiveVersion(body);
        return pickupService.updateStaff(adminScope(ctx, principal), staffId, version,
                        PickupRequests.parseStaffCommand(body))
                .map(MallCoreJson::pickupStaff);
    }

    private Future<JsonObject> adminDisableStaff(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long staffId = MallHttpSupport.parsePositiveId(ctx.pathParam("staffId"));
        return pickupService.disableStaff(adminScope(ctx, principal), staffId)
                .map(MallCoreJson::pickupStaff);
    }

    private static long requirePositiveVersion(JsonObject body) {
        Integer version = body == null ? null : body.getInteger("version");
        if (version == null || version < 1) {
            throw new io.ledgermall.core.error.MallException(
                    io.ledgermall.core.error.MallErrorCode.INVALID_ARGUMENT, "version",
                    "version must be >= 1");
        }
        return version;
    }

    private static List<Long> parseSpuIdsCsv(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        String[] parts = raw.split(",");
        List<Long> out = new ArrayList<>(parts.length);
        for (String part : parts) {
            String trimmed = part.strip();
            if (trimmed.isEmpty()) {
                continue;
            }
            long id;
            try {
                id = Long.parseLong(trimmed);
            } catch (NumberFormatException bad) {
                throw new io.ledgermall.core.error.MallException(
                        io.ledgermall.core.error.MallErrorCode.INVALID_ARGUMENT, "spuIds",
                        "Invalid spuIds: " + raw);
            }
            if (id <= 0L) {
                throw new io.ledgermall.core.error.MallException(
                        io.ledgermall.core.error.MallErrorCode.INVALID_ARGUMENT, "spuIds",
                        "spuIds must contain positive ids");
            }
            out.add(id);
        }
        return out;
    }
}
