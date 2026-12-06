package io.ledgermall.core.internal;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.LogisticsTrackNode;
import io.ledgermall.core.model.LogisticsTrackingResult;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.Shipment;
import io.ledgermall.core.model.ShipmentStatus;
import io.ledgermall.core.service.LogisticsService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.LogisticsTrackingPort;
import io.ledgermall.core.spi.LogisticsTrackingPort.UpstreamTrackResult;
import io.ledgermall.core.spi.MallCachePort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static io.ledgermall.core.internal.MallSql.*;

public final class DefaultLogisticsService implements LogisticsService {
    private static final Logger LOG = LoggerFactory.getLogger(DefaultLogisticsService.class);
    private static final long DEFAULT_CACHE_TTL_SECONDS = 1_800L;

    private final Pool pool;
    private final SqlMerchantGuard merchantGuard;
    private final LogisticsTrackingPort trackingPort;
    private final MallCachePort cachePort;
    private final long cacheTtlSeconds;
    private final OrderRepository orderRepository = new OrderRepository();
    private final ShipmentRepository shipmentRepository = new ShipmentRepository();

    public DefaultLogisticsService(Pool pool,
                                   MerchantScopePolicy scopePolicy,
                                   LogisticsTrackingPort trackingPort,
                                   MallCachePort cachePort,
                                   long cacheTtlSeconds) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.merchantGuard = new SqlMerchantGuard(Objects.requireNonNull(scopePolicy, "scopePolicy"));
        this.trackingPort = Objects.requireNonNull(trackingPort, "trackingPort");
        this.cachePort = cachePort == null ? MallCachePort.NOOP : cachePort;
        this.cacheTtlSeconds = cacheTtlSeconds > 0L ? cacheTtlSeconds : DEFAULT_CACHE_TTL_SECONDS;
    }

    @Override
    public Future<LogisticsTrackingResult> getMemberShipmentTracks(MallScope scope, long memberId,
                                                                   String orderNo, String shipmentNo, boolean refresh) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            String normalizedOrderNo = requireNonBlank(orderNo, "orderNo", 64);
            String normalizedShipmentNo = requireNonBlank(shipmentNo, "shipmentNo", 64);
            return orderRepository.findOrderByNo(pool, scope.tenantId(), normalizedOrderNo).compose(order -> {
                if (order == null || order.memberId() != memberId) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + normalizedOrderNo));
                }
                return loadAndTrackShipment(scope, order, normalizedShipmentNo, refresh);
            });
        });
    }

    @Override
    public Future<LogisticsTrackingResult> getAdminShipmentTracks(MallScope scope, String orderNo,
                                                                  String shipmentNo, boolean refresh) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normalizedOrderNo = requireNonBlank(orderNo, "orderNo", 64);
            String normalizedShipmentNo = requireNonBlank(shipmentNo, "shipmentNo", 64);
            return orderRepository.findOrderByNo(pool, scope.tenantId(), normalizedOrderNo).compose(order -> {
                if (order == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + normalizedOrderNo));
                }
                return merchantGuard.requireReadScope(scope).compose(resolved -> {
                    if (!resolved.platformGlobalRead()
                            && !Objects.equals(resolved.scopedMerchantId(), order.merchantId())) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.MERCHANT_SCOPE_DENIED, "orderNo",
                                "Access denied for merchant " + order.merchantId()));
                    }
                    return loadAndTrackShipment(scope, order, normalizedShipmentNo, refresh);
                });
            });
        });
    }

    private Future<LogisticsTrackingResult> loadAndTrackShipment(MallScope scope, MallOrder order,
                                                                 String shipmentNo, boolean refresh) {
        return shipmentRepository.findByShipmentNo(pool, scope.tenantId(), shipmentNo).compose(shipment -> {
            if (shipment == null || !order.orderNo().equals(shipment.orderNo())) {
                return Future.failedFuture(new MallException(
                        MallErrorCode.SHIPMENT_NOT_FOUND, "shipmentNo",
                        "Shipment not found for order " + order.orderNo() + ": " + shipmentNo));
            }
            String phoneTail4 = extractPhoneTail4(shipment.carrierCode(), order.receiverMobile());
            String cacheKey = buildCacheKey(cachePort.prefix(), shipment.carrierCode(), shipment.trackingNo(),
                    phoneTail4);

            Future<UpstreamTrackResult> cacheLookup = refresh
                    ? Future.succeededFuture(null)
                    : cachePort.get(cacheKey)
                            .recover(err -> {
                                LOG.debug("Logistics cache read failed for {}: {}", cacheKey, err.getMessage());
                                return Future.succeededFuture(null);
                            })
                            .map(DefaultLogisticsService::decodeCachedResult);

            return cacheLookup.compose(cached -> {
                if (cached != null) {
                    return reconcileShipmentDelivery(scope.tenantId(), shipment, cached, true, cacheKey, phoneTail4);
                }
                return trackingPort.queryTracks(shipment.carrierCode(), shipment.trackingNo(), phoneTail4)
                        .recover(err -> Future.failedFuture(err instanceof MallException ? err : new MallException(
                                MallErrorCode.LOGISTICS_QUERY_FAILED, "logistics",
                                "Logistics tracking query failed: " + err.getMessage())))
                        .compose(upstream -> cachePort.set(cacheKey, encodeCache(upstream), cacheTtlSeconds)
                                .recover(err -> {
                                    LOG.debug("Logistics cache write failed for {}: {}", cacheKey, err.getMessage());
                                    return Future.succeededFuture();
                                })
                                .compose(ignored -> reconcileShipmentDelivery(
                                        scope.tenantId(), shipment, upstream, false, cacheKey, phoneTail4)));
            });
        });
    }

    private Future<LogisticsTrackingResult> reconcileShipmentDelivery(String tenantId, Shipment shipment,
                                                                      UpstreamTrackResult trackResult,
                                                                      boolean cacheHit, String cacheKey,
                                                                      String phoneTail4) {
        Instant trackedAt = Instant.now();
        Future<Shipment> dbSync;
        if (trackResult.delivered() && shipment.status() != ShipmentStatus.DELIVERED) {
            dbSync = shipmentRepository.markDeliveredIdempotent(pool, tenantId, shipment.id(), trackedAt)
                    .map(updated -> updated != null ? updated : shipment);
        } else {
            dbSync = shipmentRepository.touchLastTracked(pool, tenantId, shipment.id(), trackedAt)
                    .map(ignored -> shipment);
        }
        return dbSync.map(latest -> new LogisticsTrackingResult(
                latest.shipmentNo(),
                latest.orderNo(),
                latest.carrierCode(),
                latest.carrierName(),
                latest.trackingNo(),
                phoneTail4,
                latest.status(),
                trackResult.trackingState(),
                trackResult.delivered(),
                cacheHit,
                cacheKey,
                latest.deliveredAt(),
                trackResult.tracks()));
    }

    public static boolean isShunfengFamily(String carrierCode) {
        if (carrierCode == null) {
            return false;
        }
        String norm = carrierCode.strip().toLowerCase(Locale.ROOT);
        return "shunfeng".equals(norm) || "shunfengkuaiyun".equals(norm);
    }

    public static String extractPhoneTail4(String carrierCode, String receiverMobile) {
        if (!isShunfengFamily(carrierCode)) {
            return null;
        }
        if (receiverMobile == null || receiverMobile.isBlank()) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "receiverMobile",
                    "Receiver mobile is required for SF logistics tracking");
        }
        String digits = receiverMobile.replaceAll("[^0-9]", "");
        if (digits.length() < 4) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "receiverMobile",
                    "Receiver mobile must have at least 4 digits for SF logistics tracking");
        }
        if (digits.length() >= 11) {
            String last11 = digits.substring(digits.length() - 11);
            return last11.substring(7);
        }
        return digits.substring(digits.length() - 4);
    }

    public static String buildCacheKey(String prefix, String carrierCode, String trackingNo, String phoneTail4) {
        String normalizedPrefix = (prefix == null || prefix.isBlank()) ? "admin-platform:" : prefix;
        if (!normalizedPrefix.endsWith(":")) {
            normalizedPrefix = normalizedPrefix + ":";
        }
        String normCarrier = carrierCode.strip().toLowerCase(Locale.ROOT);
        String normTracking = trackingNo.strip();
        String tail = (phoneTail4 == null || phoneTail4.isBlank()) ? "none" : phoneTail4.strip();
        return normalizedPrefix + "logistics:" + normCarrier + ":" + normTracking + ":" + tail;
    }

    private static String encodeCache(UpstreamTrackResult res) {
        JsonArray tracks = new JsonArray();
        for (LogisticsTrackNode node : res.tracks()) {
            var item = new JsonObject()
                    .put("occurredAt", node.occurredAt())
                    .put("context", node.context())
                    .put("statusCode", node.statusCode());
            if (node.location() != null) {
                item.put("location", node.location());
            }
            tracks.add(item);
        }
        return new JsonObject()
                .put("trackingState", res.trackingState())
                .put("delivered", res.delivered())
                .put("tracks", tracks)
                .encode();
    }

    private static UpstreamTrackResult decodeCachedResult(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            JsonObject obj = new JsonObject(raw);
            String state = obj.getString("trackingState");
            boolean delivered = obj.getBoolean("delivered", false);
            JsonArray arr = obj.getJsonArray("tracks", new JsonArray());
            var nodes = new ArrayList<LogisticsTrackNode>(arr.size());
            for (int i = 0; i < arr.size(); i++) {
                JsonObject item = arr.getJsonObject(i);
                nodes.add(new LogisticsTrackNode(
                        item.getString("occurredAt"),
                        item.getString("context"),
                        item.getString("location"),
                        item.getString("statusCode")));
            }
            return new UpstreamTrackResult(state, delivered, nodes);
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
