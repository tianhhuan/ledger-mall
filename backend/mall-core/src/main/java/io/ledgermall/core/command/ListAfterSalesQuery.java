package io.ledgermall.core.command;

import io.ledgermall.core.model.AfterSaleStatus;

public record ListAfterSalesQuery(AfterSaleStatus status, Long merchantId, String orderNo,
                                  String afterSaleNo, int page, int pageSize) {}
