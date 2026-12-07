package io.ledgermall.extension;

import io.ledgermall.core.model.AdjustInventoryResult;
import io.ledgermall.core.model.Category;
import io.ledgermall.core.model.CategoryTreeNode;
import io.ledgermall.core.model.ExpressCarrier;
import io.ledgermall.core.model.Inventory;
import io.ledgermall.core.model.InventoryLog;
import io.ledgermall.core.model.MediaAsset;
import io.ledgermall.core.model.Member;
import io.ledgermall.core.model.MemberAddress;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ProductSearchModels.FacetItem;
import io.ledgermall.core.model.ProductSearchModels.ProductSearchResult;
import io.ledgermall.core.model.ProductSearchModels.ProductSuggestion;
import io.ledgermall.core.model.ProductSearchModels.SearchFacets;
import io.ledgermall.core.model.ProductSearchModels.SearchRebuildJob;
import io.ledgermall.core.model.RegionNode;
import io.ledgermall.core.model.Sku;
import io.ledgermall.core.model.SkuWithStock;
import io.ledgermall.core.model.Spu;
import io.ledgermall.core.model.SpuDetail;
import io.ledgermall.core.model.StoreShop;
import io.ledgermall.core.service.MallCoreJson;
import io.ledgermall.core.service.MemberAddressService;
import io.ledgermall.core.service.RegionService.RegionTreeResult;
import io.ledgermall.core.spi.ObjectStoragePort.PresignedUpload;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.util.List;

final class MallCatalogJson {
    private MallCatalogJson() {}

    static JsonObject member(Member member) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(member.id()))
                .put("tenantId", member.tenantId())
                .put("memberNo", member.memberNo())
                .put("mobile", member.mobile())
                .put("nickname", member.nickname())
                .put("status", member.status().name())
                .put("registerChannel", member.registerChannel().name())
                .put("tokenVersion", member.tokenVersion())
                .put("version", member.version())
                .put("createdAt", MallJson.utc(member.createdAt()))
                .put("updatedAt", MallJson.utc(member.updatedAt()));
        if (member.avatarUrl() != null) {
            json.put("avatarUrl", member.avatarUrl());
        }
        if (member.ledgerAccountNo() != null) {
            json.put("ledgerAccountNo", member.ledgerAccountNo());
        }
        if (member.lastLoginAt() != null) {
            json.put("lastLoginAt", MallJson.utc(member.lastLoginAt()));
        }
        return json;
    }

    static JsonObject memberPage(PageResult<Member> page) {
        return MallJson.page(page, MallCatalogJson::member);
    }

    static JsonObject category(Category category) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(category.id()))
                .put("tenantId", category.tenantId())
                .put("parentId", Long.toUnsignedString(category.parentId()))
                .put("categoryCode", category.categoryCode())
                .put("name", category.name())
                .put("level", category.level())
                .put("path", category.path())
                .put("sortOrder", category.sortOrder())
                .put("status", category.status().name())
                .put("version", category.version())
                .put("createdAt", MallJson.utc(category.createdAt()))
                .put("updatedAt", MallJson.utc(category.updatedAt()));
    }

    static JsonObject categoryList(List<Category> categories) {
        var items = new JsonArray();
        for (Category category : categories) {
            items.add(category(category));
        }
        return new JsonObject().put("items", items);
    }

    static JsonObject categoryTree(List<CategoryTreeNode> roots) {
        var items = new JsonArray();
        for (CategoryTreeNode root : roots) {
            items.add(categoryTreeNode(root));
        }
        return new JsonObject().put("items", items);
    }

    private static JsonObject categoryTreeNode(CategoryTreeNode node) {
        Category c = node.category();
        var children = new JsonArray();
        for (CategoryTreeNode child : node.children()) {
            children.add(categoryTreeNode(child));
        }
        return new JsonObject()
                .put("id", Long.toUnsignedString(c.id()))
                .put("parentId", Long.toUnsignedString(c.parentId()))
                .put("categoryCode", c.categoryCode())
                .put("name", c.name())
                .put("level", c.level())
                .put("path", c.path())
                .put("sortOrder", c.sortOrder())
                .put("children", children);
    }

    static JsonObject spu(Spu spu) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(spu.id()))
                .put("tenantId", spu.tenantId())
                .put("merchantId", Long.toUnsignedString(spu.merchantId()))
                .put("spuCode", spu.spuCode())
                .put("categoryId", Long.toUnsignedString(spu.categoryId()))
                .put("title", spu.title())
                .put("itemType", spu.itemType().name())
                .put("saleStatus", spu.saleStatus().name())
                .put("auditStatus", spu.auditStatus().name())
                .put("minPriceCents", spu.minPriceCents())
                .put("maxPriceCents", spu.maxPriceCents())
                .put("version", spu.version())
                .put("createdAt", MallJson.utc(spu.createdAt()))
                .put("updatedAt", MallJson.utc(spu.updatedAt()));
        if (spu.subtitle() != null) {
            json.put("subtitle", spu.subtitle());
        }
        if (spu.mainImageUrl() != null) {
            json.put("mainImageUrl", spu.mainImageUrl());
        }
        if (spu.auditRemark() != null) {
            json.put("auditRemark", spu.auditRemark());
        }
        if (spu.auditedBy() != null) {
            json.put("auditedBy", spu.auditedBy());
        }
        if (spu.auditedAt() != null) {
            json.put("auditedAt", MallJson.utc(spu.auditedAt()));
        }
        if (spu.shippingTemplateId() != null) {
            json.put("shippingTemplateId", Long.toUnsignedString(spu.shippingTemplateId()));
        }
        if (spu.attributes() != null) {
            json.put("attributes", new JsonObject(spu.attributes()));
        }
        json.put("guarantees", MallCoreJson.guaranteeList(spu.guarantees()));
        return json;
    }

    static JsonObject spuPage(PageResult<Spu> page) {
        return MallJson.page(page, MallCatalogJson::spu);
    }

    static JsonObject storeSearchResponse(ProductSearchResult result) {
        SearchFacets facets = result.facets();
        return MallJson.page(result.page(), MallCatalogJson::spu)
                .put("engine", result.engine())
                .put("facets", new JsonObject()
                        .put("categories", facetList(facets.categories()))
                        .put("merchants", facetList(facets.merchants()))
                        .put("guarantees", facetList(facets.guarantees())));
    }

    private static JsonArray facetList(List<FacetItem> items) {
        var arr = new JsonArray();
        for (FacetItem item : items) {
            arr.add(new JsonObject()
                    .put("id", Long.toUnsignedString(item.id()))
                    .put("name", item.name())
                    .put("count", item.count()));
        }
        return arr;
    }

    static JsonObject searchSuggestResponse(List<ProductSuggestion> items, String engine) {
        var arr = new JsonArray();
        for (ProductSuggestion item : items) {
            arr.add(new JsonObject()
                    .put("spuId", Long.toUnsignedString(item.spuId()))
                    .put("title", item.title())
                    .put("minPriceCents", item.minPriceCents())
                    .put("mainImageUrl", item.mainImageUrl()));
        }
        return new JsonObject()
                .put("items", arr)
                .put("engine", engine);
    }

    static JsonObject searchRebuildJob(SearchRebuildJob job) {
        var json = new JsonObject()
                .put("jobNo", job.jobNo())
                .put("tenantId", job.tenantId())
                .put("idempotencyKey", job.idempotencyKey())
                .put("engine", job.engine())
                .put("status", job.status())
                .put("totalCount", job.totalCount())
                .put("processedCount", job.processedCount())
                .put("syncedCount", job.syncedCount())
                .put("deletedCount", job.deletedCount())
                .put("failedCount", job.failedCount())
                .put("lastError", job.lastError())
                .put("createdAt", MallJson.utc(job.createdAt()))
                .put("updatedAt", MallJson.utc(job.updatedAt()));
        if (job.startedAt() != null) {
            json.put("startedAt", MallJson.utc(job.startedAt()));
        } else {
            json.putNull("startedAt");
        }
        if (job.finishedAt() != null) {
            json.put("finishedAt", MallJson.utc(job.finishedAt()));
        } else {
            json.putNull("finishedAt");
        }
        return json;
    }

    static JsonObject searchRebuildJobPage(PageResult<SearchRebuildJob> page, String engine) {
        return MallJson.page(page, MallCatalogJson::searchRebuildJob)
                .put("engine", engine);
    }

    static JsonObject adminSku(SkuWithStock item) {
        Sku sku = item.sku();
        return new JsonObject()
                .put("id", Long.toUnsignedString(sku.id()))
                .put("tenantId", sku.tenantId())
                .put("merchantId", Long.toUnsignedString(sku.merchantId()))
                .put("spuId", Long.toUnsignedString(sku.spuId()))
                .put("skuCode", sku.skuCode())
                .put("skuName", sku.skuName())
                .put("spec", new JsonObject(sku.spec()))
                .put("specHash", sku.specHash())
                .put("salePriceCents", sku.salePriceCents())
                .put("marketPriceCents", sku.marketPriceCents())
                .put("costPriceCents", sku.costPriceCents())
                .put("weightGrams", sku.weightGrams())
                .put("warehouseCode", sku.warehouseCode())
                .put("status", sku.status().name())
                .put("availableQty", item.availableQty())
                .put("reservedQty", item.reservedQty())
                .put("soldQty", item.soldQty())
                .put("version", sku.version())
                .put("createdAt", MallJson.utc(sku.createdAt()))
                .put("updatedAt", MallJson.utc(sku.updatedAt()));
    }

    static JsonObject storeSku(SkuWithStock item) {
        Sku sku = item.sku();
        return new JsonObject()
                .put("id", Long.toUnsignedString(sku.id()))
                .put("spuId", Long.toUnsignedString(sku.spuId()))
                .put("skuCode", sku.skuCode())
                .put("skuName", sku.skuName())
                .put("spec", new JsonObject(sku.spec()))
                .put("salePriceCents", sku.salePriceCents())
                .put("marketPriceCents", sku.marketPriceCents())
                .put("weightGrams", sku.weightGrams())
                .put("status", sku.status().name())
                .put("availableQty", item.availableQty());
    }

    static JsonObject adminSpuDetail(SpuDetail detail) {
        var skus = new JsonArray();
        for (SkuWithStock sku : detail.skus()) {
            skus.add(adminSku(sku));
        }
        return new JsonObject()
                .put("spu", spu(detail.spu()))
                .put("skus", skus);
    }

    static JsonObject storeSpuDetail(SpuDetail detail) {
        var skus = new JsonArray();
        for (SkuWithStock sku : detail.skus()) {
            skus.add(storeSku(sku));
        }
        return new JsonObject()
                .put("spu", spu(detail.spu()))
                .put("skus", skus);
    }

    static JsonObject inventory(Inventory inv) {
        return new JsonObject()
                .put("skuId", Long.toUnsignedString(inv.skuId()))
                .put("tenantId", inv.tenantId())
                .put("merchantId", Long.toUnsignedString(inv.merchantId()))
                .put("warehouseCode", inv.warehouseCode())
                .put("availableQty", inv.availableQty())
                .put("reservedQty", inv.reservedQty())
                .put("soldQty", inv.soldQty())
                .put("version", inv.version())
                .put("updatedAt", MallJson.utc(inv.updatedAt()));
    }

    static JsonObject adjustInventoryResult(AdjustInventoryResult result) {
        return new JsonObject()
                .put("inventory", inventory(result.inventory()))
                .put("idempotentReplay", result.idempotentReplay());
    }

    static JsonObject inventoryLog(InventoryLog log) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(log.id()))
                .put("tenantId", log.tenantId())
                .put("merchantId", Long.toUnsignedString(log.merchantId()))
                .put("skuId", Long.toUnsignedString(log.skuId()))
                .put("changeType", log.changeType().name())
                .put("idempotencyKey", log.idempotencyKey())
                .put("deltaAvailable", log.deltaAvailable())
                .put("deltaReserved", log.deltaReserved())
                .put("createdAt", MallJson.utc(log.createdAt()));
        if (log.bizNo() != null) {
            json.put("bizNo", log.bizNo());
        }
        if (log.operatorId() != null) {
            json.put("operatorId", Long.toUnsignedString(log.operatorId()));
        }
        if (log.remark() != null) {
            json.put("remark", log.remark());
        }
        return json;
    }

    static JsonObject inventoryLogPage(PageResult<InventoryLog> page) {
        return MallJson.page(page, MallCatalogJson::inventoryLog);
    }

    static JsonObject presignedUpload(PresignedUpload upload) {
        return MallCoreJson.presignedUpload(upload);
    }

    static JsonObject mediaAsset(MediaAsset asset) {
        return MallCoreJson.mediaAsset(asset);
    }

    static JsonObject regionTree(RegionTreeResult tree) {
        var items = new JsonArray();
        for (RegionNode node : tree.items()) {
            items.add(regionNode(node));
        }
        return new JsonObject()
                .put("items", items)
                .put("totalNodes", tree.totalNodes());
    }

    private static JsonObject regionNode(RegionNode node) {
        var children = new JsonArray();
        for (RegionNode child : node.children()) {
            children.add(regionNode(child));
        }
        return new JsonObject()
                .put("id", Long.toUnsignedString(node.id()))
                .put("parentId", node.parentId() == 0L ? "0" : Long.toUnsignedString(node.parentId()))
                .put("level", node.level())
                .put("areaCode", node.areaCode())
                .put("name", node.name())
                .put("children", children);
    }

    static JsonObject expressCarriers(List<ExpressCarrier> carriers) {
        var items = new JsonArray();
        for (ExpressCarrier c : carriers) {
            items.add(new JsonObject()
                    .put("id", Long.toUnsignedString(c.id()))
                    .put("code", c.code())
                    .put("name", c.name())
                    .put("requiresPhoneTail4", c.requiresPhoneTail4())
                    .put("isShow", c.isShow())
                    .put("enabled", c.enabled()));
        }
        return new JsonObject().put("items", items);
    }

    static JsonObject memberAddress(MemberAddress addr) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(addr.id()))
                .put("memberId", Long.toUnsignedString(addr.memberId()))
                .put("receiverName", addr.receiverName())
                .put("receiverMobile", addr.receiverMobile())
                .put("provinceId", Long.toUnsignedString(addr.provinceId()))
                .put("provinceName", addr.provinceName())
                .put("provinceCode", addr.provinceCode())
                .put("cityId", Long.toUnsignedString(addr.cityId()))
                .put("cityName", addr.cityName())
                .put("cityCode", addr.cityCode())
                .put("districtId", Long.toUnsignedString(addr.districtId()))
                .put("districtName", addr.districtName())
                .put("districtCode", addr.districtCode())
                .put("detailAddress", addr.detailAddress())
                .put("fullAddress", addr.fullAddress())
                .put("isDefault", addr.isDefault())
                .put("version", addr.version())
                .put("createdAt", MallJson.utc(addr.createdAt()))
                .put("updatedAt", MallJson.utc(addr.updatedAt()));
        if (addr.postalCode() != null) {
            json.put("postalCode", addr.postalCode());
        }
        return json;
    }

    static JsonObject memberAddressList(List<MemberAddress> addresses) {
        var items = new JsonArray();
        for (MemberAddress addr : addresses) {
            items.add(memberAddress(addr));
        }
        return new JsonObject()
                .put("items", items)
                .put("maxLimit", MemberAddressService.MAX_ADDRESSES_PER_MEMBER);
    }

    static JsonObject storeShop(StoreShop shop) {
        var json = new JsonObject()
                .put("merchantId", Long.toUnsignedString(shop.merchantId()))
                .put("merchantCode", shop.merchantCode())
                .put("merchantName", shop.merchantName())
                .put("merchantType", shop.merchantType())
                .put("status", shop.status())
                .put("onSaleSpuCount", shop.onSaleSpuCount())
                .put("totalSoldQty", shop.totalSoldQty());
        if (shop.logoUrl() != null) {
            json.put("logoUrl", shop.logoUrl());
        }
        if (shop.bannerUrl() != null) {
            json.put("bannerUrl", shop.bannerUrl());
        }
        if (shop.shopDescription() != null) {
            json.put("shopDescription", shop.shopDescription());
        }
        return json;
    }

    static JsonObject favoriteStatus(long spuId, boolean favorited) {
        return new JsonObject()
                .put("spuId", Long.toUnsignedString(spuId))
                .put("favorited", favorited);
    }
}
