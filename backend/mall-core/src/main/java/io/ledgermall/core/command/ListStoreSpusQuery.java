package io.ledgermall.core.command;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.SpuSortOrder;
import java.util.List;

public record ListStoreSpusQuery(
        Long categoryId,
        Long merchantId,
        String keyword,
        Long minPriceCents,
        Long maxPriceCents,
        List<Long> guaranteeIds,
        SpuSortOrder sortOrder,
        int page,
        int pageSize) {
    public ListStoreSpusQuery {
        if (page < 1) throw new MallException(MallErrorCode.INVALID_ARGUMENT, "page", "page must be >= 1");
        if (pageSize < 1 || pageSize > 100) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "pageSize", "pageSize must be between 1 and 100");
        }
        if (minPriceCents != null && minPriceCents < 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "minPriceCents", "minPriceCents must be >= 0");
        }
        if (maxPriceCents != null && maxPriceCents < 0) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "maxPriceCents", "maxPriceCents must be >= 0");
        }
        if (minPriceCents != null && maxPriceCents != null && maxPriceCents < minPriceCents) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "maxPriceCents",
                    "maxPriceCents must be >= minPriceCents");
        }
        guaranteeIds = guaranteeIds == null ? List.of() : List.copyOf(guaranteeIds);
        sortOrder = sortOrder == null ? SpuSortOrder.NEWEST : sortOrder;
    }

    public ListStoreSpusQuery(
            Long categoryId,
            Long merchantId,
            String keyword,
            SpuSortOrder sortOrder,
            int page,
            int pageSize) {
        this(categoryId, merchantId, keyword, null, null, List.of(), sortOrder, page, pageSize);
    }

    public ListStoreSpusQuery(Long categoryId, String keyword, int page, int pageSize) {
        this(categoryId, null, keyword, null, null, List.of(), SpuSortOrder.NEWEST, page, pageSize);
    }
}
