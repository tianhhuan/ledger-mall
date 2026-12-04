package io.ledgermall.core.internal;

import io.ledgermall.core.command.UpsertCartItemCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.CartItem;
import io.ledgermall.core.model.CartView;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.service.CartService;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.*;

/**
 * Default reactive implementation of {@link CartService}.
 */
public final class DefaultCartService implements CartService {
    private final Pool pool;
    private final CartRepository repository = new CartRepository();

    public DefaultCartService(Pool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    @Override
    public Future<CartView> getCart(MallScope scope, long memberId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            return loadCartView(scope.tenantId(), memberId);
        });
    }

    @Override
    public Future<CartView> upsertItem(MallScope scope, long memberId, UpsertCartItemCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(command != null, "command", "command is required");
            require(command.skuId() > 0, "skuId", "skuId must be positive");
            require(command.quantity() > 0, "quantity", "quantity must be positive");
            return repository.findSkuAvailability(pool, scope.tenantId(), command.skuId()).compose(sku -> {
                if (sku == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.SKU_NOT_FOUND, "skuId", "SKU not found: " + command.skuId()));
                }
                if (!"ACTIVE".equals(sku.skuStatus())
                        || !"ON_SALE".equals(sku.saleStatus())
                        || !"APPROVED".equals(sku.auditStatus())) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.PRODUCT_NOT_AVAILABLE, "skuId",
                            "SKU is not available for purchase: " + command.skuId()));
                }
                return repository.upsertItem(pool, scope.tenantId(), memberId, sku.merchantId(),
                                sku.spuId(), sku.skuId(), command.quantity(), command.selected())
                        .compose(ignored -> loadCartView(scope.tenantId(), memberId));
            });
        });
    }

    @Override
    public Future<CartView> removeItem(MallScope scope, long memberId, long skuId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(skuId > 0, "skuId", "skuId must be positive");
            return repository.deleteItem(pool, scope.tenantId(), memberId, skuId)
                    .compose(ignored -> loadCartView(scope.tenantId(), memberId));
        });
    }

    private Future<CartView> loadCartView(String tenantId, long memberId) {
        return repository.listItems(pool, tenantId, memberId).map(items -> buildView(memberId, items));
    }

    private static CartView buildView(long memberId, List<CartItem> items) {
        long selectedSubtotal = 0L;
        int selectedQty = 0;
        for (CartItem item : items) {
            if (item.selected()) {
                selectedSubtotal = Math.addExact(selectedSubtotal,
                        Math.multiplyExact(item.unitPriceCents(), (long) item.quantity()));
                selectedQty = Math.addExact(selectedQty, item.quantity());
            }
        }
        return new CartView(memberId, items, selectedSubtotal, selectedQty);
    }
}
