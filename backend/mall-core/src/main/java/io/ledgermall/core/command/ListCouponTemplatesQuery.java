package io.ledgermall.core.command;

import io.ledgermall.core.model.CouponTemplateStatus;

/**
 * Admin query for coupon templates.
 */
public record ListCouponTemplatesQuery(Long merchantId, CouponTemplateStatus status, int page, int pageSize) {}
