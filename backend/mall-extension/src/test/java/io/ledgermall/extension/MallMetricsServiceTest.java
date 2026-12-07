package io.ledgermall.extension;

import io.ledgermall.extension.MallMetricsService.DbHealthGauges;
import io.ledgermall.extension.MallMetricsService.MetricsConfig;
import io.vertx.sqlclient.Pool;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class MallMetricsServiceTest {

    private static Pool dummyPool() {
        return (Pool) Proxy.newProxyInstance(
                Pool.class.getClassLoader(),
                new Class<?>[]{Pool.class},
                (proxy, method, args) -> {
                    throw new UnsupportedOperationException("Unexpected pool call in unit test: " + method.getName());
                });
    }

    @Test
    void renderPrometheusIncludesAllRequiredFamiliesAndLabels() {
        var service = new MallMetricsService(dummyPool(), MetricsConfig.defaults());
        service.recordHttpRequest("mallPlaceOrder", 200, 15_000_000L);
        service.recordHttpRequest("mallPlaceOrder", 200, 45_000_000L);
        service.recordHttpRequest("mallPlaceOrder", 409, 8_000_000L);
        service.recordOrderCreated();
        service.recordPaymentResult(true);
        service.recordPaymentResult(false);
        service.recordSeckillHit();
        service.recordSeckillRateLimited();
        service.recordAfterSaleCreated();
        service.recordAfterSaleArbitrationAdvance();

        String body = service.renderPrometheus(new DbHealthGauges(7L, 2L, 3L, 1L, 4L));

        assertTrue(body.contains("# TYPE mall_http_requests_total counter"));
        assertTrue(body.contains("mall_http_requests_total{operation_id=\"mallPlaceOrder\",status=\"200\"} 2"));
        assertTrue(body.contains("mall_http_requests_total{operation_id=\"mallPlaceOrder\",status=\"409\"} 1"));

        assertTrue(body.contains("# TYPE mall_http_request_duration_seconds histogram"));
        assertTrue(body.contains("mall_http_request_duration_seconds_bucket{operation_id=\"mallPlaceOrder\",le=\"0.05\"} 3"));
        assertTrue(body.contains("mall_http_request_duration_seconds_bucket{operation_id=\"mallPlaceOrder\",le=\"+Inf\"} 3"));
        assertTrue(body.contains("mall_http_request_duration_seconds_count{operation_id=\"mallPlaceOrder\"} 3"));
        assertTrue(body.contains("mall_http_request_duration_p95_seconds{operation_id=\"mallPlaceOrder\"}"));
        assertTrue(body.contains("mall_http_request_duration_p99_seconds{operation_id=\"mallPlaceOrder\"}"));

        assertTrue(body.contains("mall_orders_created_total 1"));
        assertTrue(body.contains("mall_payments_total{result=\"success\"} 1"));
        assertTrue(body.contains("mall_payments_total{result=\"failed\"} 1"));
        assertTrue(body.contains("mall_seckill_requests_total{result=\"hit\"} 1"));
        assertTrue(body.contains("mall_seckill_requests_total{result=\"rate_limited\"} 1"));
        assertTrue(body.contains("mall_after_sales_created_total 1"));
        assertTrue(body.contains("mall_after_sales_arbitration_advance_total 1"));

        assertTrue(body.contains("mall_outbox_pending_count 7"));
        assertTrue(body.contains("mall_outbox_retrying_count 2"));
        assertTrue(body.contains("mall_outbox_dead_count 3"));
        assertTrue(body.contains("mall_reconcile_last_discrepancy_count 1"));
        assertTrue(body.contains("mall_payment_compensate_pending_count 4"));
    }

    @Test
    void internalAddressIsolationRejectsPublicIps() {
        assertTrue(MallMetricsService.isInternalAddress("127.0.0.1"));
        assertTrue(MallMetricsService.isInternalAddress("::1"));
        assertTrue(MallMetricsService.isInternalAddress("10.0.0.5"));
        assertTrue(MallMetricsService.isInternalAddress("172.16.1.2"));
        assertTrue(MallMetricsService.isInternalAddress("192.168.1.10"));
        assertFalse(MallMetricsService.isInternalAddress("8.8.8.8"));
        assertFalse(MallMetricsService.isInternalAddress("1.1.1.1"));
        assertFalse(MallMetricsService.isInternalAddress(null));
    }
}
