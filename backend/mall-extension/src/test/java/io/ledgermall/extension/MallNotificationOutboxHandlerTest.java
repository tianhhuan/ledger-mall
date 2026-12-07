package io.ledgermall.extension;

import io.adminplatform.api.OutboxEvent;
import io.ledgermall.core.internal.DefaultShipmentService;
import io.ledgermall.core.service.AfterSaleService;
import io.ledgermall.core.spi.NotificationChannelSender;
import io.ledgermall.core.spi.NotificationChannelSender.NotificationDispatchCommand;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.sqlclient.Pool;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class MallNotificationOutboxHandlerTest {

    private static Pool dummyPool() {
        return (Pool) Proxy.newProxyInstance(
                Pool.class.getClassLoader(),
                new Class<?>[]{Pool.class},
                (proxy, method, args) -> {
                    throw new UnsupportedOperationException("Unexpected pool call in unit test: " + method.getName());
                });
    }

    @Test
    void dispatchesShippedAfterSaleAndWithdrawalEventsViaSpi() {
        List<NotificationDispatchCommand> dispatched = new ArrayList<>();
        NotificationChannelSender spySender = new NotificationChannelSender() {
            @Override
            public String channelCode() {
                return "IN_APP";
            }

            @Override
            public Future<Void> send(NotificationDispatchCommand command) {
                dispatched.add(command);
                return Future.succeededFuture();
            }
        };

        var handler = new MallNotificationOutboxHandler(dummyPool(), List.of(spySender));

        // 1. Order shipped -> buyer (mall)
        var shippedEvent = new OutboxEvent(
                1L, DefaultShipmentService.TOPIC_ORDER_SHIPPED, "ORDER_SHIPPED:SH1",
                new JsonObject()
                        .put("tenantId", "default")
                        .put("orderNo", "ORD1001")
                        .put("shipmentNo", "SH1")
                        .put("memberId", 101L)
                        .put("merchantId", 201L)
                        .put("orderStatus", "SHIPPED"),
                0, 8, Instant.now(), null, Instant.now());
        assertTrue(handler.handle(shippedEvent).succeeded());

        // 2. After-sale platform arbitration -> buyer (mall) + merchant (merchant)
        var afterSaleEvent = new OutboxEvent(
                2L, AfterSaleService.TOPIC_AFTER_SALE_DECIDED, "AFTER_SALE_DECIDED:AS1:REFUNDING",
                new JsonObject()
                        .put("tenantId", "default")
                        .put("afterSaleNo", "AS1")
                        .put("orderNo", "ORD1001")
                        .put("memberId", 101L)
                        .put("merchantId", 201L)
                        .put("source", "PLATFORM")
                        .put("decision", "APPROVE")
                        .put("nextStatus", "REFUNDING"),
                0, 8, Instant.now(), null, Instant.now());
        assertTrue(handler.handle(afterSaleEvent).succeeded());

        // 3. Withdrawal paid & failed -> merchant
        var wdPaidEvent = new OutboxEvent(
                3L, MallNotificationOutboxHandler.TOPIC_WITHDRAWAL_PAID, "WITHDRAWAL_PAID:WD1",
                new JsonObject()
                        .put("tenantId", "default")
                        .put("withdrawalNo", "WD1")
                        .put("merchantId", 201L)
                        .put("amountCents", 5000L),
                0, 8, Instant.now(), null, Instant.now());
        assertTrue(handler.handle(wdPaidEvent).succeeded());

        var wdFailedEvent = new OutboxEvent(
                4L, MallNotificationOutboxHandler.TOPIC_WITHDRAWAL_FAILED, "WITHDRAWAL_PAYOUT_FAILED:WD2:2",
                new JsonObject()
                        .put("tenantId", "default")
                        .put("withdrawalNo", "WD2")
                        .put("merchantId", 201L)
                        .put("amountCents", 3000L)
                        .put("status", "PAYOUT_FAILED")
                        .put("reason", "Bank rejected"),
                0, 8, Instant.now(), null, Instant.now());
        assertTrue(handler.handle(wdFailedEvent).succeeded());

        assertEquals(5, dispatched.size());
        assertEquals("mall", dispatched.get(0).recipientRealm());
        assertEquals(101L, dispatched.get(0).recipientId());
        assertEquals("ORDER_SHIPPED", dispatched.get(0).eventType());

        assertEquals("mall", dispatched.get(1).recipientRealm());
        assertEquals("AFTER_SALE_DECIDED", dispatched.get(1).eventType());
        assertEquals("merchant", dispatched.get(2).recipientRealm());
        assertEquals(201L, dispatched.get(2).recipientId());
        assertEquals("AFTER_SALE_ARBITRATED", dispatched.get(2).eventType());

        assertEquals("merchant", dispatched.get(3).recipientRealm());
        assertEquals("WITHDRAWAL_PAID", dispatched.get(3).eventType());
        assertEquals("merchant", dispatched.get(4).recipientRealm());
        assertEquals("WITHDRAWAL_FAILED", dispatched.get(4).eventType());
    }
}
