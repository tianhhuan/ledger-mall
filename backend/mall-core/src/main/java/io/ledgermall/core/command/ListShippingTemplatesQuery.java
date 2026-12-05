package io.ledgermall.core.command;

import io.ledgermall.core.model.ShippingTemplateStatus;

public record ListShippingTemplatesQuery(Long merchantId, ShippingTemplateStatus status, int page, int pageSize) {}
