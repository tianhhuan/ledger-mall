package io.ledgermall.core.command;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.SpuSortOrder;

public record ListStoreSpusQuery(
        Long categoryId,
        Long merchantId,
        String keyword,
        SpuSortOrder sortOrder,
        int page,
        int pageSize) {
    public ListStoreSpusQuery {
        if (page < 1) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "page", "page must be >= 1");
        if (pageSize < 1 || pageSize > 100) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "pageSize", "pageSize must be between 1 and 100");
        }
        sortOrder = sortOrder == null ? SpuSortOrder.NEWEST : sortOrder;
    }

    public ListStoreSpusQuery(Long categoryId, String keyword, int page, int pageSize) {
        this(categoryId, null, keyword, SpuSortOrder.NEWEST, page, pageSize);
    }
}
