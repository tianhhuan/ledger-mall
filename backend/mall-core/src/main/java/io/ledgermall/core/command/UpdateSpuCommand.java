package io.ledgermall.core.command;

import io.ledgermall.core.model.ItemType;
import java.util.Collections;
import java.util.LinkedHashMap;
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
        long version) {
    public UpdateSpuCommand {
        attributes = attributes == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
    }
}
