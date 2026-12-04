package io.ledgermall.core.command;

import io.ledgermall.core.model.OrderStatus;

/**
 * Paginated order query for member or admin views.
 */
public record ListOrdersQuery(OrderStatus status, Long merchantId, String orderNo, String payOrderNo,
                              int page, int pageSize) {}
