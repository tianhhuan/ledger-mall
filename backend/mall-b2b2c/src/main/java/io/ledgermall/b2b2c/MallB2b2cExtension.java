package io.ledgermall.b2b2c;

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
 * AdminExtension registering exclusive B2B2C marketplace strategies for the mall kernel.
 */
public final class MallB2b2cExtension implements AdminExtension {
    private static final String DEFAULT_COMMISSION_BPS_KEY = "APP_MODULE_MALL_DEFAULT_COMMISSION_BPS";

    @Override
    public ModuleDescriptor descriptor() {
        return new ModuleDescriptor("mall-b2b2c", "Mall B2B2C Strategy", "0.1.0",
                "Multi-merchant B2B2C marketplace strategies", List.of("core"));
    }

    @Override
    public int order() {
        return 180;
    }

    @Override
    public void registerServices(ExtensionContext context) {
        int commissionBps = context.setting(DEFAULT_COMMISSION_BPS_KEY)
                .map(Integer::parseInt)
                .orElse(B2b2cSettlementStrategy.DEFAULT_COMMISSION_BPS);
        context.registerExclusiveService(MerchantScopePolicy.class, new B2b2cMerchantScopePolicy());
        context.registerExclusiveService(OrderSplitStrategy.class, new B2b2cOrderSplitStrategy());
        context.registerExclusiveService(PromoAllocationStrategy.class, new B2b2cPromoAllocationStrategy());
        context.registerExclusiveService(SettlementStrategy.class, new B2b2cSettlementStrategy(commissionBps));
        context.registerExclusiveService(GovernancePolicy.class, new B2b2cGovernancePolicy());
    }
}
