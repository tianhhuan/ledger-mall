package io.ledgermall.core.service;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.CreateReviewCommand;
import io.ledgermall.core.internal.DefaultProductReviewService;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ProductReview;
import io.ledgermall.core.model.ReviewStatus;
import io.ledgermall.core.model.StoreReviewPage;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import java.time.Instant;
import io.vertx.sqlclient.Pool;

/**
 * Product review contract covering member submission, auto 5-star timeout reviews, storefront listing,
 * and merchant/platform replies & moderation.
 */
public interface ProductReviewService {
    Future<ProductReview> createOrderReview(MallScope scope, long memberId, CreateReviewCommand command);

    Future<PageResult<ProductReview>> listMemberReviews(MallScope scope, long memberId, String orderNo,
                                                        int page, int pageSize);

    Future<StoreReviewPage> listStoreSpuReviews(MallScope scope, long spuId, Integer rating, int page, int pageSize);

    Future<PageResult<ProductReview>> listAdminReviews(MallScope scope, Long spuId, Long merchantId,
                                                       ReviewStatus status, int page, int pageSize);

    Future<PageResult<ProductReview>> listAdminReviews(MallScope scope, Long spuId, Long merchantId,
                                                       ReviewStatus status, Integer rating, Boolean replied,
                                                       Instant from, Instant to, int page, int pageSize);

    Future<ProductReview> replyReview(MallScope scope, String reviewNo, String reply);

    Future<ProductReview> updateReviewStatus(MallScope scope, String reviewNo, ReviewStatus status);

    Future<Integer> autoReviewCompletedOrder(MallScope scope, String orderNo);

    static ProductReviewService create(Pool pool, MerchantScopePolicy scopePolicy, BizIdGenerator idGenerator) {
        return new DefaultProductReviewService(pool, scopePolicy, idGenerator, null);
    }

    static ProductReviewService create(Pool pool, MerchantScopePolicy scopePolicy, BizIdGenerator idGenerator,
                                       MallOutboxPort outboxPort) {
        return new DefaultProductReviewService(pool, scopePolicy, idGenerator, outboxPort);
    }
}
