package io.ledgermall.b2b2c;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.core.command.CreateSkuSpec;
import io.ledgermall.core.command.ShippingTemplateRuleSpec;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.GovernancePolicy.MerchantOperationType;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class B2b2cHttpSupport {
    static final Set<MerchantRole> ALL_ROLES =
            EnumSet.of(MerchantRole.OWNER, MerchantRole.OPERATOR, MerchantRole.FINANCE);
    static final Set<MerchantRole> OPS_ROLES =
            EnumSet.of(MerchantRole.OWNER, MerchantRole.OPERATOR);
    static final Set<MerchantRole> FINANCE_ROLES =
            EnumSet.of(MerchantRole.OWNER, MerchantRole.FINANCE);
    static final Set<MerchantRole> OWNER_ONLY =
            EnumSet.of(MerchantRole.OWNER);

    private B2b2cHttpSupport() {}

    static MerchantPrincipal requireMerchantPrincipal(RoutingContext ctx, Set<MerchantRole> allowedRoles) {
        AuthPrincipal principal = ctx.get("principal");
        if (!(principal instanceof MerchantPrincipal merchantPrincipal)) {
            throw ApiException.unauthorized();
        }
        if (!allowedRoles.contains(merchantPrincipal.roleCode())) {
            throw new B2b2cException(B2b2cErrorCode.MERCHANT_ROLE_FORBIDDEN, "roleCode",
                    "Role " + merchantPrincipal.roleCode() + " is not permitted for this endpoint");
        }
        return merchantPrincipal;
    }

    static AuthPrincipal requireAdminPrincipal(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        if (principal == null || !"admin".equals(principal.realm())) {
            throw ApiException.unauthorized();
        }
        return principal;
    }

    static Future<Void> requireGovernanceAllowed(GovernancePolicy governancePolicy, MallScope scope,
                                                 long merchantId, MerchantOperationType operationType) {
        return governancePolicy.evaluateMerchantOperation(scope, merchantId, operationType)
                .compose(decision -> {
                    if (!decision.allowed()) {
                        return Future.failedFuture(new B2b2cException(
                                B2b2cErrorCode.MERCHANT_FROZEN, "merchantId", decision.reason()));
                    }
                    return Future.succeededFuture();
                });
    }

    static CreateSkuSpec parseSkuSpec(JsonObject obj) {
        JsonObject specObj = obj.getJsonObject("spec");
        Map<String, Object> specMap = specObj == null ? Map.of() : specObj.getMap();
        return new CreateSkuSpec(
                obj.getString("skuCode"),
                obj.getString("skuName"),
                specMap,
                obj.getLong("salePriceCents"),
                obj.getLong("marketPriceCents", 0L),
                obj.getLong("costPriceCents", 0L),
                obj.getInteger("weightGrams", 0),
                obj.getString("warehouseCode"),
                obj.getLong("initialStock", 0L));
    }

    static List<ShippingTemplateRuleSpec> parseShippingRules(JsonArray array) {
        if (array == null || array.isEmpty()) {
            return List.of();
        }
        var list = new ArrayList<ShippingTemplateRuleSpec>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JsonObject obj = array.getJsonObject(i);
            list.add(new ShippingTemplateRuleSpec(
                    obj.getString("regionCode"),
                    obj.getLong("firstUnit", 1L),
                    obj.getLong("firstFeeCents", 0L),
                    obj.getLong("extraUnit", 1L),
                    obj.getLong("extraFeeCents", 0L)));
        }
        return list;
    }

    static MallScope merchantScope(MerchantPrincipal principal) {
        return MallScope.merchant(principal.tenantId(), principal.merchantId(),
                MallChannel.MERCHANT_PORTAL, principal.operatorId());
    }

    static MallScope adminScope(RoutingContext ctx, AuthPrincipal principal) {
        return MallScope.adminPlatform(resolveTenant(ctx, principal), principal.id());
    }

    static String resolveTenant(RoutingContext ctx, AuthPrincipal principal) {
        String explicit = ctx == null ? null : ctx.get("mallTenantId");
        String header = ctx == null ? null : ctx.request().getHeader("X-Tenant-Id");
        long scopeTenantId = (principal != null && principal.tenantScope() != null)
                ? principal.tenantScope().tenantId() : 0L;
        return MallScope.resolveTenantId(explicit, header, scopeTenantId);
    }

    static MallScope adminScope(AuthPrincipal principal) {
        return adminScope(null, principal);
    }

    static JsonObject body(RoutingContext ctx) {
        return ctx.get("jsonBody");
    }

    static Map<String, Object> parameters(RoutingContext ctx) {
        return ctx.get("parameters");
    }

    static long parsePositiveId(String raw) {
        try {
            long id = Long.parseLong(raw);
            if (id <= 0) {
                throw ApiException.missing();
            }
            return id;
        } catch (NumberFormatException | NullPointerException bad) {
            throw ApiException.missing();
        }
    }

    static long parsePositiveIdFromField(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.invalid(field, field + " is required");
        }
        try {
            long id = Long.parseLong(raw);
            if (id <= 0) {
                throw ApiException.invalid(field, field + " must be positive");
            }
            return id;
        } catch (NumberFormatException bad) {
            throw ApiException.invalid(field, "Invalid " + field + ": " + raw);
        }
    }

    static Long parseOptionalId(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            long id = Long.parseLong(raw);
            if (id <= 0) {
                throw ApiException.invalid(field, field + " must be positive");
            }
            return id;
        } catch (NumberFormatException bad) {
            throw ApiException.invalid(field, "Invalid " + field + ": " + raw);
        }
    }

    static Long parseOptionalNonNegativeId(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            long id = Long.parseLong(raw);
            if (id < 0) {
                throw ApiException.invalid(field, field + " must be >= 0");
            }
            return id;
        } catch (NumberFormatException bad) {
            throw ApiException.invalid(field, "Invalid " + field + ": " + raw);
        }
    }

    static List<Long> parseOptionalIdList(JsonObject body, String field) {
        if (body == null || !body.containsKey(field) || body.getValue(field) == null) {
            return null;
        }
        return parseRequiredIdList(body, field);
    }

    static List<Long> parseRequiredIdList(JsonObject body, String field) {
        JsonArray arr = body.getJsonArray(field);
        if (arr == null) {
            throw ApiException.invalid(field, field + " is required");
        }
        var ids = new ArrayList<Long>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            ids.add(parsePositiveIdFromField(arr.getString(i), field));
        }
        return ids;
    }

    static <E extends Enum<E>> E parseEnum(String raw, Class<E> enumType, String field, E fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(enumType, raw);
        } catch (IllegalArgumentException invalid) {
            throw ApiException.invalid(field, "Unsupported " + field + ": " + raw);
        }
    }

    static <E extends Enum<E>> E requireEnum(String raw, Class<E> enumType, String field) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.invalid(field, field + " is required");
        }
        return parseEnum(raw, enumType, field, null);
    }

    static Instant parseInstant(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.invalid(field, field + " is required");
        }
        try {
            return Instant.parse(raw.strip());
        } catch (RuntimeException bad) {
            throw ApiException.invalid(field, "Invalid UTC timestamp for " + field + ": " + raw);
        }
    }

    static Instant parseOptionalInstant(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(raw.strip());
        } catch (RuntimeException bad) {
            throw ApiException.invalid(field, "Invalid UTC timestamp for " + field + ": " + raw);
        }
    }

    static <T> Future<T> mapFailure(Throwable failure) {
        if (failure instanceof ApiException api) {
            return Future.failedFuture(api);
        }
        if (failure instanceof B2b2cException b2b) {
            ApiException mapped = switch (b2b.code()) {
                case INVALID_ARGUMENT -> ApiException.invalid(b2b.field(), b2b.getMessage());
                case MERCHANT_AUTH_FAILED, MERCHANT_TOKEN_INVALID ->
                        new ApiException(401, "MALL_" + b2b.code().name(), b2b.getMessage());
                case MERCHANT_FROZEN, MERCHANT_ROLE_FORBIDDEN, MERCHANT_SCOPE_DENIED ->
                        new ApiException(403, "MALL_" + b2b.code().name(), b2b.getMessage());
                case MERCHANT_NOT_FOUND, MERCHANT_APPLICATION_NOT_FOUND, MERCHANT_OPERATOR_NOT_FOUND,
                        SETTLEMENT_NOT_FOUND, WITHDRAWAL_NOT_FOUND, PAYOUT_ACCOUNT_NOT_FOUND,
                        CATEGORY_NOT_FOUND, SHOP_CATEGORY_NOT_FOUND ->
                        new ApiException(404, "MALL_" + b2b.code().name(), b2b.getMessage());
                case MERCHANT_CODE_EXISTS, MERCHANT_LICENSE_EXISTS, MERCHANT_USERNAME_EXISTS,
                        APPLICATION_STATE_CONFLICT, SETTLEMENT_EMPTY_PERIOD, SETTLEMENT_STATE_CONFLICT,
                        SETTLEMENT_JOB_RUNNING,
                        WITHDRAWAL_BELOW_MINIMUM, WITHDRAWAL_STATE_CONFLICT, PAYOUT_CHANNEL_FAILED,
                        OPTIMISTIC_LOCK_CONFLICT, INSUFFICIENT_BALANCE,
                        MERCHANT_DEBT_OUTSTANDING, MERCHANT_DEBT_REPAY_EXCEEDS_BALANCE,
                        MERCHANT_CLOSE_BLOCKED, DEPOSIT_INSUFFICIENT_BALANCE,
                        SHOP_CATEGORY_DEPTH_EXCEEDED, CONFLICT ->
                        new ApiException(409, "MALL_" + b2b.code().name(), b2b.getMessage());
            };
            return Future.failedFuture(mapped);
        }
        if (failure instanceof MallException mall) {
            ApiException mapped = switch (mall.code()) {
                case INVALID_ARGUMENT, REGION_INVALID, UNBALANCED_SETTLEMENT, PROMO_ALLOCATION_MISMATCH ->
                        ApiException.invalid(mall.field(), mall.getMessage());
                case MEDIA_SIZE_EXCEEDED ->
                        new ApiException(413, "MALL_" + mall.code().name(), mall.getMessage());
                case MEDIA_TYPE_UNSUPPORTED ->
                        new ApiException(415, "MALL_" + mall.code().name(), mall.getMessage());
                case INVALID_CREDENTIALS, PAYMENT_SIGNATURE_INVALID ->
                        new ApiException(401, "MALL_" + mall.code().name(), mall.getMessage());
                case MEMBER_FROZEN, MERCHANT_SCOPE_DENIED, PRODUCT_PUBLISH_REJECTED,
                        PICKUP_STAFF_NOT_AUTHORIZED ->
                        new ApiException(403, "MALL_" + mall.code().name(), mall.getMessage());
                case PICKUP_VERIFY_RATE_LIMITED ->
                        new ApiException(429, "MALL_" + mall.code().name(), mall.getMessage());
                case MEMBER_NOT_FOUND, MERCHANT_NOT_FOUND, CATEGORY_NOT_FOUND, SPU_NOT_FOUND,
                        SKU_NOT_FOUND, RESERVATION_NOT_FOUND, CART_ITEM_NOT_FOUND,
                        COUPON_TEMPLATE_NOT_FOUND, COUPON_NOT_FOUND, PAY_ORDER_NOT_FOUND,
                        ORDER_NOT_FOUND, PAYMENT_CHANNEL_NOT_FOUND,
                        SHIPPING_TEMPLATE_NOT_FOUND, SHIPMENT_NOT_FOUND, AFTER_SALE_NOT_FOUND,
                        ADDRESS_NOT_FOUND, MEDIA_NOT_FOUND, GUARANTEE_NOT_FOUND, REVIEW_NOT_FOUND,
                        NOTIFICATION_NOT_FOUND,
                        SECKILL_ACTIVITY_NOT_FOUND, SECKILL_ITEM_NOT_FOUND,
                        GROUP_BUY_ACTIVITY_NOT_FOUND, GROUP_BUY_ITEM_NOT_FOUND,
                        GROUP_BUY_GROUP_NOT_FOUND,
                        PICKUP_STORE_NOT_FOUND,
                        OPS_SLOT_NOT_FOUND, AGREEMENT_NOT_FOUND,
                        INVOICE_TITLE_NOT_FOUND, INVOICE_NOT_FOUND ->
                        new ApiException(404, "MALL_" + mall.code().name(), mall.getMessage());
                case PAYMENT_REFUND_FAILED, MEDIA_STORAGE_ERROR, LOGISTICS_QUERY_FAILED ->
                        new ApiException(502, "MALL_" + mall.code().name(), mall.getMessage());
                default -> new ApiException(409, "MALL_" + mall.code().name(), mall.getMessage());
            };
            return Future.failedFuture(mapped);
        }
        return Future.failedFuture(failure);
    }
}
