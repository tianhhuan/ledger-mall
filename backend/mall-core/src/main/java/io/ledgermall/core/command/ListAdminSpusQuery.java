package io.ledgermall.core.command;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.AuditStatus;
import io.ledgermall.core.model.SaleStatus;

public record ListAdminSpusQuery(
        Long merchantId,
        SaleStatus saleStatus,
        AuditStatus auditStatus,
        Long categoryId,
        String keyword,
        int page,
        int pageSize) {
    public ListAdminSpusQuery {
        if (page < 1) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "page", "page must be >= 1");
        if (pageSize < 1 || pageSize > 100) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "pageSize", "pageSize must be between 1 and 100");
        }
    }
}
