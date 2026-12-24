package io.ledgermall.core.service;

import io.ledgermall.core.model.ProductOpsModels.BatchSaleItemResult;
import io.ledgermall.core.model.ProductOpsModels.BatchSaleResult;
import io.ledgermall.core.model.ProductOpsModels.SpecDimension;
import io.ledgermall.core.model.ProductOpsModels.SpecMatrixItem;
import io.ledgermall.core.model.ProductOpsModels.SpecMatrixPreview;
import io.ledgermall.core.model.ProductOpsModels.SpecTemplate;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;

public final class MallProductOpsJson {
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);

    private MallProductOpsJson() {}

    static JsonObject dimension(SpecDimension d) {
        return new JsonObject().put("name", d.name()).put("values", new JsonArray(d.values()));
    }

    static JsonObject specTemplate(SpecTemplate t) {
        var dims = new JsonArray();
        for (SpecDimension d : t.dimensions()) dims.add(dimension(d));
        return new JsonObject()
                .put("id", Long.toUnsignedString(t.id()))
                .put("tenantId", t.tenantId())
                .put("merchantId", Long.toUnsignedString(t.merchantId()))
                .put("name", t.name())
                .put("dimensions", dims)
                .put("version", t.version())
                .put("createdBy", t.createdBy() == null ? null : Long.toUnsignedString(t.createdBy()))
                .put("createdAt", UTC_MILLIS.format(t.createdAt().truncatedTo(ChronoUnit.MILLIS)))
                .put("updatedAt", UTC_MILLIS.format(t.updatedAt().truncatedTo(ChronoUnit.MILLIS)));
    }

    public static JsonObject specTemplateList(List<SpecTemplate> templates) {
        var items = new JsonArray();
        for (SpecTemplate t : templates) items.add(specTemplate(t));
        return new JsonObject().put("items", items);
    }

    public static JsonObject specTemplateView(SpecTemplate t) {
        return specTemplate(t);
    }

    public static JsonObject specMatrixPreview(SpecMatrixPreview preview) {
        var dims = new JsonArray();
        for (SpecDimension d : preview.dimensions()) dims.add(dimension(d));
        var items = new JsonArray();
        for (SpecMatrixItem item : preview.items()) {
            items.add(new JsonObject()
                    .put("spec", new JsonObject(item.spec()))
                    .put("specKey", item.specKey()));
        }
        return new JsonObject()
                .put("dimensions", dims)
                .put("items", items)
                .put("combinationCount", preview.items().size());
    }

    public static JsonObject batchSaleResult(BatchSaleResult result) {
        var items = new JsonArray();
        for (BatchSaleItemResult r : result.items()) {
            items.add(new JsonObject()
                    .put("spuId", Long.toUnsignedString(r.spuId()))
                    .put("success", r.success())
                    .put("errorCode", r.errorCode())
                    .put("errorMessage", r.errorMessage())
                    .put("currentVersion", r.currentVersion()));
        }
        return new JsonObject()
                .put("items", items)
                .put("successCount", result.successCount())
                .put("failedCount", result.failedCount());
    }
}
