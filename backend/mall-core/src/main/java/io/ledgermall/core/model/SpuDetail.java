package io.ledgermall.core.model;

import java.util.List;
import java.util.Objects;

/**
 * SPU aggregate together with its SKUs and real-time inventory snapshots.
 */
public record SpuDetail(Spu spu, List<SkuWithStock> skus) {
    public SpuDetail {
        Objects.requireNonNull(spu, "spu");
        skus = List.copyOf(Objects.requireNonNull(skus, "skus"));
    }
}
