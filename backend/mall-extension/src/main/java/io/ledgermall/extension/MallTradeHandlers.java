package io.ledgermall.extension;

import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.core.command.ApplyAfterSaleCommand;
import io.ledgermall.core.command.ApplyAfterSaleItemInput;
import io.ledgermall.core.command.ArbitrateAfterSaleCommand;
import io.ledgermall.core.command.ConfirmReturnReceiptCommand;
import io.ledgermall.core.command.CreateShipmentCommand;
import io.ledgermall.core.command.CreateShipmentItemInput;
import io.ledgermall.core.command.CreateShippingTemplateCommand;
import io.ledgermall.core.command.EscalateAfterSaleCommand;
import io.ledgermall.core.command.ListAfterSalesQuery;
import io.ledgermall.core.command.ListOrdersQuery;
import io.ledgermall.core.command.ListShippingTemplatesQuery;
import io.ledgermall.core.command.OrderLineInput;
import io.ledgermall.core.command.PlaceOrderCommand;
import io.ledgermall.core.command.PreviewOrderCommand;
import io.ledgermall.core.command.ReviewAfterSaleCommand;
import io.ledgermall.core.command.ShippingTemplateRuleSpec;
import io.ledgermall.core.command.SubmitReturnShipmentCommand;
import io.ledgermall.core.command.UpdateShippingTemplateCommand;
import io.ledgermall.core.command.UpsertCartItemCommand;
import io.ledgermall.core.model.AfterSaleDecision;
import io.ledgermall.core.model.AfterSaleStatus;
import io.ledgermall.core.model.AfterSaleType;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.FulfillmentType;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.ShippingChargeType;
import io.ledgermall.core.model.ShippingTemplateStatus;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.CartService;
import io.ledgermall.core.service.LogisticsService;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.ShipmentService;
import io.ledgermall.core.service.ShippingTemplateService;
import io.ledgermall.core.spi.PaymentGateway.RawPaymentCallback;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.ledgermall.core.model.OAuthProvider;
import io.ledgermall.core.service.MemberOAuthService;
import io.vertx.ext.web.RoutingContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class MallTradeHandlers {
    private final CartService cartService;
    private final OrderService orderService;
    private final ShippingTemplateService shippingTemplateService;
    private final ShipmentService shipmentService;
    private final AfterSaleService afterSaleService;
    private final LogisticsService logisticsService;
    private final MemberOAuthService memberOAuthService;

    MallTradeHandlers(CartService cartService,
                      OrderService orderService,
                      ShippingTemplateService shippingTemplateService,
                      ShipmentService shipmentService,
                      AfterSaleService afterSaleService,
                      LogisticsService logisticsService,
                      MemberOAuthService memberOAuthService) {
        this.cartService = Objects.requireNonNull(cartService, "cartService");
        this.orderService = Objects.requireNonNull(orderService, "orderService");
        this.shippingTemplateService = Objects.requireNonNull(shippingTemplateService, "shippingTemplateService");
        this.shipmentService = Objects.requireNonNull(shipmentService, "shipmentService");
        this.afterSaleService = Objects.requireNonNull(afterSaleService, "afterSaleService");
        this.logisticsService = Objects.requireNonNull(logisticsService, "logisticsService");
        this.memberOAuthService = memberOAuthService;
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.ofEntries(
                Map.entry("mallGetCart", this::getCart),
                Map.entry("mallUpsertCartItem", this::upsertCartItem),
                Map.entry("mallRemoveCartItem", this::removeCartItem),
                Map.entry("mallPreviewOrder", this::previewOrder),
                Map.entry("mallPlaceOrder", this::placeOrder),
                Map.entry("mallListMyOrders", this::listMyOrders),
                Map.entry("mallGetMyOrder", this::getMyOrder),
                Map.entry("mallGetPayOrder", this::getPayOrder),
                Map.entry("mallCancelPayOrder", this::cancelPayOrder),
                Map.entry("mallConfirmBalancePayment", this::confirmBalancePayment),
                Map.entry("mallCompleteOrder", this::completeOrder),
                Map.entry("mallPaymentCallback", this::paymentCallback),
                Map.entry("mallAdminListOrders", this::adminListOrders),
                Map.entry("mallAdminGetOrder", this::adminGetOrder),
                Map.entry("mallAdminCreateShippingTemplate", this::adminCreateShippingTemplate),
                Map.entry("mallAdminListShippingTemplates", this::adminListShippingTemplates),
                Map.entry("mallAdminUpdateShippingTemplate", this::adminUpdateShippingTemplate),
                Map.entry("mallAdminCreateShipment", this::adminCreateShipment),
                Map.entry("mallAdminListOrderShipments", this::adminListOrderShipments),
                Map.entry("mallListMyOrderShipments", this::listMyOrderShipments),
                Map.entry("mallGetMyShipmentTracks", this::getMyShipmentTracks),
                Map.entry("mallAdminGetShipmentTracks", this::adminGetShipmentTracks),
                Map.entry("mallApplyAfterSale", this::applyAfterSale),
                Map.entry("mallListMyAfterSales", this::listMyAfterSales),
                Map.entry("mallGetMyAfterSale", this::getMyAfterSale),
                Map.entry("mallCancelAfterSale", this::cancelAfterSale),
                Map.entry("mallSubmitReturnShipment", this::submitReturnShipment),
                Map.entry("mallEscalateAfterSale", this::escalateAfterSale),
                Map.entry("mallAdminListAfterSales", this::adminListAfterSales),
                Map.entry("mallAdminGetAfterSale", this::adminGetAfterSale),
                Map.entry("mallAdminMerchantReviewAfterSale", this::adminMerchantReviewAfterSale),
                Map.entry("mallAdminConfirmReturnReceipt", this::adminConfirmReturnReceipt),
                Map.entry("mallAdminArbitrateAfterSale", this::adminArbitrateAfterSale),
                Map.entry("mallAdminRetryAfterSaleRefund", this::adminRetryAfterSaleRefund));
    }

    private Future<JsonObject> getCart(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        return cartService.getCart(MallHttpSupport.memberScope(principal), principal.id()).map(MallJson::cartView);
    }

    private Future<JsonObject> upsertCartItem(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        long skuId = MallHttpSupport.parsePositiveIdFromField(body.getString("skuId"), "skuId");
        int quantity = body.getInteger("quantity");
        boolean selected = body.getBoolean("selected", true);
        return cartService.upsertItem(MallHttpSupport.memberScope(principal), principal.id(),
                new UpsertCartItemCommand(skuId, quantity, selected)).map(MallJson::cartView);
    }

    private Future<JsonObject> removeCartItem(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        long skuId = MallHttpSupport.parsePositiveId(ctx.pathParam("skuId"));
        return cartService.removeItem(MallHttpSupport.memberScope(principal), principal.id(), skuId)
                .map(MallJson::cartView);
    }

    private Future<JsonObject> previewOrder(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        List<OrderLineInput> items = MallHttpSupport.parseOrderLines(body.getJsonArray("items"));
        boolean fromCart = body.getBoolean("fromCart", false);
        String couponNo = body.getString("couponNo");
        List<String> couponNos = MallHttpSupport.parseOptionalStringList(body, "couponNos");
        long pointsToUse = body.getLong("pointsToUse", 0L);
        Long seckillActivityId = MallHttpSupport.parseOptionalId(
                body.getString("seckillActivityId"), "seckillActivityId");
        Long addressId = MallHttpSupport.parseOptionalId(body.getString("addressId"), "addressId");
        String receiverRegionCode = body.getString("receiverRegionCode");
        FulfillmentType fulfillmentType = MallHttpSupport.parseEnum(body.getString("fulfillmentType"),
                FulfillmentType.class, "fulfillmentType", FulfillmentType.DELIVERY);
        Long pickupStoreId = MallHttpSupport.parseOptionalId(body.getString("pickupStoreId"), "pickupStoreId");
        return orderService.previewOrder(MallHttpSupport.memberScope(principal), principal.id(),
                        new PreviewOrderCommand(items, fromCart, couponNo, couponNos, pointsToUse,
                                seckillActivityId, addressId, receiverRegionCode, fulfillmentType, pickupStoreId))
                .map(MallJson::orderPreview);
    }

    private Future<JsonObject> placeOrder(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        List<OrderLineInput> items = MallHttpSupport.parseOrderLines(body.getJsonArray("items"));
        boolean fromCart = body.getBoolean("fromCart", false);
        List<String> couponNos = MallHttpSupport.parseOptionalStringList(body, "couponNos");
        long pointsToUse = body.getLong("pointsToUse", 0L);
        Long seckillActivityId = MallHttpSupport.parseOptionalId(
                body.getString("seckillActivityId"), "seckillActivityId");
        Integer ttlSeconds = body.getInteger("ttlSeconds");
        Long addressId = MallHttpSupport.parseOptionalId(body.getString("addressId"), "addressId");
        FulfillmentType fulfillmentType = MallHttpSupport.parseEnum(body.getString("fulfillmentType"),
                FulfillmentType.class, "fulfillmentType", FulfillmentType.DELIVERY);
        Long pickupStoreId = MallHttpSupport.parseOptionalId(body.getString("pickupStoreId"), "pickupStoreId");
        var scope = MallHttpSupport.memberScope(principal);
        String payChannel = body.getString("payChannel");
        String tradeType = body.getString("tradeType");
        String explicitOpenId = body.getString("openId");
        Future<String> openIdFuture = (explicitOpenId != null && !explicitOpenId.isBlank())
                || memberOAuthService == null
                || !"WECHAT_PAY".equalsIgnoreCase(payChannel)
                || !"JSAPI".equalsIgnoreCase(tradeType)
                ? Future.succeededFuture(explicitOpenId)
                : memberOAuthService.findOpenIdForMember(scope, principal.id(), OAuthProvider.WECHAT_MP);
        return openIdFuture.compose(resolvedOpenId -> orderService.placeOrder(scope, principal.id(), new PlaceOrderCommand(
                body.getString("idempotencyKey"),
                items,
                fromCart,
                body.getString("couponNo"),
                couponNos,
                pointsToUse,
                seckillActivityId,
                payChannel,
                tradeType,
                resolvedOpenId,
                body.getString("returnUrl"),
                addressId,
                body.getString("receiverName"),
                body.getString("receiverMobile"),
                body.getString("receiverAddress"),
                body.getString("receiverProvince"),
                body.getString("receiverCity"),
                body.getString("receiverDistrict"),
                body.getString("buyerRemark"),
                ttlSeconds,
                body.getString("receiverRegionCode"),
                null,
                null,
                fulfillmentType,
                pickupStoreId))).map(MallJson::placeOrderResult);
    }

    private Future<JsonObject> listMyOrders(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        OrderStatus status = MallHttpSupport.parseEnum(
                (String) params.get("status"), OrderStatus.class, "status", null);
        return orderService.listMemberOrders(MallHttpSupport.memberScope(principal), principal.id(),
                new ListOrdersQuery(status, null, (String) params.get("orderNo"),
                        (String) params.get("payOrderNo"), page, pageSize)).map(MallJson::orderPage);
    }

    private Future<JsonObject> getMyOrder(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        return orderService.getMemberOrder(MallHttpSupport.memberScope(principal), principal.id(), orderNo)
                .map(MallJson::orderDetail);
    }

    private Future<JsonObject> getPayOrder(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        String payOrderNo = ctx.pathParam("payOrderNo");
        return orderService.getMemberPayOrder(MallHttpSupport.memberScope(principal), principal.id(), payOrderNo)
                .map(MallJson::payOrderDetail);
    }

    private Future<JsonObject> cancelPayOrder(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        String payOrderNo = ctx.pathParam("payOrderNo");
        return orderService.cancelPayOrder(MallHttpSupport.memberScope(principal), principal.id(), payOrderNo)
                .map(MallJson::payOrder);
    }

    private Future<JsonObject> confirmBalancePayment(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        String payOrderNo = ctx.pathParam("payOrderNo");
        return orderService.confirmBalancePayment(MallHttpSupport.memberScope(principal), principal.id(), payOrderNo)
                .map(MallJson::paymentCallbackResult);
    }

    private Future<JsonObject> completeOrder(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        return orderService.completeOrder(MallHttpSupport.memberScope(principal), principal.id(), orderNo)
                .map(MallJson::orderDetail);
    }

    private Future<JsonObject> paymentCallback(RoutingContext ctx) {
        String channel = ctx.pathParam("channel");
        String rawBody = ctx.body().asString();
        String signature = ctx.request().getHeader(MockPaymentGateway.SIGNATURE_HEADER);
        var headers = new LinkedHashMap<String, String>();
        ctx.request().headers().forEach(e -> headers.put(e.getKey(), e.getValue()));
        return orderService.handlePaymentCallback(
                        MallScope.system(MallHttpSupport.resolveTenant(ctx, null)),
                        channel,
                        new RawPaymentCallback(rawBody == null ? "" : rawBody, signature, headers))
                .map(MallJson::paymentCallbackResult);
    }

    private Future<JsonObject> adminListOrders(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        OrderStatus status = MallHttpSupport.parseEnum(
                (String) params.get("status"), OrderStatus.class, "status", null);
        Long merchantId = MallHttpSupport.parseOptionalId((String) params.get("merchantId"), "merchantId");
        return orderService.listAdminOrders(MallHttpSupport.adminScope(principal),
                new ListOrdersQuery(status, merchantId, (String) params.get("orderNo"),
                        (String) params.get("payOrderNo"), page, pageSize)).map(MallJson::orderPage);
    }

    private Future<JsonObject> adminGetOrder(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        return orderService.getAdminOrder(MallHttpSupport.adminScope(principal), orderNo).map(MallJson::orderDetail);
    }

    private Future<JsonObject> adminCreateShippingTemplate(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        Long merchantId = MallHttpSupport.parseOptionalId(body.getString("merchantId"), "merchantId");
        ShippingChargeType chargeType = MallHttpSupport.requireEnum(
                body.getString("chargeType"), ShippingChargeType.class, "chargeType");
        long freeThresholdCents = body.getLong("freeThresholdCents", 0L);
        List<ShippingTemplateRuleSpec> rules = MallHttpSupport.parseShippingRules(body.getJsonArray("rules"));
        return shippingTemplateService.createTemplate(MallHttpSupport.adminScope(principal),
                new CreateShippingTemplateCommand(
                        merchantId,
                        body.getString("templateCode"),
                        body.getString("name"),
                        chargeType,
                        freeThresholdCents,
                        rules)).map(MallJson::shippingTemplateDetail);
    }

    private Future<JsonObject> adminListShippingTemplates(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = MallHttpSupport.parseOptionalId((String) params.get("merchantId"), "merchantId");
        ShippingTemplateStatus status = MallHttpSupport.parseEnum(
                (String) params.get("status"), ShippingTemplateStatus.class, "status", null);
        return shippingTemplateService.listAdminTemplates(MallHttpSupport.adminScope(principal),
                        new ListShippingTemplatesQuery(merchantId, status, page, pageSize))
                .map(MallJson::shippingTemplatePage);
    }

    private Future<JsonObject> adminUpdateShippingTemplate(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long templateId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = MallHttpSupport.body(ctx);
        ShippingChargeType chargeType = MallHttpSupport.requireEnum(
                body.getString("chargeType"), ShippingChargeType.class, "chargeType");
        long freeThresholdCents = body.getLong("freeThresholdCents", 0L);
        ShippingTemplateStatus status = MallHttpSupport.requireEnum(
                body.getString("status"), ShippingTemplateStatus.class, "status");
        long version = body.getLong("version");
        List<ShippingTemplateRuleSpec> rules = MallHttpSupport.parseShippingRules(body.getJsonArray("rules"));
        return shippingTemplateService.updateTemplate(MallHttpSupport.adminScope(principal),
                new UpdateShippingTemplateCommand(
                        templateId,
                        body.getString("name"),
                        chargeType,
                        freeThresholdCents,
                        status,
                        version,
                        rules)).map(MallJson::shippingTemplateDetail);
    }

    private Future<JsonObject> adminCreateShipment(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        JsonObject body = MallHttpSupport.body(ctx);
        JsonArray itemsArray = body.getJsonArray("items");
        List<CreateShipmentItemInput> items = new ArrayList<>(itemsArray == null ? 0 : itemsArray.size());
        if (itemsArray != null) {
            for (int i = 0; i < itemsArray.size(); i++) {
                JsonObject obj = itemsArray.getJsonObject(i);
                long orderItemId = MallHttpSupport.parsePositiveIdFromField(
                        obj.getString("orderItemId"), "items.orderItemId");
                int quantity = obj.getInteger("quantity");
                items.add(new CreateShipmentItemInput(orderItemId, quantity));
            }
        }
        return shipmentService.createShipment(MallHttpSupport.adminScope(principal), orderNo,
                new CreateShipmentCommand(
                        body.getString("carrierCode"),
                        body.getString("carrierName"),
                        body.getString("trackingNo"),
                        body.getString("remark"),
                        items)).map(MallJson::shipmentDetail);
    }

    private Future<JsonObject> adminListOrderShipments(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        return shipmentService.listAdminOrderShipments(MallHttpSupport.adminScope(principal), orderNo)
                .map(MallJson::shipmentDetailList);
    }

    private Future<JsonObject> listMyOrderShipments(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        return shipmentService.listMemberOrderShipments(MallHttpSupport.memberScope(principal), principal.id(), orderNo)
                .map(MallJson::shipmentDetailList);
    }

    private Future<JsonObject> getMyShipmentTracks(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        String shipmentNo = ctx.pathParam("shipmentNo");
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        boolean refresh = Boolean.TRUE.equals(params.get("refresh"));
        return logisticsService.getMemberShipmentTracks(
                        MallHttpSupport.memberScope(principal), principal.id(), orderNo, shipmentNo, refresh)
                .map(MallJson::logisticsTracks);
    }

    private Future<JsonObject> adminGetShipmentTracks(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        String shipmentNo = ctx.pathParam("shipmentNo");
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        boolean refresh = Boolean.TRUE.equals(params.get("refresh"));
        return logisticsService.getAdminShipmentTracks(
                        MallHttpSupport.adminScope(principal), orderNo, shipmentNo, refresh)
                .map(MallJson::logisticsTracks);
    }

    private Future<JsonObject> applyAfterSale(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        AfterSaleType afterSaleType = MallHttpSupport.requireEnum(
                body.getString("afterSaleType"), AfterSaleType.class, "afterSaleType");
        long refundShippingCents = body.getLong("refundShippingCents", 0L);
        Boolean restockOnRefund = body.getBoolean("restockOnRefund");
        JsonArray evidenceArray = body.getJsonArray("evidenceUrls");
        List<String> evidenceUrls = new ArrayList<>(evidenceArray == null ? 0 : evidenceArray.size());
        if (evidenceArray != null) {
            for (int i = 0; i < evidenceArray.size(); i++) {
                evidenceUrls.add(evidenceArray.getString(i));
            }
        }
        JsonArray itemsArray = body.getJsonArray("items");
        List<ApplyAfterSaleItemInput> items = new ArrayList<>(itemsArray == null ? 0 : itemsArray.size());
        if (itemsArray != null) {
            for (int i = 0; i < itemsArray.size(); i++) {
                JsonObject obj = itemsArray.getJsonObject(i);
                long orderItemId = MallHttpSupport.parsePositiveIdFromField(
                        obj.getString("orderItemId"), "items.orderItemId");
                int quantity = obj.getInteger("quantity");
                items.add(new ApplyAfterSaleItemInput(orderItemId, quantity));
            }
        }
        return afterSaleService.apply(MallHttpSupport.memberScope(principal), principal.id(), new ApplyAfterSaleCommand(
                body.getString("idempotencyKey"),
                body.getString("orderNo"),
                afterSaleType,
                body.getString("reasonCode"),
                body.getString("description"),
                refundShippingCents,
                restockOnRefund,
                evidenceUrls,
                items)).map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> listMyAfterSales(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        AfterSaleStatus status = MallHttpSupport.parseEnum(
                (String) params.get("status"), AfterSaleStatus.class, "status", null);
        return afterSaleService.listMemberAfterSales(MallHttpSupport.memberScope(principal), principal.id(),
                new ListAfterSalesQuery(status, null, (String) params.get("orderNo"),
                        (String) params.get("afterSaleNo"), page, pageSize)).map(MallJson::afterSalePage);
    }

    private Future<JsonObject> getMyAfterSale(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        return afterSaleService.getMemberAfterSale(
                        MallHttpSupport.memberScope(principal), principal.id(), afterSaleNo)
                .map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> cancelAfterSale(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        return afterSaleService.cancel(MallHttpSupport.memberScope(principal), principal.id(), afterSaleNo)
                .map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> submitReturnShipment(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        JsonObject body = MallHttpSupport.body(ctx);
        return afterSaleService.submitReturnShipment(
                MallHttpSupport.memberScope(principal), principal.id(), afterSaleNo,
                new SubmitReturnShipmentCommand(
                        body.getString("returnCarrierCode"),
                        body.getString("returnTrackingNo"))).map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> escalateAfterSale(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        JsonObject body = MallHttpSupport.body(ctx);
        String reason = body == null ? null : body.getString("reason");
        return afterSaleService.escalate(MallHttpSupport.memberScope(principal), principal.id(), afterSaleNo,
                new EscalateAfterSaleCommand(reason)).map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> adminListAfterSales(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        AfterSaleStatus status = MallHttpSupport.parseEnum(
                (String) params.get("status"), AfterSaleStatus.class, "status", null);
        Long merchantId = MallHttpSupport.parseOptionalId((String) params.get("merchantId"), "merchantId");
        return afterSaleService.listAdminAfterSales(MallHttpSupport.adminScope(principal),
                new ListAfterSalesQuery(status, merchantId, (String) params.get("orderNo"),
                        (String) params.get("afterSaleNo"), page, pageSize)).map(MallJson::afterSalePage);
    }

    private Future<JsonObject> adminGetAfterSale(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        return afterSaleService.getAdminAfterSale(MallHttpSupport.adminScope(principal), afterSaleNo)
                .map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> adminMerchantReviewAfterSale(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        JsonObject body = MallHttpSupport.body(ctx);
        AfterSaleDecision decision = MallHttpSupport.requireEnum(
                body.getString("decision"), AfterSaleDecision.class, "decision");
        return afterSaleService.merchantReview(MallHttpSupport.adminScope(principal), afterSaleNo,
                new ReviewAfterSaleCommand(decision, body.getString("remark"))).map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> adminConfirmReturnReceipt(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        JsonObject body = MallHttpSupport.body(ctx);
        Boolean restockOnRefund = body == null ? null : body.getBoolean("restockOnRefund");
        String remark = body == null ? null : body.getString("remark");
        return afterSaleService.confirmReturnReceipt(MallHttpSupport.adminScope(principal), afterSaleNo,
                new ConfirmReturnReceiptCommand(restockOnRefund, remark)).map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> adminArbitrateAfterSale(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        JsonObject body = MallHttpSupport.body(ctx);
        AfterSaleDecision decision = MallHttpSupport.requireEnum(
                body.getString("decision"), AfterSaleDecision.class, "decision");
        return afterSaleService.arbitrate(MallHttpSupport.adminScope(principal), afterSaleNo,
                new ArbitrateAfterSaleCommand(decision, body.getString("remark"))).map(MallJson::afterSaleDetail);
    }

    private Future<JsonObject> adminRetryAfterSaleRefund(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        return afterSaleService.retryRefund(MallHttpSupport.adminScope(principal), afterSaleNo)
                .map(MallJson::afterSaleDetail);
    }
}
