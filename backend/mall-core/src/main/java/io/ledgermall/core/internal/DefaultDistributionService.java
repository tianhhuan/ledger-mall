package io.ledgermall.core.internal;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.AfterSale;
import io.ledgermall.core.model.DistributionModels.DistributionConfig;
import io.ledgermall.core.model.DistributionModels.DistributionOrder;
import io.ledgermall.core.model.DistributionModels.DistributorProfile;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.service.DistributionService;
import io.ledgermall.core.spi.MallLedgerPort;
import io.ledgermall.core.spi.MallLedgerPort.AccountSpec;
import io.ledgermall.core.spi.MallLedgerPort.LedgerHoldRequest;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.SettlementStrategy.SettlementLeg;
import io.ledgermall.core.spi.SettlementStrategy.SettlementSide;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlConnection;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.*;

public final class DefaultDistributionService implements DistributionService {
    public static final String ROLE_DIST_EXPENSE = "PLATFORM_DISTRIBUTION_EXPENSE";
    public static final String ROLE_DIST_POOL = "PLATFORM_DISTRIBUTION_POOL";
    public static final String ROLE_DIST_PAYABLE = "DISTRIBUTOR_COMMISSION_PAYABLE";
    private static final String DEFAULT_CURRENCY = "CNY";
    private static final String HOLD_BIZ_TYPE = "DISTRIBUTION_COMMISSION";
    private static final BigInteger BPS_SCALE = BigInteger.valueOf(10_000L);

    private final Pool pool;
    private final MallLedgerPort ledgerPort;
    private final MallOutboxPort outboxPort;
    private final BizIdGenerator idGenerator;
    private final long freezeOverrideSeconds;
    private final DistributionRepository repository = new DistributionRepository();
    private final OrderRepository orderRepository = new OrderRepository();
    private final AfterSaleRepository afterSaleRepository = new AfterSaleRepository();

    public DefaultDistributionService(Pool pool, MallLedgerPort ledgerPort, MallOutboxPort outboxPort,
                                      BizIdGenerator idGenerator, long freezeOverrideSeconds) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.ledgerPort = Objects.requireNonNull(ledgerPort, "ledgerPort");
        this.outboxPort = Objects.requireNonNull(outboxPort, "outboxPort");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
        this.freezeOverrideSeconds = Math.max(0L, freezeOverrideSeconds);
    }

    @Override
    public Future<DistributorProfile> getOrCreateProfile(MallScope scope, long memberId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            String tenantId = scope.tenantId();
            return repository.memberExists(pool, tenantId, memberId).compose(exists -> {
                if (!exists) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.MEMBER_NOT_FOUND, "memberId", "Member not found: " + memberId));
                }
                return pool.withTransaction(conn -> repository.lockOrCreateDistributor(
                                conn, tenantId, memberId, idGenerator.nextId("DST")))
                        .compose(profile -> ledgerPort.getAccountBalance(
                                        scope, new AccountSpec(ROLE_DIST_PAYABLE, memberId, DEFAULT_CURRENCY))
                                .recover(ignored -> Future.succeededFuture(
                                        new MallLedgerPort.LedgerAccountBalance(0L, 0L, 0L)))
                                .map(bal -> new DistributorProfile(
                                        profile.id(), profile.tenantId(), profile.memberId(),
                                        profile.parentMemberId(), profile.grandparentMemberId(),
                                        profile.inviteCode(), profile.status(),
                                        profile.totalCommissionCents(), profile.frozenCommissionCents(),
                                        profile.availableCommissionCents(), bal.availableBalanceCents(),
                                        profile.createdAt(), profile.updatedAt())));
            });
        });
    }

    @Override
    public Future<DistributorProfile> bindReferrer(MallScope scope, long memberId,
                                                   String rawInviteCode, Long referrerMemberId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            String inviteCode = (rawInviteCode == null || rawInviteCode.isBlank()) ? null : rawInviteCode.strip();
            require(inviteCode != null || (referrerMemberId != null && referrerMemberId > 0L),
                    "inviteCode", "Either inviteCode or referrerMemberId is required");
            String tenantId = scope.tenantId();

            return pool.withTransaction(conn -> {
                Future<DistributorProfile> targetFuture = inviteCode != null
                        ? repository.findByInviteCode(conn, tenantId, inviteCode).compose(found -> {
                            if (found == null) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.MEMBER_NOT_FOUND, "inviteCode",
                                        "Referrer invite code not found: " + inviteCode));
                            }
                            return Future.succeededFuture(found);
                        })
                        : repository.memberExists(conn, tenantId, referrerMemberId).compose(exists -> {
                            if (!exists) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.MEMBER_NOT_FOUND, "referrerMemberId",
                                        "Referrer member not found: " + referrerMemberId));
                            }
                            return repository.lockOrCreateDistributor(
                                    conn, tenantId, referrerMemberId, idGenerator.nextId("DST"));
                        });

                return targetFuture.compose(referrer -> {
                    if (referrer.memberId() == memberId) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.DISTRIBUTION_SELF_REFERRAL, "referrerMemberId",
                                "Cannot bind yourself as referrer"));
                    }
                    return repository.lockOrCreateDistributor(conn, tenantId, memberId, idGenerator.nextId("DST"))
                            .compose(self -> {
                                if (self.parentMemberId() != null) {
                                    if (self.parentMemberId().equals(referrer.memberId())) {
                                        return Future.succeededFuture(self);
                                    }
                                    return Future.failedFuture(new MallException(
                                            MallErrorCode.DISTRIBUTION_REFERRER_ALREADY_BOUND, "referrerMemberId",
                                            "Referrer is already bound"));
                                }
                                // Cycle check: walk up referrer's ancestor chain
                                return assertNoCycle(conn, tenantId, memberId, referrer)
                                        .compose(ignored -> repository.updateReferrer(
                                                conn, tenantId, memberId,
                                                referrer.memberId(), referrer.parentMemberId()))
                                        .compose(ignored -> repository.findByMemberId(conn, tenantId, memberId));
                            });
                });
            }).compose(profile -> getOrCreateProfile(scope, profile.memberId()));
        });
    }

    private Future<Void> assertNoCycle(SqlConnection conn, String tenantId, long memberId,
                                       DistributorProfile referrer) {
        if (Objects.equals(referrer.parentMemberId(), memberId)
                || Objects.equals(referrer.grandparentMemberId(), memberId)) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.DISTRIBUTION_CYCLE_DETECTED, "referrerMemberId",
                    "Referral cycle detected"));
        }
        Long cursor = referrer.grandparentMemberId();
        Future<Void> chain = Future.succeededFuture();
        // Walk up to 10 hops just in case deeper ancestors already exist
        return checkAncestorHop(conn, tenantId, memberId, cursor, 10);
    }

    private Future<Void> checkAncestorHop(SqlConnection conn, String tenantId, long memberId,
                                          Long ancestorId, int remainingHops) {
        if (ancestorId == null || remainingHops <= 0) {
            return Future.succeededFuture();
        }
        if (ancestorId == memberId) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.DISTRIBUTION_CYCLE_DETECTED, "referrerMemberId", "Referral cycle detected"));
        }
        return repository.findByMemberId(conn, tenantId, ancestorId).compose(parent -> {
            if (parent == null) {
                return Future.succeededFuture();
            }
            return checkAncestorHop(conn, tenantId, memberId, parent.parentMemberId(), remainingHops - 1);
        });
    }

    @Override
    public Future<PageResult<DistributionOrder>> listMyOrders(MallScope scope, long memberId,
                                                              String status, int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            return repository.listOrders(pool, scope.tenantId(), null, memberId, status, page, pageSize);
        });
    }

    @Override
    public Future<DistributionConfig> getConfig(MallScope scope) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            return repository.findConfig(pool, scope.tenantId());
        });
    }

    @Override
    public Future<DistributionConfig> updateConfig(MallScope scope, boolean enabled,
                                                 int level1Bps, int level2Bps, int freezeDays) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(level1Bps >= 0 && level1Bps <= 5000, "level1Bps", "level1Bps must be between 0 and 5000");
            require(level2Bps >= 0 && level2Bps <= 5000, "level2Bps", "level2Bps must be between 0 and 5000");
            require(level1Bps + level2Bps <= 8000, "level2Bps", "level1Bps + level2Bps must be <= 8000");
            require(freezeDays >= 0 && freezeDays <= 365, "freezeDays", "freezeDays must be between 0 and 365");
            return pool.withTransaction(conn -> repository.upsertConfig(
                    conn, scope.tenantId(), enabled, level1Bps, level2Bps, freezeDays, scope.operatorId()));
        });
    }

    @Override
    public Future<PageResult<DistributorProfile>> listAdminDistributors(MallScope scope, Long memberId,
                                                                        String status, int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            return repository.listDistributors(pool, scope.tenantId(), memberId, status, page, pageSize);
        });
    }

    @Override
    public Future<PageResult<DistributionOrder>> listAdminOrders(MallScope scope, String orderNo,
                                                                 Long beneficiaryMemberId, String status,
                                                                 int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            return repository.listOrders(pool, scope.tenantId(), orderNo, beneficiaryMemberId, status, page, pageSize);
        });
    }

    @Override
    public Future<List<AccountSpec>> prepareOrderCompletionAccounts(MallScope scope, MallOrder order,
                                                                    PayOrder payOrder, List<OrderItem> items) {
        if (payOrder != null && "SECKILL".equals(payOrder.orderType())) {
            return Future.succeededFuture(List.of());
        }
        String tenantId = scope.tenantId();
        return Future.all(
                        repository.findConfig(pool, tenantId),
                        repository.findByMemberId(pool, tenantId, order.memberId()))
                .compose(all -> {
                    DistributionConfig cfg = all.resultAt(0);
                    DistributorProfile buyer = all.resultAt(1);
                    if (!cfg.enabled() || buyer == null || buyer.parentMemberId() == null) {
                        return Future.succeededFuture(List.of());
                    }
                    var specs = List.of(
                            new AccountSpec(ROLE_DIST_EXPENSE, 1L, DEFAULT_CURRENCY),
                            new AccountSpec(ROLE_DIST_POOL, 1L, DEFAULT_CURRENCY));
                    return ledgerPort.ensureAccounts(scope, specs).map(ignored -> specs);
                });
    }

    @Override
    public Future<Void> onOrderCompleted(SqlConnection conn, MallScope scope, MallOrder order,
                                         PayOrder payOrder, List<OrderItem> items,
                                         Map<String, String> resolvedAccounts) {
        if (payOrder != null && "SECKILL".equals(payOrder.orderType())) {
            return Future.succeededFuture();
        }
        String tenantId = scope.tenantId();
        return repository.findByOrderNo(conn, tenantId, order.orderNo()).compose(existing -> {
            if (!existing.isEmpty()) {
                return Future.succeededFuture();
            }
            return Future.all(
                            repository.findConfig(conn, tenantId),
                            repository.findByMemberId(conn, tenantId, order.memberId()))
                    .compose(all -> {
                        DistributionConfig cfg = all.resultAt(0);
                        DistributorProfile buyer = all.resultAt(1);
                        if (!cfg.enabled() || buyer == null || buyer.parentMemberId() == null) {
                            return Future.succeededFuture();
                        }
                        long baseCents = computeGoodsNetPaid(items);
                        if (baseCents <= 0L) {
                            return Future.succeededFuture();
                        }
                        return resolveBeneficiaries(conn, tenantId, buyer, cfg).compose(levels -> {
                            if (levels.isEmpty()) {
                                return Future.succeededFuture();
                            }
                            long delaySec = freezeOverrideSeconds > 0L
                                    ? freezeOverrideSeconds
                                    : Math.max(1L, cfg.freezeDays() * 86_400L);
                            Instant freezeUntil = Instant.now().plusSeconds(delaySec);
                            Instant holdExpiresAt = freezeUntil.plusSeconds(86_400L);

                            Future<Void> chain = Future.succeededFuture();
                            List<Long> distMembersSorted = levels.stream()
                                    .map(LevelShare::beneficiaryMemberId)
                                    .distinct().sorted().toList();
                            for (Long distMemberId : distMembersSorted) {
                                chain = chain.compose(v -> repository.lockByMemberId(conn, tenantId, distMemberId)
                                        .mapEmpty());
                            }
                            for (LevelShare share : levels) {
                                long commCents = BigInteger.valueOf(baseCents)
                                        .multiply(BigInteger.valueOf(share.bps()))
                                        .divide(BPS_SCALE)
                                        .longValueExact();
                                if (commCents <= 0L) {
                                    continue;
                                }
                                String fundIdem = "DIST_FREEZE_FUND:" + order.orderNo() + ":L" + share.level();
                                String holdIdem = "DIST_HOLD:" + order.orderNo() + ":L" + share.level();
                                String bizRef = order.orderNo() + ":L" + share.level();
                                List<SettlementLeg> legs = List.of(
                                        new SettlementLeg(ROLE_DIST_EXPENSE, 1L, SettlementSide.DEBIT, commCents,
                                                "Distribution commission expense " + bizRef),
                                        new SettlementLeg(ROLE_DIST_POOL, 1L, SettlementSide.CREDIT, commCents,
                                                "Distribution commission pool " + bizRef));
                                chain = chain.compose(v -> ledgerPort.postTransferWithConnection(
                                                conn, scope, fundIdem, "DISTRIBUTION_FREEZE", order.orderNo(),
                                                "Freeze distribution commission " + bizRef, legs, resolvedAccounts))
                                        .compose(txId -> ledgerPort.holdWithConnection(conn, scope,
                                                new LedgerHoldRequest(
                                                        holdIdem,
                                                        new AccountSpec(ROLE_DIST_POOL, 1L, DEFAULT_CURRENCY),
                                                        commCents,
                                                        holdExpiresAt,
                                                        HOLD_BIZ_TYPE,
                                                        bizRef,
                                                        "Hold distribution commission " + bizRef),
                                                resolvedAccounts))
                                        .compose(holdId -> repository.insertDistributionOrder(
                                                conn, tenantId, order.id(), order.orderNo(), order.payOrderNo(),
                                                order.memberId(), share.beneficiaryMemberId(), share.level(),
                                                baseCents, share.bps(), commCents, holdId, freezeUntil))
                                        .compose(v -> repository.addFrozenCommission(
                                                conn, tenantId, share.beneficiaryMemberId(), commCents));
                            }
                            return chain.compose(v -> {
                                String payload = new JsonObject()
                                        .put("tenantId", tenantId)
                                        .put("orderNo", order.orderNo())
                                        .encode();
                                return outboxPort.publish(conn, TOPIC_DISTRIBUTION_THAW,
                                        "DIST_THAW:" + order.orderNo(), payload, freezeUntil).mapEmpty();
                            });
                        });
                    });
        });
    }

    @Override
    public Future<List<AccountSpec>> prepareAfterSaleRefundAccounts(MallScope scope, MallOrder order, AfterSale as) {
        return repository.findFrozenByOrderNo(pool, scope.tenantId(), order.orderNo()).compose(frozen -> {
            if (frozen.isEmpty()) {
                return Future.succeededFuture(List.of());
            }
            var specs = List.of(
                    new AccountSpec(ROLE_DIST_EXPENSE, 1L, DEFAULT_CURRENCY),
                    new AccountSpec(ROLE_DIST_POOL, 1L, DEFAULT_CURRENCY));
            return ledgerPort.ensureAccounts(scope, specs).map(ignored -> specs);
        });
    }

    @Override
    public Future<Void> onAfterSaleRefunded(SqlConnection conn, MallScope scope, MallOrder order, AfterSale as,
                                            Map<String, String> resolvedAccounts) {
        String tenantId = scope.tenantId();
        return repository.lockFrozenByOrderNo(conn, tenantId, order.orderNo()).compose(frozen -> {
            if (frozen.isEmpty()) {
                // Either no distribution or already SETTLED -> platform absorbs without clawback
                return Future.succeededFuture();
            }
            Future<Void> chain = Future.succeededFuture();
            List<Long> distMembersSorted = frozen.stream()
                    .map(DistributionOrder::beneficiaryMemberId)
                    .distinct().sorted().toList();
            for (Long mId : distMembersSorted) {
                chain = chain.compose(v -> repository.lockByMemberId(conn, tenantId, mId).mapEmpty());
            }
            for (DistributionOrder dOrder : frozen) {
                String releaseIdem = "DIST_RELEASE:" + as.afterSaleNo() + ":L" + dOrder.level();
                String reverseIdem = "DIST_REVERSE:" + order.orderNo() + ":L" + dOrder.level();
                String bizRef = order.orderNo() + ":L" + dOrder.level();
                List<SettlementLeg> reverseLegs = List.of(
                        new SettlementLeg(ROLE_DIST_POOL, 1L, SettlementSide.DEBIT, dOrder.commissionCents(),
                                "Distribution freeze release reversal " + bizRef),
                        new SettlementLeg(ROLE_DIST_EXPENSE, 1L, SettlementSide.CREDIT, dOrder.commissionCents(),
                                "Distribution expense reversal " + bizRef));
                chain = chain.compose(v -> ledgerPort.releaseHoldWithConnection(
                                conn, scope, dOrder.ledgerHoldId(), releaseIdem,
                                "After-sale refund " + as.afterSaleNo()))
                        .compose(v -> ledgerPort.postTransferWithConnection(
                                conn, scope, reverseIdem, "DISTRIBUTION_REVERSE", order.orderNo(),
                                "Reverse frozen distribution " + bizRef, reverseLegs, resolvedAccounts))
                        .compose(v -> repository.markOrderReleased(
                                conn, tenantId, dOrder.id(), "After-sale refund " + as.afterSaleNo()))
                        .compose(v -> repository.releaseFrozenCommission(
                                conn, tenantId, dOrder.beneficiaryMemberId(), dOrder.commissionCents()));
            }
            return chain;
        });
    }

    @Override
    public Future<Void> onAfterSaleInFlightResolved(SqlConnection conn, MallScope scope, MallOrder order) {
        String tenantId = scope.tenantId();
        return repository.findFrozenByOrderNo(conn, tenantId, order.orderNo()).compose(frozen -> {
            if (frozen.isEmpty()) {
                return Future.succeededFuture();
            }
            Instant now = Instant.now();
            Instant freezeUntil = frozen.getFirst().freezeUntil();
            if (freezeUntil.isAfter(now)) {
                return Future.succeededFuture();
            }
            String payload = new JsonObject()
                    .put("tenantId", tenantId)
                    .put("orderNo", order.orderNo())
                    .encode();
            return outboxPort.publish(conn, TOPIC_DISTRIBUTION_THAW,
                    "DIST_THAW:AS_RESOLVED:" + order.orderNo() + ":" + now.toEpochMilli(),
                    payload, now).mapEmpty();
        });
    }

    @Override
    public Future<Void> thawOrderCommission(MallScope scope, String orderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedOrderNo = requireNonBlank(orderNo, "orderNo", 64);
            String tenantId = scope.tenantId();
            return repository.findFrozenByOrderNo(pool, tenantId, normalizedOrderNo).compose(frozen -> {
                if (frozen.isEmpty()) {
                    return Future.succeededFuture();
                }
                var uniqueSpecs = new LinkedHashMap<String, AccountSpec>();
                uniqueSpecs.put("pool", new AccountSpec(ROLE_DIST_POOL, 1L, DEFAULT_CURRENCY));
                for (DistributionOrder dOrder : frozen) {
                    var spec = new AccountSpec(ROLE_DIST_PAYABLE, dOrder.beneficiaryMemberId(), DEFAULT_CURRENCY);
                    uniqueSpecs.putIfAbsent(spec.key(), spec);
                }
                return ledgerPort.ensureAccounts(scope, List.copyOf(uniqueSpecs.values())).compose(ignored ->
                        pool.withTransaction(conn -> orderRepository.lockOrderByNo(conn, tenantId, normalizedOrderNo)
                                .compose(order -> {
                                    if (order == null) {
                                        return Future.succeededFuture();
                                    }
                                    return afterSaleRepository.countInFlightByOrderId(conn, tenantId, order.id())
                                            .compose(inFlight -> {
                                                if (inFlight > 0L) {
                                                    String payload = new JsonObject()
                                                            .put("tenantId", tenantId)
                                                            .put("orderNo", normalizedOrderNo)
                                                            .encode();
                                                    return outboxPort.publish(conn, TOPIC_DISTRIBUTION_THAW,
                                                            "DIST_THAW_RETRY:" + normalizedOrderNo
                                                                    + ":" + Instant.now().toEpochMilli(),
                                                            payload, Instant.now().plusSeconds(30)).mapEmpty();
                                                }
                                                return repository.lockFrozenByOrderNo(conn, tenantId, normalizedOrderNo)
                                                        .compose(lockedFrozen -> {
                                                            if (lockedFrozen.isEmpty()) {
                                                                return Future.succeededFuture();
                                                            }
                                                            Future<Void> chain = Future.succeededFuture();
                                                            List<Long> distMembersSorted = lockedFrozen.stream()
                                                                    .map(DistributionOrder::beneficiaryMemberId)
                                                                    .distinct().sorted().toList();
                                                            for (Long mId : distMembersSorted) {
                                                                chain = chain.compose(v -> repository.lockByMemberId(
                                                                        conn, tenantId, mId).mapEmpty());
                                                            }
                                                            for (DistributionOrder dOrder : lockedFrozen) {
                                                                String thawIdem = "DIST_THAW:" + normalizedOrderNo
                                                                        + ":L" + dOrder.level();
                                                                chain = chain.compose(v ->
                                                                        ledgerPort.settleHoldDirectWithConnection(
                                                                                conn,
                                                                                scope,
                                                                                dOrder.ledgerHoldId(),
                                                                                new AccountSpec(
                                                                                        ROLE_DIST_PAYABLE,
                                                                                        dOrder.beneficiaryMemberId(),
                                                                                        DEFAULT_CURRENCY),
                                                                                dOrder.commissionCents(),
                                                                                thawIdem,
                                                                                "Thaw distribution commission "
                                                                                        + normalizedOrderNo))
                                                                        .compose(v -> repository.markOrderSettled(
                                                                                conn, tenantId, dOrder.id()))
                                                                        .compose(v -> repository.settleFrozenCommission(
                                                                                conn, tenantId,
                                                                                dOrder.beneficiaryMemberId(),
                                                                                dOrder.commissionCents()));
                                                            }
                                                            return chain;
                                                        });
                                            });
                                })));
            });
        });
    }

    private Future<List<LevelShare>> resolveBeneficiaries(SqlConnection conn, String tenantId,
                                                          DistributorProfile buyer, DistributionConfig cfg) {
        var result = new ArrayList<LevelShare>(2);
        Long l1Id = buyer.parentMemberId();
        if (l1Id == null || l1Id == buyer.memberId()) {
            return Future.succeededFuture(result);
        }
        return repository.findByMemberId(conn, tenantId, l1Id).compose(l1 -> {
            if (l1 != null && "ACTIVE".equals(l1.status()) && cfg.level1Bps() > 0) {
                result.add(new LevelShare(1, l1.memberId(), cfg.level1Bps()));
            }
            Long l2Id = l1 != null ? l1.parentMemberId() : buyer.grandparentMemberId();
            if (l2Id == null || l2Id == buyer.memberId() || Objects.equals(l2Id, l1Id) || cfg.level2Bps() <= 0) {
                return Future.succeededFuture(result);
            }
            return repository.findByMemberId(conn, tenantId, l2Id).map(l2 -> {
                if (l2 != null && "ACTIVE".equals(l2.status())) {
                    result.add(new LevelShare(2, l2.memberId(), cfg.level2Bps()));
                }
                return result;
            });
        });
    }

    private static long computeGoodsNetPaid(List<OrderItem> items) {
        long sum = 0L;
        for (OrderItem item : items) {
            long net = Math.max(0L, item.payableAmountCents() - item.refundedAmountCents());
            sum = Math.addExact(sum, net);
        }
        return sum;
    }

    private record LevelShare(int level, long beneficiaryMemberId, int bps) {}
}
