package io.ledgermall.b2c;

import io.adminplatform.api.AdminExtension;
import io.adminplatform.api.ExtensionContext;
import io.adminplatform.api.ModuleDescriptor;
import io.ledgermall.core.spi.GovernancePolicy;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.OrderSplitStrategy;
import io.ledgermall.core.spi.PromoAllocationStrategy;
import io.ledgermall.core.spi.SettlementStrategy;
import java.util.List;

/**
 * AdminExtension registering exclusive B2C strategies for the mall kernel.
 */
public final class MallB2cExtension implements AdminExtension {
    @Override
    public ModuleDescriptor descriptor() {
        return new ModuleDescriptor("mall-b2c", "Mall B2C Strategy", "0.1.0",
                "Single self-operated merchant B2C strategies", List.of("core"));
    }

    @Override
    public int order() {
        return 180;
    }

    @Override
    public void registerServices(ExtensionContext context) {
        context.registerExclusiveService(MerchantScopePolicy.class, new B2cMerchantScopePolicy());
        context.registerExclusiveService(OrderSplitStrategy.class, new B2cOrderSplitStrategy());
        context.registerExclusiveService(PromoAllocationStrategy.class, new B2cPromoAllocationStrategy());
        context.registerExclusiveService(SettlementStrategy.class, new B2cSettlementStrategy());
        context.registerExclusiveService(GovernancePolicy.class, new B2cGovernancePolicy());
    }
}
