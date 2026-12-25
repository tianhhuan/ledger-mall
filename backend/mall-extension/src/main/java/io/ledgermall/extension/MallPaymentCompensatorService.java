package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.infra.RedisDistributedLock;
import io.ledgermall.core.model.AfterSale;
import io.ledgermall.core.model.AfterSaleStatus;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PayOrder;
import io.ledgermall.core.model.PayOrderStatus;
import io.ledgermall.core.model.TimeoutCloseResult;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.service.GroupBuyService;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.spi.PayoutCompensatorHook;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.redis.client.Redis;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Redis-distributed-lock guarded active compensation scanner patrolling expired UNPAID pay orders,
 * pending/unknown REFUNDING after-sales, and (in Path B) PAYING/WAIT_USER_CONFIRM merchant payouts.
 */
public final class MallPaymentCompensatorService {
    private static final Logger LOG = LoggerFactory.getLogger(MallPaymentCompensatorService.class);
    public static final String LOCK_NAME = "mall:lock:payment_compensator";
    private static final long LOCK_TTL_MS = 60_000L;
    private static final int BATCH_LIMIT = 50;

    private final Vertx vertx;
    private final RedisDistributedLock distributedLock;
    private final String lockKey;
    private final OrderService orderService;
    private final AfterSaleService afterSaleService;
    private final GroupBuyService groupBuyService;
    private final PayoutCompensatorHook payoutCompensatorHook;
    private final boolean scheduleEnabled;
    private final long intervalSeconds;

    private long timerId = -1L;
    private volatile boolean stopped;

    public MallPaymentCompensatorService(Vertx vertx,
                                         Redis redis,
                                         String redisPrefix,
                                         OrderService orderService,
                                         AfterSaleService afterSaleService,
                                         GroupBuyService groupBuyService,
                                         PayoutCompensatorHook payoutCompensatorHook,
                                         boolean scheduleEnabled,
                                         long intervalSeconds) {
        this.vertx = Objects.requireNonNull(vertx, "vertx");
        this.distributedLock = new RedisDistributedLock(Objects.requireNonNull(redis, "redis"));
        this.lockKey = normalizePrefix(redisPrefix) + LOCK_NAME;
        this.orderService = Objects.requireNonNull(orderService, "orderService");
        this.afterSaleService = Objects.requireNonNull(afterSaleService, "afterSaleService");
        this.groupBuyService = groupBuyService;
        this.payoutCompensatorHook = payoutCompensatorHook == null ? PayoutCompensatorHook.NOOP : payoutCompensatorHook;
        this.scheduleEnabled = scheduleEnabled;
        if (intervalSeconds <= 0L) {
            throw new IllegalArgumentException("intervalSeconds must be positive");
        }
        this.intervalSeconds = intervalSeconds;
    }

    public synchronized void start() {
        stopped = false;
        if (scheduleEnabled && timerId == -1L) {
            long intervalMs = Math.multiplyExact(intervalSeconds, 1_000L);
            timerId = vertx.setPeriodic(intervalMs, ignored -> runScheduled());
            LOG.info("MallPaymentCompensatorService started: intervalSeconds={}", intervalSeconds);
        }
    }

    public synchronized void stop() {
        stopped = true;
        if (timerId != -1L) {
            vertx.cancelTimer(timerId);
            timerId = -1L;
        }
    }

    public Future<CompensateResult> triggerManual(MallScope scope) {
        return executeWithLock(scope, true);
    }

    public Future<CompensateResult> runScheduled() {
        if (stopped) {
            return Future.succeededFuture(emptyResult());
        }
        return executeWithLock(MallScope.system(MallScope.DEFAULT_TENANT), false).onFailure(err -> {
            if (!stopped) {
                LOG.warn("Scheduled payment compensation scan failed", err);
            }
        });
    }

    private Future<CompensateResult> executeWithLock(MallScope scope, boolean manual) {
        if (stopped) {
            return Future.succeededFuture(emptyResult());
        }
        MallScope effectiveScope = scope == null ? MallScope.system(MallScope.DEFAULT_TENANT) : scope;
        return distributedLock.tryAcquire(lockKey, LOCK_TTL_MS).compose(maybeLease -> {
            if (maybeLease.isEmpty()) {
                if (manual) {
                    return Future.failedFuture(new ApiException(
                            409, "MALL_OPS_JOB_RUNNING", "Payment compensation scan is already running"));
                }
                return Future.succeededFuture(emptyResult());
            }
            RedisDistributedLock.LockLease lease = maybeLease.get();
            return runPatrol(effectiveScope).transform(outcome -> lease.release()
                    .recover(ignored -> Future.succeededFuture())
                    .transform(ignored -> outcome.succeeded()
                            ? Future.succeededFuture(outcome.result())
                            : Future.failedFuture(outcome.cause())));
        });
    }

    private Future<CompensateResult> runPatrol(MallScope scope) {
        return patrolExpiredUnpaid(scope).compose(unpaidStats ->
                patrolGroupBuy(scope).compose(groupStats ->
                        patrolPendingRefunds(scope).compose(refundStats ->
                                payoutCompensatorHook.compensatePendingPayouts(scope)
                                        .recover(err -> {
                                            LOG.warn("Payout compensator hook failed", err);
                                            return Future.succeededFuture(
                                                    new PayoutCompensatorHook.CompensateCounts(0, 0));
                                        })
                                        .map(payoutStats -> new CompensateResult(
                                                unpaidStats[0], unpaidStats[1], unpaidStats[2],
                                                refundStats[0], refundStats[1],
                                                payoutStats.checkedCount(), payoutStats.convergedCount(),
                                                groupStats[0], groupStats[1], groupStats[2],
                                                groupStats[3], groupStats[4])))));
    }

    private Future<int[]> patrolGroupBuy(MallScope scope) {
        if (groupBuyService == null) {
            return Future.succeededFuture(new int[5]);
        }
        return groupBuyService.compensate(scope, BATCH_LIMIT)
                .map(result -> new int[] {
                        result.checkedExpiredGroupCount(),
                        result.failedGroupCount(),
                        result.checkedFailedGroupCount(),
                        result.refundedParticipantCount(),
                        result.failedRefundCount()
                })
                .recover(err -> {
                    LOG.warn("Group-buy compensation patrol failed", err);
                    return Future.succeededFuture(new int[5]);
                });
    }

    private static CompensateResult emptyResult() {
        return new CompensateResult(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    private Future<int[]> patrolExpiredUnpaid(MallScope scope) {
        return orderService.listExpiredUnpaidExternalPayOrders(scope, BATCH_LIMIT).compose(list -> {
            int[] stats = new int[3];
            stats[0] = list.size();
            Future<Void> chain = Future.succeededFuture();
            for (PayOrder po : list) {
                chain = chain.compose(ignored -> orderService.timeoutClosePayOrder(scope, po.payOrderNo())
                        .compose(res -> orderService.touchPayOrderLastQueried(scope, po.id()).map(res))
                        .map(res -> {
                            if (res.currentStatus() == PayOrderStatus.PAID) {
                                stats[1]++;
                            } else if (res.closed()) {
                                stats[2]++;
                            }
                            return (Void) null;
                        })
                        .recover(err -> {
                            LOG.warn("Compensation check failed for UNPAID payOrder {}", po.payOrderNo(), err);
                            return Future.succeededFuture();
                        }));
            }
            return chain.map(stats);
        });
    }

    private Future<int[]> patrolPendingRefunds(MallScope scope) {
        return afterSaleService.listPendingRefundAfterSales(scope, BATCH_LIMIT).compose(list -> {
            int[] stats = new int[2];
            stats[0] = list.size();
            Future<Void> chain = Future.succeededFuture();
            for (AfterSale as : list) {
                chain = chain.compose(ignored -> afterSaleService.convergePendingRefund(scope, as.afterSaleNo())
                        .map(detail -> {
                            if (detail != null && detail.afterSale().status() == AfterSaleStatus.REFUNDED) {
                                stats[1]++;
                            }
                            return (Void) null;
                        })
                        .recover(err -> {
                            LOG.warn("Compensation check failed for REFUNDING afterSale {}", as.afterSaleNo(), err);
                            return Future.succeededFuture();
                        }));
            }
            return chain.map(stats);
        });
    }

    private static String normalizePrefix(String rawPrefix) {
        String prefix = rawPrefix == null || rawPrefix.isBlank() ? "admin-platform:" : rawPrefix.strip();
        return prefix.endsWith(":") ? prefix : prefix + ":";
    }

    public record CompensateResult(
            int checkedUnpaidCount,
            int recoveredPaidCount,
            int closedTimeoutCount,
            int checkedRefundingCount,
            int convergedRefundCount,
            int checkedPayoutCount,
            int convergedPayoutCount,
            int checkedExpiredGroupCount,
            int failedGroupCount,
            int checkedFailedGroupCount,
            int refundedParticipantCount,
            int failedRefundCount) {}
}
