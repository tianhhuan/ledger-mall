package io.ledgermall.extension;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

final class MallRiskControlUnitTest {

    @Test
    void defaultPoliciesCoverAllSixProtectedOperations() {
        var policies = MallRateLimiter.defaultPolicies();
        Set<String> ops = policies.keySet().stream().collect(Collectors.toSet());
        assertTrue(ops.contains("mallRegisterMember"));
        assertTrue(ops.contains("mallLoginMember"));
        assertTrue(ops.contains("mallClaimCoupon"));
        assertTrue(ops.contains("mallPlaceSeckillOrder"));
        assertTrue(ops.contains("mallCreateOrderReview"));
        assertTrue(ops.contains("mallPresignMedia"));
        assertEquals(6, policies.size());
    }

    @Test
    void prefixNormalizationAlwaysEndsWithColon() {
        assertEquals("admin-platform:", MallRateLimiter.normalizePrefix(null));
        assertEquals("admin-platform:", MallRateLimiter.normalizePrefix("  "));
        assertEquals("ci_test:", MallRateLimiter.normalizePrefix("ci_test"));
        assertEquals("ci_test:", MallRateLimiter.normalizePrefix("ci_test:"));
    }

    @Test
    void rateLimitExceptionMapsTo429MallRateLimited() {
        var ex = new MallRateLimiter.RateLimitExceededException(17L, "mallRegisterMember", "IP");
        var api = ex.toApiException();
        assertEquals(429, api.status());
        assertEquals("MALL_RATE_LIMITED", api.code());
        assertEquals(17L, ex.retryAfterSeconds());
    }
}
