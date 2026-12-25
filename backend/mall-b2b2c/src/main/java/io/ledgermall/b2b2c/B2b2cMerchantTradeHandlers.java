package io.ledgermall.b2b2c;

import io.ledgermall.core.command.AddSkuCommand;
import io.ledgermall.core.command.AdjustInventoryCommand;
import io.ledgermall.core.command.ConfirmReturnReceiptCommand;
import io.ledgermall.core.command.CreateCouponTemplateCommand;
import io.ledgermall.core.command.CreateShipmentCommand;
import io.ledgermall.core.command.CreateShipmentItemInput;
import io.ledgermall.core.command.CreateShippingTemplateCommand;
import io.ledgermall.core.command.CreateSkuSpec;
import io.ledgermall.core.command.CreateSpuCommand;
import io.ledgermall.core.command.ListAdminSpusQuery;
import io.ledgermall.core.command.ListAfterSalesQuery;
import io.ledgermall.core.command.ListCouponTemplatesQuery;
import io.ledgermall.core.command.ListOrdersQuery;
import io.ledgermall.core.command.ListShippingTemplatesQuery;
import io.ledgermall.core.command.ReviewAfterSaleCommand;
import io.ledgermall.core.command.ShippingTemplateRuleSpec;
import io.ledgermall.core.command.UpdateShippingTemplateCommand;
import io.ledgermall.core.command.UpdateSpuCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.AfterSaleDecision;
import io.ledgermall.core.model.AfterSaleStatus;
import io.ledgermall.core.model.AuditStatus;
import io.ledgermall.core.model.CouponDiscountType;
import io.ledgermall.core.model.CouponTemplateStatus;
import io.ledgermall.core.model.GroupBuyActivityStatus;
import io.ledgermall.core.model.GroupBuyGroupStatus;
import io.ledgermall.core.model.GroupBuyItemStatus;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.SaleStatus;
import io.ledgermall.core.model.SeckillActivityStatus;
import io.ledgermall.core.model.SeckillItemStatus;
import io.ledgermall.core.model.ShippingChargeType;
import io.ledgermall.core.model.ShippingTemplateStatus;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.CouponService;
import io.ledgermall.core.service.GroupBuyService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.LogisticsService;
import io.ledgermall.core.service.MallCoreJson;
import io.ledgermall.core.service.MallProductOpsJson;
import io.ledgermall.core.model.ProductOpsModels.BatchSaleItemInput;
import io.ledgermall.core.model.ProductOpsModels.SpecDimension;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.ProductService;
import io.ledgermall.core.service.SeckillService;
import io.ledgermall.core.service.ShipmentService;
import io.ledgermall.core.service.ShippingTemplateService;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.GovernancePolicy.MerchantOperationType;
import io.ledgermall.core.spi.PromoAllocationStrategy.FundingParty;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class B2b2cMerchantTradeHandlers {
    private final GovernancePolicy governancePolicy;
    private final ProductService productService;
    private final InventoryService inventoryService;
    private final ShippingTemplateService shippingTemplateService;
    private final CouponService couponService;
    private final OrderService orderService;
    private final ShipmentService shipmentService;
    private final AfterSaleService afterSaleService;
    private final LogisticsService logisticsService;
    private final SeckillService seckillService;
    private final GroupBuyService groupBuyService;

    B2b2cMerchantTradeHandlers(GovernancePolicy governancePolicy,
                               ProductService productService,
                               InventoryService inventoryService,
                               ShippingTemplateService shippingTemplateService,
                               CouponService couponService,
                               OrderService orderService,
                               ShipmentService shipmentService,
                               AfterSaleService afterSaleService,
                               LogisticsService logisticsService,
                               SeckillService seckillService,
                               GroupBuyService groupBuyService) {
        this.governancePolicy = Objects.requireNonNull(governancePolicy, "governancePolicy");
        this.productService = Objects.requireNonNull(productService, "productService");
        this.inventoryService = Objects.requireNonNull(inventoryService, "inventoryService");
        this.shippingTemplateService = Objects.requireNonNull(shippingTemplateService, "shippingTemplateService");
        this.couponService = Objects.requireNonNull(couponService, "couponService");
        this.orderService = Objects.requireNonNull(orderService, "orderService");
        this.shipmentService = Objects.requireNonNull(shipmentService, "shipmentService");
        this.afterSaleService = Objects.requireNonNull(afterSaleService, "afterSaleService");
        this.logisticsService = Objects.requireNonNull(logisticsService, "logisticsService");
        this.seckillService = Objects.requireNonNull(seckillService, "seckillService");
        this.groupBuyService = Objects.requireNonNull(groupBuyService, "groupBuyService");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.ofEntries(
                Map.entry("mallMerchantListSpus", this::merchantListSpus),
                Map.entry("mallMerchantCreateSpu", this::merchantCreateSpu),
                Map.entry("mallMerchantGetSpu", this::merchantGetSpu),
                Map.entry("mallMerchantUpdateSpu", this::merchantUpdateSpu),
                Map.entry("mallMerchantAddSku", this::merchantAddSku),
                Map.entry("mallMerchantPublishSpu", this::merchantPublishSpu),
                Map.entry("mallMerchantChangeSpuSaleStatus", this::merchantChangeSpuSaleStatus),
                Map.entry("mallMerchantListSpecTemplates", this::merchantListSpecTemplates),
                Map.entry("mallMerchantCreateSpecTemplate", this::merchantCreateSpecTemplate),
                Map.entry("mallMerchantUpdateSpecTemplate", this::merchantUpdateSpecTemplate),
                Map.entry("mallMerchantPreviewSpecMatrix", this::merchantPreviewSpecMatrix),
                Map.entry("mallMerchantCopySpuDraft", this::merchantCopySpuDraft),
                Map.entry("mallMerchantBatchChangeSpuSaleStatus", this::merchantBatchChangeSpuSaleStatus),
                Map.entry("mallMerchantGetInventory", this::merchantGetInventory),
                Map.entry("mallMerchantAdjustInventory", this::merchantAdjustInventory),
                Map.entry("mallMerchantListInventoryLogs", this::merchantListInventoryLogs),
                Map.entry("mallMerchantListShippingTemplates", this::merchantListShippingTemplates),
                Map.entry("mallMerchantCreateShippingTemplate", this::merchantCreateShippingTemplate),
                Map.entry("mallMerchantUpdateShippingTemplate", this::merchantUpdateShippingTemplate),
                Map.entry("mallMerchantListCouponTemplates", this::merchantListCouponTemplates),
                Map.entry("mallMerchantCreateCouponTemplate", this::merchantCreateCouponTemplate),
                Map.entry("mallMerchantListOrders", this::merchantListOrders),
                Map.entry("mallMerchantGetOrder", this::merchantGetOrder),
                Map.entry("mallMerchantListOrderShipments", this::merchantListOrderShipments),
                Map.entry("mallMerchantCreateShipment", this::merchantCreateShipment),
                Map.entry("mallMerchantGetShipmentTracks", this::merchantGetShipmentTracks),
                Map.entry("mallMerchantListAfterSales", this::merchantListAfterSales),
                Map.entry("mallMerchantGetAfterSale", this::merchantGetAfterSale),
                Map.entry("mallMerchantReviewAfterSale", this::merchantReviewAfterSale),
                Map.entry("mallMerchantConfirmReturnReceipt", this::merchantConfirmReturnReceipt),
                Map.entry("mallMerchantRetryAfterSaleRefund", this::merchantRetryAfterSaleRefund),
                Map.entry("mallMerchantListSeckillActivities", this::merchantListSeckillActivities),
                Map.entry("mallMerchantCreateSeckillActivity", this::merchantCreateSeckillActivity),
                Map.entry("mallMerchantUpsertSeckillItem", this::merchantUpsertSeckillItem),
                Map.entry("mallMerchantListGroupBuyActivities", this::merchantListGroupBuyActivities),
                Map.entry("mallMerchantCreateGroupBuyActivity", this::merchantCreateGroupBuyActivity),
                Map.entry("mallMerchantUpdateGroupBuyActivity", this::merchantUpdateGroupBuyActivity),
                Map.entry("mallMerchantUpsertGroupBuyItem", this::merchantUpsertGroupBuyItem),
                Map.entry("mallMerchantListGroupBuyGroups", this::merchantListGroupBuyGroups));
    }

    private Future<JsonObject> merchantListSpus(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        SaleStatus saleStatus = B2b2cHttpSupport.parseEnum(
                (String) params.get("saleStatus"), SaleStatus.class, "saleStatus", null);
        AuditStatus auditStatus = B2b2cHttpSupport.parseEnum(
                (String) params.get("auditStatus"), AuditStatus.class, "auditStatus", null);
        Long categoryId = B2b2cHttpSupport.parseOptionalId((String) params.get("categoryId"), "categoryId");
        String keyword = (String) params.get("keyword");
        return productService.listAdminSpus(B2b2cHttpSupport.merchantScope(principal),
                        new ListAdminSpusQuery(principal.merchantId(), saleStatus, auditStatus,
                                categoryId, keyword, page, pageSize))
                .map(B2b2cJson::spuPage);
    }

    private Future<JsonObject> merchantCreateSpu(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        long categoryId = B2b2cHttpSupport.parsePositiveIdFromField(body.getString("categoryId"), "categoryId");
        ItemType itemType = B2b2cHttpSupport.parseEnum(
                body.getString("itemType"), ItemType.class, "itemType", ItemType.PHYSICAL);
        Long shippingTemplateId = B2b2cHttpSupport.parseOptionalId(
                body.getString("shippingTemplateId"), "shippingTemplateId");
        JsonObject attrsObj = body.getJsonObject("attributes");
        Map<String, Object> attributes = attrsObj == null ? null : attrsObj.getMap();
        JsonArray skusArray = body.getJsonArray("skus");
        List<CreateSkuSpec> skus = new ArrayList<>(skusArray == null ? 0 : skusArray.size());
        if (skusArray != null) {
            for (int i = 0; i < skusArray.size(); i++) {
                skus.add(B2b2cHttpSupport.parseSkuSpec(skusArray.getJsonObject(i)));
            }
        }
        return productService.createSpu(B2b2cHttpSupport.merchantScope(principal), new CreateSpuCommand(
                        principal.merchantId(),
                        body.getString("spuCode"),
                        categoryId,
                        body.getString("title"),
                        body.getString("subtitle"),
                        body.getString("mainImageUrl"),
                        itemType,
                        shippingTemplateId,
                        attributes,
                        skus,
                        B2b2cHttpSupport.parseOptionalIdList(body, "guaranteeIds")))
                .map(B2b2cJson::adminSpuDetail);
    }

    private Future<JsonObject> merchantGetSpu(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        long spuId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("id"));
        return productService.getAdminSpu(B2b2cHttpSupport.merchantScope(principal), spuId)
                .map(B2b2cJson::adminSpuDetail);
    }

    private Future<JsonObject> merchantUpdateSpu(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long spuId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        long categoryId = B2b2cHttpSupport.parsePositiveIdFromField(body.getString("categoryId"), "categoryId");
        ItemType itemType = B2b2cHttpSupport.requireEnum(body.getString("itemType"), ItemType.class, "itemType");
        Long shippingTemplateId = B2b2cHttpSupport.parseOptionalId(
                body.getString("shippingTemplateId"), "shippingTemplateId");
        JsonObject attrsObj = body.getJsonObject("attributes");
        Map<String, Object> attributes = attrsObj == null ? null : attrsObj.getMap();
        long version = body.getLong("version");
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        return B2b2cHttpSupport.requireGovernanceAllowed(
                        governancePolicy, scope, principal.merchantId(), MerchantOperationType.UPDATE_PRODUCT)
                .compose(ignored -> productService.updateSpu(scope, new UpdateSpuCommand(
                        spuId,
                        categoryId,
                        body.getString("title"),
                        body.getString("subtitle"),
                        body.getString("mainImageUrl"),
                        itemType,
                        shippingTemplateId,
                        attributes,
                        version,
                        B2b2cHttpSupport.parseOptionalIdList(body, "guaranteeIds"))))
                .map(B2b2cJson::adminSpuDetail);
    }

    private Future<JsonObject> merchantAddSku(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long spuId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("id"));
        CreateSkuSpec spec = B2b2cHttpSupport.parseSkuSpec(B2b2cHttpSupport.body(ctx));
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        return B2b2cHttpSupport.requireGovernanceAllowed(
                        governancePolicy, scope, principal.merchantId(), MerchantOperationType.UPDATE_PRODUCT)
                .compose(ignored -> productService.addSku(scope, new AddSkuCommand(spuId, spec)))
                .map(B2b2cJson::adminSku);
    }

    private Future<JsonObject> merchantPublishSpu(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long spuId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("id"));
        return productService.publishSpu(B2b2cHttpSupport.merchantScope(principal), spuId)
                .map(B2b2cJson::adminSpuDetail);
    }

    private Future<JsonObject> merchantChangeSpuSaleStatus(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long spuId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        SaleStatus saleStatus = B2b2cHttpSupport.requireEnum(
                body.getString("saleStatus"), SaleStatus.class, "saleStatus");
        if (saleStatus != SaleStatus.ON_SALE && saleStatus != SaleStatus.OFF_SALE) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "saleStatus",
                    "Merchant may only set saleStatus to ON_SALE or OFF_SALE");
        }
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        return B2b2cHttpSupport.requireGovernanceAllowed(
                        governancePolicy, scope, principal.merchantId(), MerchantOperationType.UPDATE_PRODUCT)
                .compose(ignored -> productService.changeSaleStatus(scope, spuId, saleStatus))
                .map(B2b2cJson::adminSpuDetail);
    }

    private Future<JsonObject> merchantListSpecTemplates(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        return productService.listSpecTemplates(B2b2cHttpSupport.merchantScope(principal))
                .map(MallProductOpsJson::specTemplateList);
    }

    private Future<JsonObject> merchantCreateSpecTemplate(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        return productService.createSpecTemplate(B2b2cHttpSupport.merchantScope(principal),
                        body.getString("name"), parseSpecDimensions(body.getJsonArray("dimensions")))
                .map(MallProductOpsJson::specTemplateView);
    }

    private Future<JsonObject> merchantUpdateSpecTemplate(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long id = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        return productService.updateSpecTemplate(B2b2cHttpSupport.merchantScope(principal), id,
                        body.getString("name"), parseSpecDimensions(body.getJsonArray("dimensions")))
                .map(MallProductOpsJson::specTemplateView);
    }

    private Future<JsonObject> merchantPreviewSpecMatrix(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        Long templateId = B2b2cHttpSupport.parseOptionalId(body.getString("templateId"), "templateId");
        List<SpecDimension> dims = body.getJsonArray("dimensions") == null
                ? null : parseSpecDimensions(body.getJsonArray("dimensions"));
        return productService.previewSpecMatrix(B2b2cHttpSupport.merchantScope(principal), templateId, dims)
                .map(MallProductOpsJson::specMatrixPreview);
    }

    private Future<JsonObject> merchantCopySpuDraft(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long spuId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        return productService.copySpuDraft(B2b2cHttpSupport.merchantScope(principal), spuId,
                        body == null ? null : body.getString("spuCode"),
                        body == null ? null : body.getString("title"))
                .map(B2b2cJson::adminSpuDetail);
    }

    private Future<JsonObject> merchantBatchChangeSpuSaleStatus(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        SaleStatus target = B2b2cHttpSupport.requireEnum(body.getString("saleStatus"), SaleStatus.class, "saleStatus");
        if (target != SaleStatus.ON_SALE && target != SaleStatus.OFF_SALE) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "saleStatus",
                    "Merchant may only batch set saleStatus to ON_SALE or OFF_SALE");
        }
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        return B2b2cHttpSupport.requireGovernanceAllowed(
                        governancePolicy, scope, principal.merchantId(), MerchantOperationType.UPDATE_PRODUCT)
                .compose(ignored -> productService.batchChangeSaleStatus(scope,
                        parseBatchSpecItems(body.getJsonArray("items")), target))
                .map(MallProductOpsJson::batchSaleResult);
    }

    private static List<SpecDimension> parseSpecDimensions(JsonArray array) {
        if (array == null) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "dimensions", "dimensions is required");
        }
        List<SpecDimension> out = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JsonObject obj = array.getJsonObject(i);
            if (obj == null) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "dimensions", "dimension must not be null");
            JsonArray valuesArr = obj.getJsonArray("values");
            var values = new ArrayList<String>();
            if (valuesArr != null) {
                for (int j = 0; j < valuesArr.size(); j++) values.add(valuesArr.getString(j));
            }
            out.add(new SpecDimension(obj.getString("name"), values));
        }
        return out;
    }

    private static List<BatchSaleItemInput> parseBatchSpecItems(JsonArray array) {
        if (array == null) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "items", "items is required");
        List<BatchSaleItemInput> out = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JsonObject obj = array.getJsonObject(i);
            if (obj == null) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "items", "items item must not be null");
            long spuId = B2b2cHttpSupport.parsePositiveIdFromField(obj.getString("spuId"), "items.spuId");
            Long expected = obj.getValue("expectedVersion") == null ? null : obj.getLong("expectedVersion");
            out.add(new BatchSaleItemInput(spuId, expected));
        }
        return out;
    }

    private Future<JsonObject> merchantGetInventory(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        long skuId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("skuId"));
        return inventoryService.getBySkuId(B2b2cHttpSupport.merchantScope(principal), skuId)
                .map(B2b2cJson::inventory);
    }

    private Future<JsonObject> merchantAdjustInventory(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long skuId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("skuId"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        long deltaQty = body.getLong("deltaQty");
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        return B2b2cHttpSupport.requireGovernanceAllowed(
                        governancePolicy, scope, principal.merchantId(), MerchantOperationType.UPDATE_PRODUCT)
                .compose(ignored -> inventoryService.adjustAvailable(scope, new AdjustInventoryCommand(
                        skuId,
                        deltaQty,
                        body.getString("idempotencyKey"),
                        body.getString("bizNo"),
                        body.getString("remark"))))
                .map(B2b2cJson::adjustInventoryResult);
    }

    private Future<JsonObject> merchantListInventoryLogs(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        long skuId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("skuId"));
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return inventoryService.listLogs(B2b2cHttpSupport.merchantScope(principal), skuId, page, pageSize)
                .map(B2b2cJson::inventoryLogPage);
    }

    private Future<JsonObject> merchantListShippingTemplates(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        ShippingTemplateStatus status = B2b2cHttpSupport.parseEnum((String) params.get("status"),
                ShippingTemplateStatus.class, "status", null);
        return shippingTemplateService.listAdminTemplates(B2b2cHttpSupport.merchantScope(principal),
                        new ListShippingTemplatesQuery(principal.merchantId(), status, page, pageSize))
                .map(B2b2cJson::shippingTemplatePage);
    }

    private Future<JsonObject> merchantCreateShippingTemplate(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        ShippingChargeType chargeType = B2b2cHttpSupport.requireEnum(body.getString("chargeType"),
                ShippingChargeType.class, "chargeType");
        long freeThresholdCents = body.getLong("freeThresholdCents", 0L);
        List<ShippingTemplateRuleSpec> rules = B2b2cHttpSupport.parseShippingRules(body.getJsonArray("rules"));
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        return B2b2cHttpSupport.requireGovernanceAllowed(
                        governancePolicy, scope, principal.merchantId(), MerchantOperationType.UPDATE_PRODUCT)
                .compose(ignored -> shippingTemplateService.createTemplate(scope, new CreateShippingTemplateCommand(
                        principal.merchantId(),
                        body.getString("templateCode"),
                        body.getString("name"),
                        chargeType,
                        freeThresholdCents,
                        rules)))
                .map(B2b2cJson::shippingTemplateDetail);
    }

    private Future<JsonObject> merchantUpdateShippingTemplate(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long templateId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        ShippingChargeType chargeType = B2b2cHttpSupport.requireEnum(body.getString("chargeType"),
                ShippingChargeType.class, "chargeType");
        long freeThresholdCents = body.getLong("freeThresholdCents", 0L);
        ShippingTemplateStatus status = B2b2cHttpSupport.requireEnum(body.getString("status"),
                ShippingTemplateStatus.class, "status");
        long version = body.getLong("version");
        List<ShippingTemplateRuleSpec> rules = B2b2cHttpSupport.parseShippingRules(body.getJsonArray("rules"));
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        return B2b2cHttpSupport.requireGovernanceAllowed(
                        governancePolicy, scope, principal.merchantId(), MerchantOperationType.UPDATE_PRODUCT)
                .compose(ignored -> shippingTemplateService.updateTemplate(scope, new UpdateShippingTemplateCommand(
                        templateId,
                        body.getString("name"),
                        chargeType,
                        freeThresholdCents,
                        status,
                        version,
                        rules)))
                .map(B2b2cJson::shippingTemplateDetail);
    }

    private Future<JsonObject> merchantListCouponTemplates(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        CouponTemplateStatus status = B2b2cHttpSupport.parseEnum((String) params.get("status"),
                CouponTemplateStatus.class, "status", null);
        return couponService.listAdminTemplates(B2b2cHttpSupport.merchantScope(principal),
                        new ListCouponTemplatesQuery(principal.merchantId(), status, page, pageSize))
                .map(B2b2cJson::couponTemplatePage);
    }

    private Future<JsonObject> merchantCreateCouponTemplate(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        CouponDiscountType discountType = B2b2cHttpSupport.requireEnum(body.getString("discountType"),
                CouponDiscountType.class, "discountType");
        FundingParty fundingParty = B2b2cHttpSupport.requireEnum(body.getString("fundingParty"),
                FundingParty.class, "fundingParty");
        int platformShareBps = body.getInteger("platformShareBps");
        if (fundingParty != FundingParty.MERCHANT) {
            throw new MallException(MallErrorCode.MERCHANT_SCOPE_DENIED, "fundingParty",
                    "Merchant coupon templates only support fundingParty=MERCHANT");
        }
        if (platformShareBps != 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "platformShareBps",
                    "Merchant coupon templates require platformShareBps = 0");
        }
        long thresholdCents = body.getLong("thresholdCents", 0L);
        long discountValue = body.getLong("discountValue");
        long maxDiscountCents = body.getLong("maxDiscountCents", 0L);
        int totalQuota = body.getInteger("totalQuota");
        int perMemberLimit = body.getInteger("perMemberLimit", 1);
        Instant validFrom = B2b2cHttpSupport.parseInstant(body.getString("validFrom"), "validFrom");
        Instant validTo = B2b2cHttpSupport.parseInstant(body.getString("validTo"), "validTo");
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        return B2b2cHttpSupport.requireGovernanceAllowed(
                        governancePolicy, scope, principal.merchantId(), MerchantOperationType.MANAGE_PROMO)
                .compose(ignored -> couponService.createTemplate(scope, new CreateCouponTemplateCommand(
                        principal.merchantId(),
                        body.getString("templateCode"),
                        body.getString("name"),
                        discountType,
                        FundingParty.MERCHANT,
                        0,
                        thresholdCents,
                        discountValue,
                        maxDiscountCents,
                        totalQuota,
                        perMemberLimit,
                        validFrom,
                        validTo)))
                .map(B2b2cJson::couponTemplate);
    }

    private Future<JsonObject> merchantListOrders(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        OrderStatus status = B2b2cHttpSupport.parseEnum(
                (String) params.get("status"), OrderStatus.class, "status", null);
        return orderService.listAdminOrders(B2b2cHttpSupport.merchantScope(principal),
                        new ListOrdersQuery(status, principal.merchantId(), (String) params.get("orderNo"),
                                (String) params.get("payOrderNo"), page, pageSize))
                .map(B2b2cJson::orderPage);
    }

    private Future<JsonObject> merchantGetOrder(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        String orderNo = ctx.pathParam("orderNo");
        return orderService.getAdminOrder(B2b2cHttpSupport.merchantScope(principal), orderNo)
                .map(B2b2cJson::orderDetail);
    }

    private Future<JsonObject> merchantListOrderShipments(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        String orderNo = ctx.pathParam("orderNo");
        return shipmentService.listAdminOrderShipments(B2b2cHttpSupport.merchantScope(principal), orderNo)
                .map(B2b2cJson::shipmentDetailList);
    }

    private Future<JsonObject> merchantCreateShipment(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        String orderNo = ctx.pathParam("orderNo");
        JsonObject body = B2b2cHttpSupport.body(ctx);
        JsonArray itemsArray = body.getJsonArray("items");
        List<CreateShipmentItemInput> items = new ArrayList<>(itemsArray == null ? 0 : itemsArray.size());
        if (itemsArray != null) {
            for (int i = 0; i < itemsArray.size(); i++) {
                JsonObject obj = itemsArray.getJsonObject(i);
                long orderItemId = B2b2cHttpSupport.parsePositiveIdFromField(
                        obj.getString("orderItemId"), "items.orderItemId");
                int quantity = obj.getInteger("quantity");
                items.add(new CreateShipmentItemInput(orderItemId, quantity));
            }
        }
        return shipmentService.createShipment(B2b2cHttpSupport.merchantScope(principal), orderNo,
                        new CreateShipmentCommand(
                                body.getString("carrierCode"),
                                body.getString("carrierName"),
                                body.getString("trackingNo"),
                                body.getString("remark"),
                                items))
                .map(B2b2cJson::shipmentDetail);
    }

    private Future<JsonObject> merchantGetShipmentTracks(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        String orderNo = ctx.pathParam("orderNo");
        String shipmentNo = ctx.pathParam("shipmentNo");
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        boolean refresh = Boolean.TRUE.equals(params.get("refresh"));
        return logisticsService.getAdminShipmentTracks(
                        B2b2cHttpSupport.merchantScope(principal), orderNo, shipmentNo, refresh)
                .map(B2b2cJson::logisticsTracks);
    }

    private Future<JsonObject> merchantListAfterSales(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        AfterSaleStatus status = B2b2cHttpSupport.parseEnum(
                (String) params.get("status"), AfterSaleStatus.class, "status", null);
        return afterSaleService.listAdminAfterSales(B2b2cHttpSupport.merchantScope(principal),
                        new ListAfterSalesQuery(status, principal.merchantId(),
                                (String) params.get("orderNo"),
                                (String) params.get("afterSaleNo"),
                                page, pageSize))
                .map(B2b2cJson::afterSalePage);
    }

    private Future<JsonObject> merchantGetAfterSale(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        return afterSaleService.getAdminAfterSale(B2b2cHttpSupport.merchantScope(principal), afterSaleNo)
                .map(B2b2cJson::afterSaleDetail);
    }

    private Future<JsonObject> merchantReviewAfterSale(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        JsonObject body = B2b2cHttpSupport.body(ctx);
        AfterSaleDecision decision = B2b2cHttpSupport.requireEnum(body.getString("decision"),
                AfterSaleDecision.class, "decision");
        return afterSaleService.merchantReview(B2b2cHttpSupport.merchantScope(principal), afterSaleNo,
                        new ReviewAfterSaleCommand(decision, body.getString("remark")))
                .map(B2b2cJson::afterSaleDetail);
    }

    private Future<JsonObject> merchantConfirmReturnReceipt(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        JsonObject body = B2b2cHttpSupport.body(ctx);
        Boolean restockOnRefund = body == null ? null : body.getBoolean("restockOnRefund");
        String remark = body == null ? null : body.getString("remark");
        MallScope scope = B2b2cHttpSupport.merchantScope(principal);
        return B2b2cHttpSupport.requireGovernanceAllowed(
                        governancePolicy, scope, principal.merchantId(), MerchantOperationType.HANDLE_AFTER_SALE)
                .compose(ignored -> afterSaleService.confirmReturnReceipt(scope, afterSaleNo,
                        new ConfirmReturnReceiptCommand(restockOnRefund, remark)))
                .map(B2b2cJson::afterSaleDetail);
    }

    private Future<JsonObject> merchantRetryAfterSaleRefund(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        String afterSaleNo = ctx.pathParam("afterSaleNo");
        return afterSaleService.retryRefund(B2b2cHttpSupport.merchantScope(principal), afterSaleNo)
                .map(B2b2cJson::afterSaleDetail);
    }

    private Future<JsonObject> merchantListGroupBuyActivities(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        GroupBuyActivityStatus status = B2b2cHttpSupport.parseEnum((String) params.get("status"),
                GroupBuyActivityStatus.class, "status", null);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return groupBuyService.listAdminActivities(
                        B2b2cHttpSupport.merchantScope(principal), principal.merchantId(), status, page, pageSize)
                .map(MallCoreJson::groupBuyActivityPage);
    }

    private Future<JsonObject> merchantCreateGroupBuyActivity(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        Instant startAt = B2b2cHttpSupport.parseInstant(body.getString("startAt"), "startAt");
        Instant endAt = B2b2cHttpSupport.parseInstant(body.getString("endAt"), "endAt");
        Boolean buyerEntryEnabled = body.containsKey("buyerEntryEnabled")
                ? body.getBoolean("buyerEntryEnabled") : null;
        GroupBuyActivityStatus status = B2b2cHttpSupport.parseEnum(body.getString("status"),
                GroupBuyActivityStatus.class, "status", null);
        return groupBuyService.createActivity(
                        B2b2cHttpSupport.merchantScope(principal), principal.merchantId(),
                        body.getString("title"), startAt, endAt, buyerEntryEnabled, status)
                .map(MallCoreJson::groupBuyActivityDetail);
    }

    private Future<JsonObject> merchantUpdateGroupBuyActivity(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long activityId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("activityId"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        Instant startAt = B2b2cHttpSupport.parseOptionalInstant(body.getString("startAt"), "startAt");
        Instant endAt = B2b2cHttpSupport.parseOptionalInstant(body.getString("endAt"), "endAt");
        Boolean buyerEntryEnabled = body.containsKey("buyerEntryEnabled")
                ? body.getBoolean("buyerEntryEnabled") : null;
        GroupBuyActivityStatus status = B2b2cHttpSupport.parseEnum(body.getString("status"),
                GroupBuyActivityStatus.class, "status", null);
        long version = body.getLong("version");
        return groupBuyService.updateActivity(B2b2cHttpSupport.merchantScope(principal), activityId,
                        body.getString("title"), startAt, endAt, buyerEntryEnabled, status, version)
                .map(MallCoreJson::groupBuyActivityDetail);
    }

    private Future<JsonObject> merchantUpsertGroupBuyItem(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long activityId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("activityId"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        long skuId = B2b2cHttpSupport.parsePositiveIdFromField(body.getString("skuId"), "skuId");
        long groupPriceCents = body.getLong("groupPriceCents");
        int groupSize = body.getInteger("groupSize");
        int totalStock = body.getInteger("totalStock");
        int purchaseLimit = body.getInteger("purchaseLimit");
        int groupValidMinutes = body.getInteger("groupValidMinutes");
        int sortOrder = body.getInteger("sortOrder", 0);
        GroupBuyItemStatus status = B2b2cHttpSupport.parseEnum(body.getString("status"),
                GroupBuyItemStatus.class, "status", GroupBuyItemStatus.ACTIVE);
        return groupBuyService.upsertItem(
                        B2b2cHttpSupport.merchantScope(principal), activityId, skuId,
                        groupPriceCents, groupSize, totalStock, purchaseLimit, groupValidMinutes,
                        sortOrder, status)
                .map(MallCoreJson::groupBuyItem);
    }
    private Future<JsonObject> merchantListGroupBuyGroups(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        Long activityId = B2b2cHttpSupport.parseOptionalId((String) params.get("activityId"), "activityId");
        GroupBuyGroupStatus status = B2b2cHttpSupport.parseEnum((String) params.get("status"),
                GroupBuyGroupStatus.class, "status", null);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return groupBuyService.listAdminGroupRecords(
                        B2b2cHttpSupport.merchantScope(principal), null, activityId, status, page, pageSize)
                .map(result -> MallCoreJson.groupBuyGroupRecordPage(result, Instant.now()));
    }

    private Future<JsonObject> merchantListSeckillActivities(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.ALL_ROLES);
        Map<String, Object> params = B2b2cHttpSupport.parameters(ctx);
        SeckillActivityStatus status = B2b2cHttpSupport.parseEnum((String) params.get("status"),
                SeckillActivityStatus.class, "status", null);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return seckillService.listAdminActivities(
                        B2b2cHttpSupport.merchantScope(principal), principal.merchantId(), status, page, pageSize)
                .map(MallCoreJson::seckillActivityPage);
    }

    private Future<JsonObject> merchantCreateSeckillActivity(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        JsonObject body = B2b2cHttpSupport.body(ctx);
        Instant startAt = B2b2cHttpSupport.parseInstant(body.getString("startAt"), "startAt");
        Instant endAt = B2b2cHttpSupport.parseInstant(body.getString("endAt"), "endAt");
        SeckillActivityStatus status = B2b2cHttpSupport.parseEnum(body.getString("status"),
                SeckillActivityStatus.class, "status", SeckillActivityStatus.ACTIVE);
        return seckillService.createActivity(
                        B2b2cHttpSupport.merchantScope(principal), principal.merchantId(),
                        body.getString("title"), startAt, endAt, status)
                .map(MallCoreJson::seckillActivityDetail);
    }

    private Future<JsonObject> merchantUpsertSeckillItem(RoutingContext ctx) {
        MerchantPrincipal principal = B2b2cHttpSupport.requireMerchantPrincipal(ctx, B2b2cHttpSupport.OPS_ROLES);
        long activityId = B2b2cHttpSupport.parsePositiveId(ctx.pathParam("activityId"));
        JsonObject body = B2b2cHttpSupport.body(ctx);
        long skuId = B2b2cHttpSupport.parsePositiveIdFromField(body.getString("skuId"), "skuId");
        long seckillPriceCents = body.getLong("seckillPriceCents");
        int totalStock = body.getInteger("totalStock");
        int onceLimit = body.getInteger("onceLimit");
        int userTotalLimit = body.getInteger("userTotalLimit");
        int sortOrder = body.getInteger("sortOrder", 0);
        SeckillItemStatus status = B2b2cHttpSupport.parseEnum(body.getString("status"),
                SeckillItemStatus.class, "status", SeckillItemStatus.ACTIVE);
        return seckillService.upsertItem(
                        B2b2cHttpSupport.merchantScope(principal), activityId, skuId,
                        seckillPriceCents, totalStock, onceLimit, userTotalLimit, sortOrder, status)
                .map(MallCoreJson::seckillItem);
    }
}
