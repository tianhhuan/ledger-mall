package io.ledgermall.core.command;

import io.ledgermall.core.model.ItemType;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record CreateSpuCommand(
        Long merchantId,
        String spuCode,
        long categoryId,
        String title,
        String subtitle,
        String mainImageUrl,
        ItemType itemType,
        Long shippingTemplateId,
        Map<String, Object> attributes,
        List<CreateSkuSpec> skus,
        List<Long> guaranteeIds) {
    public CreateSpuCommand {
        attributes = attributes == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
        skus = skus == null ? List.of() : List.copyOf(skus);
        guaranteeIds = guaranteeIds == null ? null : List.copyOf(guaranteeIds);
    }

    public CreateSpuCommand(
            Long merchantId,
            String spuCode,
            long categoryId,
            String title,
            String subtitle,
            String mainImageUrl,
            ItemType itemType,
            Long shippingTemplateId,
            Map<String, Object> attributes,
            List<CreateSkuSpec> skus) {
        this(merchantId, spuCode, categoryId, title, subtitle, mainImageUrl, itemType,
                shippingTemplateId, attributes, skus, null);
    }
}
