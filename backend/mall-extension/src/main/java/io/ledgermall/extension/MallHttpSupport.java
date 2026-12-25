package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.adminplatform.api.TenantScope;
import io.ledgermall.core.command.CreateSkuSpec;
import io.ledgermall.core.command.OrderLineInput;
import io.ledgermall.core.command.SaveMemberAddressCommand;
import io.ledgermall.core.command.ShippingTemplateRuleSpec;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class MallHttpSupport {
    private MallHttpSupport() {}

    static MallScope storefrontScope(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        if (principal instanceof MallPrincipal mallPrincipal) {
            return memberScope(mallPrincipal);
        }
        return MallScope.customer(resolveTenant(ctx, principal), MallChannel.H5);
    }

    static MallScope memberScope(MallPrincipal principal) {
        MallChannel channel = parseEnum(principal.tenantScope().channel(), MallChannel.class, "channel",
                MallChannel.H5);
        return MallScope.customer(principal.mallTenantId(), channel, principal.id());
    }

    static MallScope adminScope(AuthPrincipal principal) {
        return adminScope(null, principal);
    }

    static MallScope adminScope(RoutingContext ctx, AuthPrincipal principal) {
        String tenantId = resolveTenant(ctx, principal);
        TenantScope ts = principal.tenantScope();
        if (ts != null && ts.merchantId() != null) {
            return MallScope.merchant(tenantId, ts.merchantId(),
                    MallChannel.MERCHANT_PORTAL, principal.id());
        }
        return MallScope.adminPlatform(tenantId, principal.id());
    }

    static String resolveTenant(RoutingContext ctx, AuthPrincipal principal) {
        String explicit = ctx == null ? null : ctx.get("mallTenantId");
        String header = ctx == null ? null : ctx.request().getHeader("X-Tenant-Id");
        long scopeTenantId = (principal != null && principal.tenantScope() != null)
                ? principal.tenantScope().tenantId() : 0L;
        return MallScope.resolveTenantId(explicit, header, scopeTenantId);
    }

    static MallPrincipal requireMallPrincipal(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        if (principal instanceof MallPrincipal mallPrincipal) {
            return mallPrincipal;
        }
        throw ApiException.unauthorized();
    }

    static AuthPrincipal requireAdminPrincipal(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        if (principal == null || !"admin".equals(principal.realm())) {
            throw ApiException.unauthorized();
        }
        return principal;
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

    static long parseNonNegativeId(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return 0L;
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

    static List<String> parseOptionalStringList(JsonObject body, String field) {
        if (body == null || !body.containsKey(field) || body.getValue(field) == null) {
            return List.of();
        }
        JsonArray arr = body.getJsonArray(field);
        var list = new ArrayList<String>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            String val = arr.getString(i);
            if (val != null && !val.isBlank()) {
                list.add(val.strip());
            }
        }
        return list;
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

    static List<OrderLineInput> parseOrderLines(JsonArray array) {
        if (array == null || array.isEmpty()) {
            return List.of();
        }
        var list = new ArrayList<OrderLineInput>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JsonObject obj = array.getJsonObject(i);
            long skuId = parsePositiveIdFromField(obj.getString("skuId"), "items.skuId");
            int quantity = obj.getInteger("quantity");
            list.add(new OrderLineInput(skuId, quantity));
        }
        return list;
    }

    static SaveMemberAddressCommand parseAddressCommand(JsonObject body) {
        return new SaveMemberAddressCommand(
                body.getString("receiverName"),
                body.getString("receiverMobile"),
                parsePositiveIdFromField(body.getString("provinceId"), "provinceId"),
                parsePositiveIdFromField(body.getString("cityId"), "cityId"),
                parsePositiveIdFromField(body.getString("districtId"), "districtId"),
                body.getString("detailAddress"),
                body.getString("postalCode"),
                Boolean.TRUE.equals(body.getBoolean("isDefault", false)));
    }

    static JsonObject body(RoutingContext ctx) {
        return ctx.get("jsonBody");
    }

    static Map<String, Object> parameters(RoutingContext ctx) {
        return ctx.get("parameters");
    }

    static <T> Future<T> mapFailure(Throwable failure) {
        return Future.failedFuture(mapThrowable(failure));
    }

    static Throwable mapThrowable(Throwable failure) {
        if (failure instanceof ApiException api) {
            return api;
        }
        if (failure instanceof MallException mall) {
            return switch (mall.code()) {
                case INVALID_ARGUMENT, REGION_INVALID, UNBALANCED_SETTLEMENT, PROMO_ALLOCATION_MISMATCH ->
                        ApiException.invalid(mall.field(), mall.getMessage());
                case MEDIA_SIZE_EXCEEDED ->
                        new ApiException(413, "MALL_" + mall.code().name(), mall.getMessage());
                case MEDIA_TYPE_UNSUPPORTED ->
                        new ApiException(415, "MALL_" + mall.code().name(), mall.getMessage());
                case INVALID_CREDENTIALS -> new ApiException(401, "MALL_INVALID_CREDENTIALS", mall.getMessage());
                case PAYMENT_SIGNATURE_INVALID ->
                        new ApiException(401, "MALL_PAYMENT_SIGNATURE_INVALID", mall.getMessage());
                case MEMBER_FROZEN -> new ApiException(403, "MALL_MEMBER_FROZEN", mall.getMessage());
                case MERCHANT_SCOPE_DENIED -> new ApiException(403, "MALL_MERCHANT_SCOPE_DENIED", mall.getMessage());
                case PICKUP_STAFF_NOT_AUTHORIZED ->
                        new ApiException(403, "MALL_" + mall.code().name(), mall.getMessage());
                case PICKUP_VERIFY_RATE_LIMITED ->
                        new ApiException(429, "MALL_" + mall.code().name(), mall.getMessage());
                case PRODUCT_PUBLISH_REJECTED ->
                        new ApiException(403, "MALL_PRODUCT_PUBLISH_REJECTED", mall.getMessage());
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
                case MEMBER_MOBILE_EXISTS, CATEGORY_CODE_EXISTS, SPU_CODE_EXISTS, SKU_CODE_EXISTS,
                        SKU_SPEC_DUPLICATE, SPU_EDIT_NOT_ALLOWED, PRODUCT_NOT_APPROVED, PRODUCT_NOT_AVAILABLE,
                        INSUFFICIENT_STOCK, RESERVATION_STATE_CONFLICT, INVENTORY_RESERVATION_CONFLICT,
                        RESERVATION_DUPLICATE, OPTIMISTIC_LOCK_CONFLICT, MEDIA_IN_USE, COUPON_QUOTA_EXCEEDED,
                        COUPON_CLAIM_LIMIT_EXCEEDED, COUPON_NOT_AVAILABLE, COUPON_THRESHOLD_NOT_MET,
                        COUPON_MERCHANT_MISMATCH, COUPON_STACK_CONFLICT, INSUFFICIENT_POINTS,
                        PAY_ORDER_ALREADY_CLOSED, PAYMENT_AMOUNT_MISMATCH,
                        PAYMENT_CHANNEL_DISABLED,
                        ORDER_STATE_CONFLICT, INSUFFICIENT_BALANCE,
                        SHIPPING_TEMPLATE_CODE_EXISTS, SHIPMENT_EXCEEDS_ORDER_QTY,
                        AFTER_SALE_EXCEEDS_REFUNDABLE, AFTER_SALE_STATE_CONFLICT,
                        AFTER_SALE_ARBITRATION_NOT_ALLOWED, ADDRESS_LIMIT_EXCEEDED,
                        GUARANTEE_CODE_EXISTS, REVIEW_ALREADY_EXISTS, REVIEW_NOT_ALLOWED,
                        INVOICE_ALREADY_EXISTS, INVOICE_STATE_CONFLICT, INVOICE_AMOUNT_EXCEEDED,
                        SECKILL_NOT_ACTIVE, SECKILL_ONCE_LIMIT_EXCEEDED, SECKILL_USER_LIMIT_EXCEEDED,
                        SECKILL_OUT_OF_STOCK, SECKILL_PROMO_NOT_ALLOWED,
                        GROUP_BUY_NOT_ACTIVE, GROUP_BUY_ENTRY_DISABLED, GROUP_BUY_GROUP_CLOSED,
                        GROUP_BUY_GROUP_FULL, GROUP_BUY_GROUP_EXPIRED, GROUP_BUY_ALREADY_JOINED,
                        GROUP_BUY_LIMIT_EXCEEDED, GROUP_BUY_OUT_OF_STOCK, GROUP_BUY_NOT_READY,
                        GROUP_BUY_PROMO_NOT_ALLOWED,
                        PICKUP_DISABLED, PICKUP_STORE_UNAVAILABLE, PICKUP_ITEM_NOT_SUPPORTED,
                        PICKUP_CROSS_STORE_NOT_SUPPORTED, PICKUP_NOT_SUPPORTED,
                        PICKUP_ORDER_NOT_SHIPPABLE,
                        PICKUP_CREDENTIAL_INVALID, PICKUP_CREDENTIAL_EXPIRED, PICKUP_CREDENTIAL_USED,
                        PICKUP_CREDENTIAL_ATTEMPTS_EXCEEDED, PICKUP_ORDER_NOT_VERIFIABLE,
                        PICKUP_ORDER_HAS_OPEN_AFTER_SALE,
                        DISTRIBUTION_SELF_REFERRAL, DISTRIBUTION_CYCLE_DETECTED,
                        DISTRIBUTION_REFERRER_ALREADY_BOUND, CONFLICT ->
                        new ApiException(409, "MALL_" + mall.code().name(), mall.getMessage());
                case PAYMENT_REFUND_FAILED, MEDIA_STORAGE_ERROR, LOGISTICS_QUERY_FAILED ->
                        new ApiException(502, "MALL_" + mall.code().name(), mall.getMessage());
            };
        }
        return failure;
    }
}
