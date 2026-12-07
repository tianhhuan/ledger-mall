package io.ledgermall.core.internal;

import io.ledgermall.core.model.AfterSale;
import io.ledgermall.core.model.AfterSaleDetail;
import io.ledgermall.core.model.AfterSaleStatus;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.spi.DistributionHook;
import io.ledgermall.core.spi.MallOutboxPort;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.SqlClient;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.Map;

import static io.ledgermall.core.internal.MallSql.first;
import static io.ledgermall.core.internal.MallSql.require;

/**
 * Package-private shared constants, loaders, lock helpers, and signal/record types
 * for {@link DefaultAfterSaleService} and its collaborators.
 */
final class AfterSaleSupport {

    static final String DEFAULT_CURRENCY = "CNY";
    static final String MERCHANT_SETTLEMENT_PAYABLE = "MERCHANT_SETTLEMENT_PAYABLE";
    static final String MERCHANT_CLAWBACK_RECEIVABLE = "MERCHANT_CLAWBACK_RECEIVABLE";
    static final String CLAWBACK_HOLD_BIZ_TYPE = "AFTER_SALE_CLAWBACK";
    static final String CLAWBACK_HOLD_IDEM_PREFIX = "AFTERSALE_CLAWBACK_HOLD:";
    static final String CLAWBACK_HOLD_RELEASE_IDEM_PREFIX = "AFTERSALE_CLAWBACK_RELEASE:";
    static final Instant CLAWBACK_HOLD_EXPIRES_AT = Instant.parse("2099-12-31T23:59:59Z");

    private final OrderRepository orderRepository;
    private final AfterSaleRepository repository;
    private final MallOutboxPort outboxPort;
    private final DistributionHook distributionHook;
    private final long autoConfirmSeconds;

    AfterSaleSupport(OrderRepository orderRepository,
                     AfterSaleRepository repository,
                     MallOutboxPort outboxPort,
                     DistributionHook distributionHook,
                     long autoConfirmSeconds) {
        this.orderRepository = orderRepository;
        this.repository = repository;
        this.outboxPort = outboxPort;
        this.distributionHook = distributionHook;
        this.autoConfirmSeconds = autoConfirmSeconds;
    }

    Future<AfterSaleDetail> loadDetail(SqlClient client, String tenantId, AfterSale as, boolean idempotentReplay) {
        return Future.all(
                        repository.findItemsByAfterSaleId(client, tenantId, as.id()),
                        repository.findLogsByAfterSaleId(client, tenantId, as.id()))
                .map(all -> new AfterSaleDetail(as, all.resultAt(0), all.resultAt(1), idempotentReplay));
    }

    Future<Void> lockMerchantIfNeeded(SqlConnection conn, Long merchantId) {
        if (merchantId == null || merchantId == 1L) {
            return Future.succeededFuture();
        }
        return first(conn, "SELECT id FROM mall_merchant WHERE id = ? FOR UPDATE", merchantId).mapEmpty();
    }

    Future<Void> publishDecisionOutbox(SqlConnection conn, String tenantId, AfterSale as,
                                       String source, String decision, AfterSaleStatus nextStatus, String remark) {
        JsonObject payload = new JsonObject()
                .put("tenantId", tenantId)
                .put("afterSaleNo", as.afterSaleNo())
                .put("orderNo", as.orderNo())
                .put("memberId", as.memberId())
                .put("merchantId", as.merchantId())
                .put("source", source)
                .put("decision", decision)
                .put("nextStatus", nextStatus.name());
        if (remark != null && !remark.isBlank()) {
            payload.put("remark", remark);
        }
        return outboxPort.publish(
                conn,
                AfterSaleService.TOPIC_AFTER_SALE_DECIDED,
                "AFTER_SALE_DECIDED:" + as.afterSaleNo() + ":" + nextStatus.name(),
                payload.encode(),
                Instant.now()).mapEmpty();
    }

    Future<Void> renewAutoConfirmIfNeeded(SqlConnection conn, MallScope scope, AfterSale as) {
        return orderRepository.findOrderById(conn, scope.tenantId(), as.orderId()).compose(order -> {
            if (order == null) {
                return Future.succeededFuture();
            }
            return repository.countInFlightByOrderId(conn, scope.tenantId(), as.orderId()).compose(inFlight -> {
                if (inFlight > 0L) {
                    return Future.succeededFuture();
                }
                Future<Void> distFuture = order.status() == OrderStatus.COMPLETED
                        ? distributionHook.onAfterSaleInFlightResolved(conn, scope, order)
                        : Future.succeededFuture();
                if (order.status() != OrderStatus.SHIPPED) {
                    return distFuture;
                }
                String payloadJson = new JsonObject()
                        .put("tenantId", scope.tenantId())
                        .put("orderNo", order.orderNo())
                        .put("memberId", order.memberId())
                        .encode();
                return distFuture.compose(v -> outboxPort.publish(
                        conn,
                        DefaultOrderService.TOPIC_ORDER_AUTO_CONFIRM,
                        "ORDER_AUTO_CONFIRM:AS:" + as.afterSaleNo(),
                        payloadJson,
                        Instant.now().plusSeconds(autoConfirmSeconds)).mapEmpty());
            });
        });
    }

    static String normalizeOptional(String value, String field, int maxLength) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        require(trimmed.codePointCount(0, trimmed.length()) <= maxLength,
                field, field + " exceeds " + maxLength + " characters");
        return trimmed;
    }

    record Stage1Result(AfterSaleDetail detail, boolean triggerRefund) {}

    record ClawbackHoldContext(Long merchantId, String currency, Map<String, String> resolvedAccounts) {}

    record ClawbackSplit(long payableDeductCents, long receivableAdvanceCents, boolean receivableAdvanceFlag) {}

    static final class InsufficientClawbackBalanceSignal extends RuntimeException {
        private final long merchantId;
        private final String currency;
        private final long requiredClawbackCents;
        private final String afterSaleNo;

        InsufficientClawbackBalanceSignal(long merchantId, String currency, long requiredClawbackCents,
                                          String afterSaleNo) {
            super(null, null, false, false);
            this.merchantId = merchantId;
            this.currency = currency;
            this.requiredClawbackCents = requiredClawbackCents;
            this.afterSaleNo = afterSaleNo;
        }

        long merchantId() {
            return merchantId;
        }

        String currency() {
            return currency;
        }

        long requiredClawbackCents() {
            return requiredClawbackCents;
        }

        String afterSaleNo() {
            return afterSaleNo;
        }
    }
}
