package io.ledgermall.core.command;

import io.ledgermall.core.model.ItemType;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record UpdateSpuCommand(
        long spuId,
        long categoryId,
        String title,
        String subtitle,
        String mainImageUrl,
        ItemType itemType,
        Long shippingTemplateId,
        Map<String, Object> attributes,
        long version,
        List<Long> guaranteeIds) {
    public UpdateSpuCommand {
        attributes = attributes == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
        guaranteeIds = guaranteeIds == null ? null : List.copyOf(guaranteeIds);
    }

    public UpdateSpuCommand(
            long spuId,
            long categoryId,
            String title,
            String subtitle,
            String mainImageUrl,
            ItemType itemType,
            Long shippingTemplateId,
            Map<String, Object> attributes,
            long version) {
        this(spuId, categoryId, title, subtitle, mainImageUrl, itemType, shippingTemplateId,
                attributes, version, null);
    }
}
