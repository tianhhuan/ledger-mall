package io.ledgermall.core.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * SPU sales ranking item aggregated from paid {@code mall_order_item.payable_amount_cents}.
 */
public record ProductSalesRankItem(
        long spuId,
        String spuTitle,
        long soldQty,
        long refundedQty,
        long payableAmountCents,
        long refundedAmountCents,
        long netSalesCents) {
    public ProductSalesRankItem {
        Objects.requireNonNull(spuTitle, "spuTitle");
    }

    public record RankResponse(
            Instant from,
            Instant to,
            Long merchantId,
            List<ProductSalesRankItem> items) {
        public RankResponse {
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            items = items == null ? List.of() : List.copyOf(items);
        }
    }
}
