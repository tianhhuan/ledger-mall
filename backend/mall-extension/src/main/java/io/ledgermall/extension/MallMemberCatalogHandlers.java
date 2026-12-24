package io.ledgermall.extension;

import io.adminplatform.api.AuthPrincipal;
import io.ledgermall.core.command.AddSkuCommand;
import io.ledgermall.core.command.AdjustInventoryCommand;
import io.ledgermall.core.command.AuditSpuCommand;
import io.ledgermall.core.command.CreateCategoryCommand;
import io.ledgermall.core.command.CreateGuaranteeCommand;
import io.ledgermall.core.command.CreateReviewCommand;
import io.ledgermall.core.command.CreateSkuSpec;
import io.ledgermall.core.command.CreateSpuCommand;
import io.ledgermall.core.command.ListAdminSpusQuery;
import io.ledgermall.core.command.ListStoreSpusQuery;
import io.ledgermall.core.command.UpdateCategoryCommand;
import io.ledgermall.core.command.UpdateGuaranteeCommand;
import io.ledgermall.core.command.UpdateSpuCommand;
import io.ledgermall.core.model.AuditDecision;
import io.ledgermall.core.model.AuditStatus;
import io.ledgermall.core.model.CategoryStatus;
import io.ledgermall.core.model.GuaranteeServiceStatus;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.ProductOpsModels.BatchSaleItemInput;
import io.ledgermall.core.model.ProductOpsModels.SpecDimension;
import io.ledgermall.core.service.MallProductOpsJson;
import io.ledgermall.core.model.ReviewStatus;
import io.ledgermall.core.model.SaleStatus;
import io.ledgermall.core.model.SpuSortOrder;
import io.ledgermall.core.service.CategoryService;
import io.ledgermall.core.service.GuaranteeCatalogService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.MallCoreJson;
import io.ledgermall.core.service.ProductReviewService;
import io.ledgermall.core.service.ProductService;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

final class MallMemberCatalogHandlers {
    private final CategoryService categoryService;
    private final ProductService productService;
    private final InventoryService inventoryService;
    private final GuaranteeCatalogService guaranteeCatalogService;
    private final ProductReviewService productReviewService;
    private final MallSearchRebuildService searchRebuildService;

    MallMemberCatalogHandlers(CategoryService categoryService,
                              ProductService productService,
                              InventoryService inventoryService,
                              GuaranteeCatalogService guaranteeCatalogService,
                              ProductReviewService productReviewService,
                              MallSearchRebuildService searchRebuildService) {
        this.categoryService = Objects.requireNonNull(categoryService, "categoryService");
        this.productService = Objects.requireNonNull(productService, "productService");
        this.inventoryService = Objects.requireNonNull(inventoryService, "inventoryService");
        this.guaranteeCatalogService = Objects.requireNonNull(guaranteeCatalogService, "guaranteeCatalogService");
        this.productReviewService = Objects.requireNonNull(productReviewService, "productReviewService");
        this.searchRebuildService = searchRebuildService;
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        return Map.ofEntries(
                Map.entry("mallListStoreCategories", this::listStoreCategories),
                Map.entry("mallListStoreSpus", this::listStoreSpus),
                Map.entry("mallSearchStoreSpus", this::searchStoreSpus),
                Map.entry("mallSuggestStoreSpus", this::suggestStoreSpus),
                Map.entry("mallGetStoreSpuDetail", this::getStoreSpuDetail),
                Map.entry("mallAdminListCategories", this::adminListCategories),
                Map.entry("mallAdminCreateCategory", this::adminCreateCategory),
                Map.entry("mallAdminUpdateCategory", this::adminUpdateCategory),
                Map.entry("mallAdminListSpus", this::adminListSpus),
                Map.entry("mallAdminCreateSpu", this::adminCreateSpu),
                Map.entry("mallAdminGetSpu", this::adminGetSpu),
                Map.entry("mallAdminUpdateSpu", this::adminUpdateSpu),
                Map.entry("mallAdminAddSku", this::adminAddSku),
                Map.entry("mallAdminPublishSpu", this::adminPublishSpu),
                Map.entry("mallAdminAuditSpu", this::adminAuditSpu),
                Map.entry("mallAdminChangeSpuSaleStatus", this::adminChangeSpuSaleStatus),
                Map.entry("mallAdminListSpecTemplates", this::adminListSpecTemplates),
                Map.entry("mallAdminCreateSpecTemplate", this::adminCreateSpecTemplate),
                Map.entry("mallAdminUpdateSpecTemplate", this::adminUpdateSpecTemplate),
                Map.entry("mallAdminPreviewSpecMatrix", this::adminPreviewSpecMatrix),
                Map.entry("mallAdminCopySpuDraft", this::adminCopySpuDraft),
                Map.entry("mallAdminBatchChangeSpuSaleStatus", this::adminBatchChangeSpuSaleStatus),
                Map.entry("mallAdminGetInventory", this::adminGetInventory),
                Map.entry("mallAdminAdjustInventory", this::adminAdjustInventory),
                Map.entry("mallAdminListInventoryLogs", this::adminListInventoryLogs),
                Map.entry("mallGetStoreShop", this::getStoreShop),
                Map.entry("mallListStoreShopSpus", this::listStoreShopSpus),
                Map.entry("mallCreateOrderReview", this::createOrderReview),
                Map.entry("mallListMyReviews", this::listMyReviews),
                Map.entry("mallListStoreSpuReviews", this::listStoreSpuReviews),
                Map.entry("mallAdminListReviews", this::adminListReviews),
                Map.entry("mallAdminReplyReview", this::adminReplyReview),
                Map.entry("mallAdminUpdateReviewStatus", this::adminUpdateReviewStatus),
                Map.entry("mallListStoreGuarantees", this::listStoreGuarantees),
                Map.entry("mallAdminListGuarantees", this::adminListGuarantees),
                Map.entry("mallAdminCreateGuarantee", this::adminCreateGuarantee),
                Map.entry("mallAdminUpdateGuarantee", this::adminUpdateGuarantee),
                Map.entry("mallAdminBindSpuGuarantees", this::adminBindSpuGuarantees),
                Map.entry("mallAdminListSearchRebuildJobs", this::adminListSearchRebuildJobs),
                Map.entry("mallAdminTriggerSearchRebuild", this::adminTriggerSearchRebuild),
                Map.entry("mallAdminGetSearchRebuildJob", this::adminGetSearchRebuildJob));
    }

    private Future<JsonObject> listStoreCategories(RoutingContext ctx) {
        return categoryService.listActiveTree(MallHttpSupport.storefrontScope(ctx)).map(MallJson::categoryTree);
    }

    private Future<JsonObject> listStoreSpus(RoutingContext ctx) {
        return productService.listStoreSpus(MallHttpSupport.storefrontScope(ctx), parseStoreSpusQuery(ctx))
                .map(MallJson::spuPage);
    }

    private Future<JsonObject> searchStoreSpus(RoutingContext ctx) {
        return productService.searchStoreSpus(MallHttpSupport.storefrontScope(ctx), parseStoreSpusQuery(ctx))
                .map(MallCatalogJson::storeSearchResponse);
    }

    private Future<JsonObject> suggestStoreSpus(RoutingContext ctx) {
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        String keyword = (String) params.get("keyword");
        int limit = ((Number) params.getOrDefault("limit", 8)).intValue();
        String engine = searchRebuildService == null ? "MYSQL" : searchRebuildService.currentEngine();
        return productService.suggestStoreSpus(MallHttpSupport.storefrontScope(ctx), keyword, limit)
                .map(items -> MallCatalogJson.searchSuggestResponse(items, engine));
    }

    private static ListStoreSpusQuery parseStoreSpusQuery(RoutingContext ctx) {
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long categoryId = MallHttpSupport.parseOptionalId((String) params.get("categoryId"), "categoryId");
        Long merchantId = MallHttpSupport.parseOptionalId((String) params.get("merchantId"), "merchantId");
        String keyword = (String) params.get("keyword");
        Object minRaw = params.get("minPriceCents");
        Object maxRaw = params.get("maxPriceCents");
        Long minPriceCents = minRaw == null ? null : ((Number) minRaw).longValue();
        Long maxPriceCents = maxRaw == null ? null : ((Number) maxRaw).longValue();
        Long guaranteeId = MallHttpSupport.parseOptionalId((String) params.get("guaranteeId"), "guaranteeId");
        List<Long> guaranteeIds = guaranteeId == null ? List.of() : List.of(guaranteeId);
        SpuSortOrder sortOrder = MallHttpSupport.parseEnum(
                (String) params.get("sort"), SpuSortOrder.class, "sort", SpuSortOrder.NEWEST);
        return new ListStoreSpusQuery(
                categoryId, merchantId, keyword, minPriceCents, maxPriceCents, guaranteeIds, sortOrder, page, pageSize);
    }

    private Future<JsonObject> adminListSearchRebuildJobs(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return searchRebuildService.listJobs(MallHttpSupport.adminScope(principal), page, pageSize)
                .map(res -> MallCatalogJson.searchRebuildJobPage(res, searchRebuildService.currentEngine()));
    }

    private Future<JsonObject> adminTriggerSearchRebuild(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        String idempotencyKey = body == null ? null : body.getString("idempotencyKey");
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            idempotencyKey = ctx.request().getHeader("Idempotency-Key");
        }
        return searchRebuildService.triggerRebuild(MallHttpSupport.adminScope(principal), idempotencyKey)
                .map(MallCatalogJson::searchRebuildJob);
    }

    private Future<JsonObject> adminGetSearchRebuildJob(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String jobNo = ctx.pathParam("jobNo");
        return searchRebuildService.getJob(MallHttpSupport.adminScope(principal), jobNo)
                .map(MallCatalogJson::searchRebuildJob);
    }

    private Future<JsonObject> getStoreShop(RoutingContext ctx) {
        long merchantId = MallHttpSupport.parsePositiveId(ctx.pathParam("merchantId"));
        return productService.getStoreShop(MallHttpSupport.storefrontScope(ctx), merchantId)
                .map(MallJson::storeShop);
    }

    private Future<JsonObject> listStoreShopSpus(RoutingContext ctx) {
        long merchantId = MallHttpSupport.parsePositiveId(ctx.pathParam("merchantId"));
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long categoryId = MallHttpSupport.parseOptionalId((String) params.get("categoryId"), "categoryId");
        String keyword = (String) params.get("keyword");
        SpuSortOrder sortOrder = MallHttpSupport.parseEnum(
                (String) params.get("sort"), SpuSortOrder.class, "sort", SpuSortOrder.NEWEST);
        return productService.listStoreSpus(MallHttpSupport.storefrontScope(ctx),
                        new ListStoreSpusQuery(categoryId, merchantId, keyword, sortOrder, page, pageSize))
                .map(MallJson::spuPage);
    }

    private Future<JsonObject> getStoreSpuDetail(RoutingContext ctx) {
        long spuId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        return productService.getStoreSpuDetail(MallHttpSupport.storefrontScope(ctx), spuId)
                .map(MallJson::storeSpuDetail);
    }

    private Future<JsonObject> adminListCategories(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        return categoryService.listAdmin(MallHttpSupport.adminScope(principal)).map(MallJson::categoryList);
    }

    private Future<JsonObject> adminCreateCategory(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        long parentId = MallHttpSupport.parseNonNegativeId(body.getString("parentId"), "parentId");
        int sortOrder = body.getInteger("sortOrder", 0);
        return categoryService.create(MallHttpSupport.adminScope(principal), new CreateCategoryCommand(
                parentId,
                body.getString("categoryCode"),
                body.getString("name"),
                sortOrder)).map(MallJson::category);
    }

    private Future<JsonObject> adminUpdateCategory(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long categoryId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = MallHttpSupport.body(ctx);
        CategoryStatus status = MallHttpSupport.requireEnum(
                body.getString("status"), CategoryStatus.class, "status");
        long version = body.getLong("version");
        int sortOrder = body.getInteger("sortOrder", 0);
        return categoryService.update(MallHttpSupport.adminScope(principal), new UpdateCategoryCommand(
                categoryId,
                body.getString("name"),
                sortOrder,
                status,
                version)).map(MallJson::category);
    }

    private Future<JsonObject> adminListSpus(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = MallHttpSupport.parseOptionalId((String) params.get("merchantId"), "merchantId");
        SaleStatus saleStatus = MallHttpSupport.parseEnum(
                (String) params.get("saleStatus"), SaleStatus.class, "saleStatus", null);
        AuditStatus auditStatus = MallHttpSupport.parseEnum(
                (String) params.get("auditStatus"), AuditStatus.class, "auditStatus", null);
        Long categoryId = MallHttpSupport.parseOptionalId((String) params.get("categoryId"), "categoryId");
        String keyword = (String) params.get("keyword");
        return productService.listAdminSpus(MallHttpSupport.adminScope(principal), new ListAdminSpusQuery(
                merchantId, saleStatus, auditStatus, categoryId, keyword, page, pageSize)).map(MallJson::spuPage);
    }

    private Future<JsonObject> adminCreateSpu(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        Long merchantId = MallHttpSupport.parseOptionalId(body.getString("merchantId"), "merchantId");
        long categoryId = MallHttpSupport.parsePositiveId(body.getString("categoryId"));
        ItemType itemType = MallHttpSupport.parseEnum(
                body.getString("itemType"), ItemType.class, "itemType", ItemType.PHYSICAL);
        Long shippingTemplateId = MallHttpSupport.parseOptionalId(
                body.getString("shippingTemplateId"), "shippingTemplateId");
        JsonObject attrsObj = body.getJsonObject("attributes");
        Map<String, Object> attributes = attrsObj == null ? null : attrsObj.getMap();
        JsonArray skusArray = body.getJsonArray("skus");
        List<CreateSkuSpec> skus = new ArrayList<>(skusArray == null ? 0 : skusArray.size());
        if (skusArray != null) {
            for (int i = 0; i < skusArray.size(); i++) {
                skus.add(MallHttpSupport.parseSkuSpec(skusArray.getJsonObject(i)));
            }
        }
        return productService.createSpu(MallHttpSupport.adminScope(principal), new CreateSpuCommand(
                merchantId,
                body.getString("spuCode"),
                categoryId,
                body.getString("title"),
                body.getString("subtitle"),
                body.getString("mainImageUrl"),
                itemType,
                shippingTemplateId,
                attributes,
                skus,
                MallHttpSupport.parseOptionalIdList(body, "guaranteeIds"))).map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminGetSpu(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long spuId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        return productService.getAdminSpu(MallHttpSupport.adminScope(principal), spuId)
                .map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminUpdateSpu(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long spuId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = MallHttpSupport.body(ctx);
        long categoryId = MallHttpSupport.parsePositiveId(body.getString("categoryId"));
        ItemType itemType = MallHttpSupport.requireEnum(body.getString("itemType"), ItemType.class, "itemType");
        Long shippingTemplateId = MallHttpSupport.parseOptionalId(
                body.getString("shippingTemplateId"), "shippingTemplateId");
        JsonObject attrsObj = body.getJsonObject("attributes");
        Map<String, Object> attributes = attrsObj == null ? null : attrsObj.getMap();
        long version = body.getLong("version");
        return productService.updateSpu(MallHttpSupport.adminScope(principal), new UpdateSpuCommand(
                spuId,
                categoryId,
                body.getString("title"),
                body.getString("subtitle"),
                body.getString("mainImageUrl"),
                itemType,
                shippingTemplateId,
                attributes,
                version,
                MallHttpSupport.parseOptionalIdList(body, "guaranteeIds"))).map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminAddSku(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long spuId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        CreateSkuSpec spec = MallHttpSupport.parseSkuSpec(MallHttpSupport.body(ctx));
        return productService.addSku(MallHttpSupport.adminScope(principal), new AddSkuCommand(spuId, spec))
                .map(MallJson::adminSku);
    }

    private Future<JsonObject> adminPublishSpu(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long spuId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        return productService.publishSpu(MallHttpSupport.adminScope(principal), spuId)
                .map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminAuditSpu(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long spuId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = MallHttpSupport.body(ctx);
        AuditDecision decision = MallHttpSupport.requireEnum(
                body.getString("decision"), AuditDecision.class, "decision");
        boolean autoOnSale = body.getBoolean("autoOnSale", true);
        return productService.auditSpu(MallHttpSupport.adminScope(principal), new AuditSpuCommand(
                spuId,
                decision,
                body.getString("auditRemark"),
                autoOnSale)).map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminChangeSpuSaleStatus(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long spuId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = MallHttpSupport.body(ctx);
        SaleStatus saleStatus = MallHttpSupport.requireEnum(
                body.getString("saleStatus"), SaleStatus.class, "saleStatus");
        return productService.changeSaleStatus(MallHttpSupport.adminScope(principal), spuId, saleStatus)
                .map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminListSpecTemplates(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        return productService.listSpecTemplates(MallHttpSupport.adminScope(principal))
                .map(MallProductOpsJson::specTemplateList);
    }

    private Future<JsonObject> adminCreateSpecTemplate(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        return productService.createSpecTemplate(MallHttpSupport.adminScope(principal),
                        body.getString("name"), parseDimensions(body.getJsonArray("dimensions")))
                .map(MallProductOpsJson::specTemplateView);
    }

    private Future<JsonObject> adminUpdateSpecTemplate(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long id = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = MallHttpSupport.body(ctx);
        return productService.updateSpecTemplate(MallHttpSupport.adminScope(principal), id,
                        body.getString("name"), parseDimensions(body.getJsonArray("dimensions")))
                .map(MallProductOpsJson::specTemplateView);
    }

    private Future<JsonObject> adminPreviewSpecMatrix(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        Long templateId = MallHttpSupport.parseOptionalId(body.getString("templateId"), "templateId");
        List<SpecDimension> dims = body.getJsonArray("dimensions") == null
                ? null : parseDimensions(body.getJsonArray("dimensions"));
        return productService.previewSpecMatrix(MallHttpSupport.adminScope(principal), templateId, dims)
                .map(MallProductOpsJson::specMatrixPreview);
    }

    private Future<JsonObject> adminCopySpuDraft(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long spuId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = MallHttpSupport.body(ctx);
        return productService.copySpuDraft(MallHttpSupport.adminScope(principal), spuId,
                        body == null ? null : body.getString("spuCode"),
                        body == null ? null : body.getString("title"))
                .map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminBatchChangeSpuSaleStatus(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        SaleStatus target = MallHttpSupport.requireEnum(body.getString("saleStatus"), SaleStatus.class, "saleStatus");
        return productService.batchChangeSaleStatus(MallHttpSupport.adminScope(principal),
                        parseBatchItems(body.getJsonArray("items")), target)
                .map(MallProductOpsJson::batchSaleResult);
    }

    private static List<SpecDimension> parseDimensions(JsonArray array) {
        if (array == null) {
            throw io.adminplatform.api.ApiException.invalid("dimensions", "dimensions is required");
        }
        List<SpecDimension> out = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JsonObject obj = array.getJsonObject(i);
            if (obj == null) {
                throw io.adminplatform.api.ApiException.invalid("dimensions", "dimension must not be null");
            }
            JsonArray valuesArr = obj.getJsonArray("values");
            var values = new ArrayList<String>();
            if (valuesArr != null) {
                for (int j = 0; j < valuesArr.size(); j++) {
                    values.add(valuesArr.getString(j));
                }
            }
            out.add(new SpecDimension(obj.getString("name"), values));
        }
        return out;
    }

    private static List<BatchSaleItemInput> parseBatchItems(JsonArray array) {
        if (array == null) {
            throw io.adminplatform.api.ApiException.invalid("items", "items is required");
        }
        List<BatchSaleItemInput> out = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JsonObject obj = array.getJsonObject(i);
            if (obj == null) {
                throw io.adminplatform.api.ApiException.invalid("items", "items item must not be null");
            }
            long spuId = MallHttpSupport.parsePositiveIdFromField(obj.getString("spuId"), "items.spuId");
            Long expected = obj.getValue("expectedVersion") == null ? null : obj.getLong("expectedVersion");
            out.add(new BatchSaleItemInput(spuId, expected));
        }
        return out;
    }

    private Future<JsonObject> adminGetInventory(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long skuId = MallHttpSupport.parsePositiveId(ctx.pathParam("skuId"));
        return inventoryService.getBySkuId(MallHttpSupport.adminScope(principal), skuId).map(MallJson::inventory);
    }

    private Future<JsonObject> adminAdjustInventory(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long skuId = MallHttpSupport.parsePositiveId(ctx.pathParam("skuId"));
        JsonObject body = MallHttpSupport.body(ctx);
        long deltaQty = body.getLong("deltaQty");
        return inventoryService.adjustAvailable(MallHttpSupport.adminScope(principal), new AdjustInventoryCommand(
                skuId,
                deltaQty,
                body.getString("idempotencyKey"),
                body.getString("bizNo"),
                body.getString("remark"))).map(MallJson::adjustInventoryResult);
    }

    private Future<JsonObject> adminListInventoryLogs(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long skuId = MallHttpSupport.parsePositiveId(ctx.pathParam("skuId"));
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return inventoryService.listLogs(MallHttpSupport.adminScope(principal), skuId, page, pageSize)
                .map(MallJson::inventoryLogPage);
    }

    private Future<JsonObject> createOrderReview(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        JsonObject body = MallHttpSupport.body(ctx);
        long orderItemId = MallHttpSupport.parsePositiveIdFromField(body.getString("orderItemId"), "orderItemId");
        int rating = body.getInteger("rating");
        JsonArray imagesArr = body.getJsonArray("images");
        List<String> images = new ArrayList<>(imagesArr == null ? 0 : imagesArr.size());
        if (imagesArr != null) {
            for (int i = 0; i < imagesArr.size(); i++) {
                images.add(imagesArr.getString(i));
            }
        }
        boolean anonymous = Boolean.TRUE.equals(body.getBoolean("isAnonymous"));
        return productReviewService.createOrderReview(MallHttpSupport.memberScope(principal), principal.id(),
                        new CreateReviewCommand(orderNo, orderItemId, rating,
                                body.getString("content"), images, anonymous))
                .map(MallCoreJson::productReview);
    }

    private Future<JsonObject> listMyReviews(RoutingContext ctx) {
        MallPrincipal principal = MallHttpSupport.requireMallPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        String orderNo = (String) params.get("orderNo");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return productReviewService.listMemberReviews(
                        MallHttpSupport.memberScope(principal), principal.id(), orderNo, page, pageSize)
                .map(MallCoreJson::productReviewPage);
    }

    private Future<JsonObject> listStoreSpuReviews(RoutingContext ctx) {
        long spuId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        Integer rating = params.get("rating") == null ? null : ((Number) params.get("rating")).intValue();
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return productReviewService.listStoreSpuReviews(
                        MallHttpSupport.storefrontScope(ctx), spuId, rating, page, pageSize)
                .map(MallCoreJson::storeReviewPage);
    }

    private Future<JsonObject> adminListReviews(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        Long spuId = parseOptionalIdValue(params.get("spuId"), "spuId", true);
        Long merchantId = parseOptionalIdValue(params.get("merchantId"), "merchantId", true);
        Object statusRaw = params.get("status");
        ReviewStatus status = MallHttpSupport.parseEnum(
                statusRaw == null ? null : String.valueOf(statusRaw), ReviewStatus.class, "status", null);
        Integer rating = params.get("rating") == null ? null : ((Number) params.get("rating")).intValue();
        Boolean replied = parseOptionalBooleanValue(params.get("replied"), "replied");
        java.time.Instant from = parseOptionalQueryInstantValue(params.get("from"), "from");
        java.time.Instant to = parseOptionalQueryInstantValue(params.get("to"), "to");
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return productReviewService.listAdminReviews(
                        MallHttpSupport.adminScope(principal), spuId, merchantId, status,
                        rating, replied, from, to, page, pageSize)
                .map(MallCoreJson::productReviewPage);
    }

    private static Long parseOptionalIdValue(Object raw, String field, boolean allowZero) {
        if (raw == null) return null;
        if (raw instanceof Number n) return n.longValue();
        String s = String.valueOf(raw).strip();
        return allowZero ? MallHttpSupport.parseOptionalId(s, field)
                : Long.parseLong(MallHttpSupport.parsePositiveIdFromField(s, field) + "");
    }

    private static Boolean parseOptionalBooleanValue(Object raw, String field) {
        if (raw == null) return null;
        if (raw instanceof Boolean b) return b;
        String text = String.valueOf(raw).strip();
        if (text.isEmpty()) return null;
        if ("true".equalsIgnoreCase(text)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(text)) return Boolean.FALSE;
        throw io.adminplatform.api.ApiException.invalid(field, "Invalid boolean for " + field + ": " + raw);
    }

    private static java.time.Instant parseOptionalQueryInstantValue(Object raw, String field) {
        if (raw == null) return null;
        if (raw instanceof java.time.Instant inst) return inst;
        String text = String.valueOf(raw).strip();
        if (text.isEmpty()) return null;
        try {
            return java.time.Instant.parse(text);
        } catch (RuntimeException bad) {
            throw io.adminplatform.api.ApiException.invalid(field, "Invalid UTC timestamp for " + field + ": " + raw);
        }
    }

    private Future<JsonObject> adminReplyReview(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String reviewNo = ctx.pathParam("reviewNo");
        String reply = MallHttpSupport.body(ctx).getString("reply");
        return productReviewService.replyReview(MallHttpSupport.adminScope(principal), reviewNo, reply)
                .map(MallCoreJson::productReview);
    }

    private Future<JsonObject> adminUpdateReviewStatus(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        String reviewNo = ctx.pathParam("reviewNo");
        ReviewStatus status = MallHttpSupport.requireEnum(
                MallHttpSupport.body(ctx).getString("status"), ReviewStatus.class, "status");
        return productReviewService.updateReviewStatus(MallHttpSupport.adminScope(principal), reviewNo, status)
                .map(MallCoreJson::productReview);
    }

    private Future<JsonObject> listStoreGuarantees(RoutingContext ctx) {
        return guaranteeCatalogService.listStoreGuarantees(MallHttpSupport.storefrontScope(ctx))
                .map(MallCoreJson::guaranteeListResponse);
    }

    private Future<JsonObject> adminListGuarantees(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        Map<String, Object> params = MallHttpSupport.parameters(ctx);
        GuaranteeServiceStatus status = MallHttpSupport.parseEnum(
                (String) params.get("status"), GuaranteeServiceStatus.class, "status", null);
        return guaranteeCatalogService.listAdminGuarantees(MallHttpSupport.adminScope(principal), status)
                .map(MallCoreJson::guaranteeListResponse);
    }

    private Future<JsonObject> adminCreateGuarantee(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        JsonObject body = MallHttpSupport.body(ctx);
        int sortOrder = body.getInteger("sortOrder", 0);
        return guaranteeCatalogService.createGuarantee(MallHttpSupport.adminScope(principal),
                        new CreateGuaranteeCommand(
                                body.getString("serviceCode"),
                                body.getString("name"),
                                body.getString("description"),
                                body.getString("icon"),
                                sortOrder))
                .map(MallCoreJson::guaranteeService);
    }

    private Future<JsonObject> adminUpdateGuarantee(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long id = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        JsonObject body = MallHttpSupport.body(ctx);
        GuaranteeServiceStatus status = MallHttpSupport.requireEnum(
                body.getString("status"), GuaranteeServiceStatus.class, "status");
        int sortOrder = body.getInteger("sortOrder", 0);
        long version = body.getLong("version");
        return guaranteeCatalogService.updateGuarantee(MallHttpSupport.adminScope(principal),
                        new UpdateGuaranteeCommand(
                                id,
                                body.getString("name"),
                                body.getString("description"),
                                body.getString("icon"),
                                sortOrder,
                                status,
                                version))
                .map(MallCoreJson::guaranteeService);
    }

    private Future<JsonObject> adminBindSpuGuarantees(RoutingContext ctx) {
        AuthPrincipal principal = MallHttpSupport.requireAdminPrincipal(ctx);
        long spuId = MallHttpSupport.parsePositiveId(ctx.pathParam("id"));
        List<Long> guaranteeIds = MallHttpSupport.parseRequiredIdList(MallHttpSupport.body(ctx), "guaranteeIds");
        return guaranteeCatalogService.bindSpuGuarantees(MallHttpSupport.adminScope(principal), spuId, guaranteeIds)
                .map(MallJson::adminSpuDetail);
    }
}
