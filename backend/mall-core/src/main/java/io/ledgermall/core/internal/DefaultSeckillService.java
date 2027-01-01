package io.ledgermall.core.internal;

import io.ledgermall.core.command.OrderLineInput;
import io.ledgermall.core.command.PlaceOrderCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.PlaceOrderResult;
import io.ledgermall.core.model.SeckillActivity;
import io.ledgermall.core.model.SeckillActivityDetail;
import io.ledgermall.core.model.SeckillActivityStatus;
import io.ledgermall.core.model.SeckillItem;
import io.ledgermall.core.model.SeckillItemStatus;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.SeckillService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.MallMetricsPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.SeckillLuaPort;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.*;

public final class DefaultSeckillService implements SeckillService {
    private static final long MIN_REDIS_TTL_SECONDS = 3600L;

    private final Pool pool;
    private final MerchantScopePolicy scopePolicy;
    private final SqlMerchantGuard merchantGuard;
    private final SeckillLuaPort luaPort;
    private final OrderService orderService;
    private final MallMetricsPort metricsPort;
    private final SeckillRepository repository = new SeckillRepository();

    public DefaultSeckillService(Pool pool, MerchantScopePolicy scopePolicy,
                                 SeckillLuaPort luaPort, OrderService orderService) {
        this(pool, scopePolicy, luaPort, orderService, MallMetricsPort.NOOP);
    }

    public DefaultSeckillService(Pool pool, MerchantScopePolicy scopePolicy,
                                 SeckillLuaPort luaPort, OrderService orderService,
                                 MallMetricsPort metricsPort) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.scopePolicy = Objects.requireNonNull(scopePolicy, "scopePolicy");
        this.merchantGuard = new SqlMerchantGuard(scopePolicy);
        this.luaPort = luaPort == null ? SeckillLuaPort.NOOP : luaPort;
        this.orderService = Objects.requireNonNull(orderService, "orderService");
        this.metricsPort = metricsPort == null ? MallMetricsPort.NOOP : metricsPort;
    }

    @Override
    public Future<PageResult<SeckillActivity>> listAdminActivities(MallScope scope, Long merchantId,
                                                                   SeckillActivityStatus status,
                                                                   int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            return merchantGuard.requireReadScope(scope).compose(resolved -> {
                if (merchantId != null && !resolved.platformGlobalRead()
                        && !Objects.equals(resolved.scopedMerchantId(), merchantId)) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.MERCHANT_SCOPE_DENIED, "merchantId",
                            "Cannot query seckill activities of another merchant"));
                }
                return merchantGuard.merchantFilter(scope, "merchant_id")
                        .compose(filter -> repository.listActivities(
                                pool, scope.tenantId(), filter, merchantId, status, page, pageSize));
            });
        });
    }

    @Override
    public Future<SeckillActivityDetail> createActivity(MallScope scope, Long rawMerchantId, String rawTitle,
                                                        Instant startAt, Instant endAt,
                                                        SeckillActivityStatus status) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String title = requireNonBlank(rawTitle, "title", 128);
            require(startAt != null, "startAt", "startAt is required");
            require(endAt != null && endAt.isAfter(startAt), "endAt", "endAt must be after startAt");
            SeckillActivityStatus effectiveStatus = status == null ? SeckillActivityStatus.ACTIVE : status;

            return scopePolicy.resolveScope(scope).compose(resolved -> {
                Future<Long> targetMerchantFuture;
                if (rawMerchantId == null) {
                    targetMerchantFuture = Future.succeededFuture(
                            resolved.platformGlobalRead() ? 0L : resolved.scopedMerchantId());
                } else if (rawMerchantId == 0L) {
                    targetMerchantFuture = resolved.platformGlobalRead()
                            ? Future.succeededFuture(0L)
                            : Future.failedFuture(new MallException(
                                    MallErrorCode.MERCHANT_SCOPE_DENIED, "merchantId",
                                    "Cannot create platform-wide seckill activity without global platform scope"));
                } else {
                    targetMerchantFuture = merchantGuard.assertWriteAllowed(scope, rawMerchantId).map(rawMerchantId);
                }
                return targetMerchantFuture.compose(merchantId -> pool.withTransaction(conn -> repository.insertActivity(
                                conn, scope.tenantId(), merchantId, title, startAt, endAt, effectiveStatus))
                        .map(act -> new SeckillActivityDetail(act, List.of())));
            });
        });
    }

    @Override
    public Future<SeckillActivityDetail> updateActivity(MallScope scope, long activityId, String rawTitle,
                                                        Instant startAt, Instant endAt,
                                                        SeckillActivityStatus status, long version) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(activityId > 0L, "activityId", "activityId must be positive");
            require(version >= 1L, "version", "version must be >= 1");
            String cleanTitle = rawTitle == null || rawTitle.isBlank()
                    ? null : requireNonBlank(rawTitle, "title", 128);

            return pool.withTransaction(conn -> repository.lockActivityById(conn, scope.tenantId(), activityId)
                    .compose(act -> {
                        if (act == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.SECKILL_ACTIVITY_NOT_FOUND, "activityId",
                                    "Seckill activity not found: " + activityId));
                        }
                        Future<Void> writeCheck = act.merchantId() == 0L
                                ? scopePolicy.resolveScope(scope).compose(r -> r.platformGlobalRead()
                                        ? Future.succeededFuture()
                                        : Future.failedFuture(new MallException(
                                                MallErrorCode.MERCHANT_SCOPE_DENIED, "activityId",
                                                "Only platform admin may edit platform-wide seckill activity")))
                                : merchantGuard.assertWriteAllowed(scope, act.merchantId());
                        return writeCheck.compose(ignored -> {
                            String nextTitle = cleanTitle != null ? cleanTitle : act.title();
                            Instant nextStart = startAt != null ? startAt : act.startAt();
                            Instant nextEnd = endAt != null ? endAt : act.endAt();
                            if (!nextEnd.isAfter(nextStart)) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.INVALID_ARGUMENT, "endAt", "endAt must be after startAt"));
                            }
                            SeckillActivityStatus nextStatus = status != null ? status : act.status();
                            if (act.version() != version) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                        "Seckill activity version mismatch"));
                            }
                            return repository.updateActivity(
                                            conn, scope.tenantId(), activityId, nextTitle,
                                            nextStart, nextEnd, nextStatus, version)
                                    .compose(rows -> rows == 0
                                            ? Future.failedFuture(new MallException(
                                                    MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                                    "Seckill activity updated concurrently"))
                                            : Future.all(
                                                    repository.findActivityById(conn, scope.tenantId(), activityId),
                                                    repository.findItemsByActivityId(
                                                            conn, scope.tenantId(), activityId, false))
                                                    .map(all -> new SeckillActivityDetail(
                                                            all.resultAt(0), all.resultAt(1))));
                        });
                    }));
        });
    }

    @Override
    public Future<SeckillItem> upsertItem(MallScope scope, long activityId, long skuId, long seckillPriceCents,
                                          int totalStock, int onceLimit, int userTotalLimit, int sortOrder,
                                          SeckillItemStatus status) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(activityId > 0L, "activityId", "activityId must be positive");
            require(skuId > 0L, "skuId", "skuId must be positive");
            require(seckillPriceCents >= 0L, "seckillPriceCents", "seckillPriceCents must be >= 0");
            require(totalStock > 0, "totalStock", "totalStock must be positive");
            require(onceLimit > 0, "onceLimit", "onceLimit must be positive");
            require(userTotalLimit >= onceLimit, "userTotalLimit", "userTotalLimit must be >= onceLimit");
            SeckillItemStatus effectiveStatus = status == null ? SeckillItemStatus.ACTIVE : status;

            return pool.withTransaction(conn -> repository.lockActivityById(conn, scope.tenantId(), activityId)
                    .compose(act -> {
                        if (act == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.SECKILL_ACTIVITY_NOT_FOUND, "activityId",
                                    "Seckill activity not found: " + activityId));
                        }
                        Future<Void> writeCheck = act.merchantId() == 0L
                                ? scopePolicy.resolveScope(scope).compose(r -> r.platformGlobalRead()
                                        ? Future.succeededFuture()
                                        : Future.failedFuture(new MallException(
                                                MallErrorCode.MERCHANT_SCOPE_DENIED, "activityId",
                                                "Only platform admin may edit platform-wide seckill items")))
                                : merchantGuard.assertWriteAllowed(scope, act.merchantId());
                        return writeCheck.compose(ignored -> repository.findSkuInfo(conn, scope.tenantId(), skuId)
                                .compose(sku -> {
                                    if (sku == null) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.SKU_NOT_FOUND, "skuId", "SKU not found: " + skuId));
                                    }
                                    if (act.merchantId() > 0L && sku.merchantId() != act.merchantId()) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.MERCHANT_SCOPE_DENIED, "skuId",
                                                "SKU does not belong to seckill activity merchant"));
                                    }
                                    return repository.upsertItem(
                                            conn, scope.tenantId(), activityId, sku.merchantId(),
                                            sku.spuId(), skuId, seckillPriceCents, totalStock,
                                            onceLimit, userTotalLimit, sortOrder, effectiveStatus)
                                            .map(saved -> new SavedItemWithActivity(act, saved));
                                }));
                    }))
                    .compose(res -> {
                        long ttl = Math.max(MIN_REDIS_TTL_SECONDS,
                                Duration.between(Instant.now(), res.activity().endAt()).getSeconds() + 86_400L);
                        return luaPort.warmStock(scope.tenantId(), activityId, skuId, res.item().remainingStock(), ttl)
                                .map(res.item());
                    });
        });
    }

    @Override
    public Future<List<SeckillActivityDetail>> listStoreActivities(MallScope scope) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            return repository.listStoreActiveActivities(pool, scope.tenantId()).compose(activities -> {
                if (activities.isEmpty()) {
                    return Future.succeededFuture(List.of());
                }
                List<Long> ids = activities.stream().map(SeckillActivity::id).toList();
                return repository.findItemsByActivityIds(pool, scope.tenantId(), ids, true).map(itemsByAct -> {
                    var details = new ArrayList<SeckillActivityDetail>(activities.size());
                    for (SeckillActivity act : activities) {
                        details.add(new SeckillActivityDetail(act, itemsByAct.getOrDefault(act.id(), List.of())));
                    }
                    return details;
                });
            });
        });
    }

    @Override
    public Future<SeckillActivityDetail> getStoreActivity(MallScope scope, long activityId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(activityId > 0L, "activityId", "activityId must be positive");
            return repository.findActivityById(pool, scope.tenantId(), activityId).compose(act -> {
                if (act == null || act.status() != SeckillActivityStatus.ACTIVE) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.SECKILL_ACTIVITY_NOT_FOUND, "activityId",
                            "Seckill activity not found or inactive: " + activityId));
                }
                return repository.findItemsByActivityId(pool, scope.tenantId(), activityId, true)
                        .map(items -> new SeckillActivityDetail(act, items));
            });
        });
    }

    @Override
    public Future<PlaceOrderResult> placeSeckillOrder(MallScope scope, long memberId, long activityId,
                                                      long skuId, int quantity, PlaceOrderCommand baseCommand) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            require(activityId > 0L, "activityId", "activityId must be positive");
            require(skuId > 0L, "skuId", "skuId must be positive");
            require(quantity > 0, "quantity", "quantity must be positive");
            require(baseCommand != null, "command", "command is required");
            if ((baseCommand.couponNo() != null && !baseCommand.couponNo().isBlank())
                    || !baseCommand.couponNos().isEmpty()
                    || baseCommand.pointsToUse() > 0L) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.SECKILL_PROMO_NOT_ALLOWED, "couponNo",
                        "Seckill orders cannot stack coupons or points"));
            }
            var cmd = new PlaceOrderCommand(
                    baseCommand.idempotencyKey(),
                    List.of(new OrderLineInput(skuId, quantity)),
                    false,
                    null,
                    List.of(),
                    0L,
                    activityId,
                    baseCommand.payChannel(),
                    baseCommand.tradeType(),
                    baseCommand.openId(),
                    baseCommand.returnUrl(),
                    baseCommand.addressId(),
                    baseCommand.receiverName(),
                    baseCommand.receiverMobile(),
                    baseCommand.receiverAddress(),
                    baseCommand.receiverProvince(),
                    baseCommand.receiverCity(),
                    baseCommand.receiverDistrict(),
                    baseCommand.buyerRemark(),
                    baseCommand.ttlSeconds(),
                    baseCommand.receiverRegionCode());
            return orderService.placeOrder(scope, memberId, cmd)
                    .onSuccess(res -> {
                        if (!res.idempotentReplay()) {
                            metricsPort.recordSeckillHit();
                        }
                    })
                    .onFailure(err -> {
                        if (err instanceof MallException me && switch (me.code()) {
                            case SECKILL_ONCE_LIMIT_EXCEEDED, SECKILL_USER_LIMIT_EXCEEDED,
                                 SECKILL_OUT_OF_STOCK, SECKILL_NOT_ACTIVE -> true;
                            default -> false;
                        }) {
                            metricsPort.recordSeckillRateLimited();
                        }
                    });
        });
    }

    private record SavedItemWithActivity(SeckillActivity activity, SeckillItem item) {}
}
