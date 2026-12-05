package io.ledgermall.b2b2c;

import io.ledgermall.core.model.MallScope;
import io.vertx.core.Future;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Deterministic mock payout gateway supporting idempotent success, transient FAIL_ONCE, and FAIL_ALWAYS.
 */
public final class MockPayoutGateway implements PayoutGateway {
    public static final String CHANNEL_CODE = "MOCK_PAYOUT";

    private final ConcurrentHashMap<String, AtomicInteger> attemptsByWithdrawal = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, PayoutResult> resultsByRequestNo = new ConcurrentHashMap<>();

    @Override
    public String channelCode() {
        return CHANNEL_CODE;
    }

    @Override
    public Future<PayoutResult> payout(MallScope scope, PayoutRequest request) {
        if (request == null || request.withdrawalNo() == null || request.payoutRequestNo() == null) {
            return Future.succeededFuture(new PayoutResult(false, null, "Invalid payout request"));
        }
        PayoutResult cached = resultsByRequestNo.get(request.payoutRequestNo());
        if (cached != null) {
            return Future.succeededFuture(cached);
        }
        String holder = request.bankAccountHolder() == null ? "" : request.bankAccountHolder();
        PayoutResult result;
        if (holder.contains("FAIL_ALWAYS")) {
            result = new PayoutResult(false, null, "Simulated permanent payout failure (FAIL_ALWAYS)");
        } else if (holder.contains("FAIL_ONCE")) {
            int attempt = attemptsByWithdrawal
                    .computeIfAbsent(request.withdrawalNo(), ignored -> new AtomicInteger())
                    .incrementAndGet();
            if (attempt == 1) {
                result = new PayoutResult(false, null, "Simulated transient payout failure (FAIL_ONCE)");
            } else {
                result = new PayoutResult(true, "GWPAYOUT-" + request.payoutRequestNo(), null);
            }
        } else {
            result = new PayoutResult(true, "GWPAYOUT-" + request.payoutRequestNo(), null);
        }
        resultsByRequestNo.putIfAbsent(request.payoutRequestNo(), result);
        return Future.succeededFuture(result);
    }
}
