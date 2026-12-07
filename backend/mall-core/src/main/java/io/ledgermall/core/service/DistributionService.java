package io.ledgermall.core.service;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.internal.DefaultDistributionService;
import io.ledgermall.core.model.DistributionModels.DistributionConfig;
import io.ledgermall.core.model.DistributionModels.DistributionOrder;
import io.ledgermall.core.model.DistributionModels.DistributorProfile;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.spi.DistributionHook;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallOutboxPort;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;

/**
 * Two-level distribution service and {@link DistributionHook} managing referral binding,
 * frozen ledger_hold commission, T+N outbox thaw, and freeze-period refund release.
 */
public interface DistributionService extends DistributionHook {
    String TOPIC_DISTRIBUTION_THAW = "mall.distribution.thaw";

    Future<DistributorProfile> getOrCreateProfile(MallScope scope, long memberId);

    Future<DistributorProfile> bindReferrer(MallScope scope, long memberId, String inviteCode, Long referrerMemberId);

    Future<PageResult<DistributionOrder>> listMyOrders(MallScope scope, long memberId,
                                                       String status, int page, int pageSize);

    Future<DistributionConfig> getConfig(MallScope scope);

    Future<DistributionConfig> updateConfig(MallScope scope, boolean enabled,
                                          int level1Bps, int level2Bps, int freezeDays);

    Future<PageResult<DistributorProfile>> listAdminDistributors(MallScope scope, Long memberId,
                                                                 String status, int page, int pageSize);

    Future<PageResult<DistributionOrder>> listAdminOrders(MallScope scope, String orderNo,
                                                          Long beneficiaryMemberId, String status,
                                                          int page, int pageSize);

    Future<Void> thawOrderCommission(MallScope scope, String orderNo);

    static DistributionService create(Pool pool, MallLedgerPort ledgerPort, MallOutboxPort outboxPort,
                                      BizIdGenerator idGenerator, long freezeOverrideSeconds) {
        return new DefaultDistributionService(pool, ledgerPort, outboxPort, idGenerator, freezeOverrideSeconds);
    }
}
