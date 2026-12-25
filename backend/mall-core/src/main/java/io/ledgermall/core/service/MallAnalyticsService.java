package io.ledgermall.core.service;

import io.ledgermall.core.internal.DefaultMallAnalyticsService;
import io.ledgermall.core.model.AnalyticsModels;
import io.ledgermall.core.model.FinancialOverview;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.ProductSalesRankItem.RankResponse;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.sqlclient.Pool;
import java.time.Instant;

/**
 * Financial-grade operational analytics and streaming order-item CSV export service.
 */
public interface MallAnalyticsService {
    Future<FinancialOverview> getFinancialOverview(MallScope scope, Instant from, Instant to, Long merchantId);

    Future<RankResponse> listProductSalesRank(MallScope scope, Instant from, Instant to, Long merchantId, int limit);

    Future<Void> exportOrderItemsCsv(MallScope scope, OrderStatus status, Long merchantId,
                                     Instant from, Instant to, boolean bom, HttpServerResponse response);

    Future<AnalyticsModels.RecordEventResult> recordAnalyticsEvent(
            MallScope scope, Long memberId, AnalyticsModels.RecordEventCommand command);

    Future<AnalyticsModels.Report> getAnalyticsReport(MallScope scope, Instant from, Instant to, Long merchantId);

    Future<AnalyticsModels.RecomputeResult> recomputeAnalyticsDaily(
            MallScope scope, Instant from, Instant to, Long merchantId);

    static MallAnalyticsService create(Pool pool, MerchantScopePolicy scopePolicy) {
        return new DefaultMallAnalyticsService(pool, scopePolicy);
    }
}
