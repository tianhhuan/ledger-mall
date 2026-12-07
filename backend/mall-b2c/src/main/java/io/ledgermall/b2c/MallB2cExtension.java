package io.ledgermall.b2c;

import io.adminplatform.api.AdminExtension;
import io.adminplatform.api.ExtensionContext;
import io.adminplatform.api.ModuleDescriptor;
import io.ledgermall.core.service.CouponService;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.OrderLifecycleHook;
import io.ledgermall.core.spi.OrderSplitStrategy;
import io.ledgermall.core.spi.PointsDeductionPort;
import io.ledgermall.core.spi.PromoAllocationStrategy;
import io.ledgermall.core.spi.SettlementStrategy;
import io.vertx.core.Future;
import io.vertx.ext.web.RoutingContext;
import io.vertx.sqlclient.Pool;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * AdminExtension registering exclusive B2C strategies, transactional loyalty lifecycle hook,
 * and B2C loyalty HTTP contract handlers.
 */
public final class MallB2cExtension implements AdminExtension {
    private static final Logger LOG = LoggerFactory.getLogger(MallB2cExtension.class);

    private B2cHttpHandlers httpHandlers;

    @Override
    public ModuleDescriptor descriptor() {
        return new ModuleDescriptor("mall-b2c", "Mall B2C Strategy", "0.1.0",
                "Single self-operated merchant B2C strategies and loyalty engine", List.of("core"));
    }

    @Override
    public int order() {
        return 180;
    }

    @Override
    public List<String> contractResources() {
        return List.of("META-INF/contracts/mall-b2c.json");
    }

    @Override
    public void registerServices(ExtensionContext context) {
        context.registerExclusiveService(MerchantScopePolicy.class, new B2cMerchantScopePolicy());
        context.registerExclusiveService(OrderSplitStrategy.class, new B2cOrderSplitStrategy());
        context.registerExclusiveService(PromoAllocationStrategy.class, new B2cPromoAllocationStrategy());
        context.registerExclusiveService(SettlementStrategy.class, new B2cSettlementStrategy());
        context.registerExclusiveService(GovernancePolicy.class, new B2cGovernancePolicy());
        context.registerExclusiveService(OrderLifecycleHook.class, new B2cLoyaltyOrderHook());
        context.registerExclusiveService(PointsDeductionPort.class, new B2cPointsDeductionPort());
    }

    @Override
    public void initialize(ExtensionContext context) {
        Pool pool = context.requireService(Pool.class);
        CouponService couponService = context.requireService(CouponService.class);
        var loyaltyService = new B2cLoyaltyService(pool, couponService);
        context.registerService(B2cLoyaltyService.class, loyaltyService);
        this.httpHandlers = new B2cHttpHandlers(loyaltyService);
        LOG.info("MallB2cExtension initialized with {} contract handlers", httpHandlers.handlers().size());
    }

    @Override
    public Map<String, Function<RoutingContext, Future<?>>> contractHandlers() {
        return httpHandlers == null ? Map.of() : httpHandlers.handlers();
    }
}
