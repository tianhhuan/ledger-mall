package io.ledgermall.core.internal;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.CreateReviewCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallOrder;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderItem;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ProductReview;
import io.ledgermall.core.model.ReviewStatus;
import io.ledgermall.core.model.StoreReviewPage;
import io.ledgermall.core.service.ProductReviewService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.*;

public final class DefaultProductReviewService implements ProductReviewService {
    private static final int MAX_IMAGES = 9;
    private final Pool pool;
    private final SqlMerchantGuard merchantGuard;
    private final BizIdGenerator idGenerator;
    private final MallOutboxPort outboxPort;
    private final ProductReviewRepository repository = new ProductReviewRepository();
    private final OrderRepository orderRepository = new OrderRepository();

    public DefaultProductReviewService(Pool pool, MerchantScopePolicy scopePolicy, BizIdGenerator idGenerator) {
        this(pool, scopePolicy, idGenerator, null);
    }

    public DefaultProductReviewService(Pool pool, MerchantScopePolicy scopePolicy, BizIdGenerator idGenerator,
                                       MallOutboxPort outboxPort) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.merchantGuard = new SqlMerchantGuard(Objects.requireNonNull(scopePolicy, "scopePolicy"));
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
        this.outboxPort = outboxPort;
    }

    @Override
    public Future<ProductReview> createOrderReview(MallScope scope, long memberId, CreateReviewCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(command != null, "command", "command is required");
            String orderNo = requireNonBlank(command.orderNo(), "orderNo", 64);
            require(command.orderItemId() > 0, "orderItemId", "orderItemId must be positive");
            require(command.rating() >= 1 && command.rating() <= 5, "rating", "rating must be between 1 and 5");
            String content = normalizeContent(command.content());
            List<String> images = normalizeImages(command.images());
            String tenantId = scope.tenantId();
            String reviewNo = idGenerator.nextId("REV");

            return pool.withTransaction(conn -> orderRepository.lockOrderByNo(conn, tenantId, orderNo)
                    .compose(order -> {
                        if (order == null || order.memberId() != memberId) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.ORDER_NOT_FOUND, "orderNo", "Order not found: " + orderNo));
                        }
                        if (order.status() != OrderStatus.COMPLETED) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.REVIEW_NOT_ALLOWED, "status",
                                    "Only COMPLETED orders can be reviewed"));
                        }
                        return orderRepository.lockItemsByOrderId(conn, tenantId, order.id()).compose(items -> {
                            OrderItem matched = items.stream()
                                    .filter(item -> item.id() == command.orderItemId())
                                    .findFirst()
                                    .orElse(null);
                            if (matched == null) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.INVALID_ARGUMENT, "orderItemId",
                                        "Order item does not belong to order " + orderNo));
                            }
                            if (matched.refundedQty() >= matched.quantity()) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.REVIEW_NOT_ALLOWED, "orderItemId",
                                        "Fully refunded order item cannot be reviewed"));
                            }
                            return repository.insert(conn, tenantId, reviewNo, order.id(), order.orderNo(),
                                    matched.id(), memberId, order.merchantId(), matched.spuId(), matched.skuId(),
                                    command.rating(), content, images, command.anonymous(), false)
                                    .compose(created -> ProductSearchSyncPublisher.publish(
                                            outboxPort, conn, tenantId, matched.spuId()).map(created));
                        });
                    }))
                    .recover(cause -> {
                        if (duplicateConstraint(cause, "uk_mall_review_order_item")) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.REVIEW_ALREADY_EXISTS, "orderItemId",
                                    "Order item has already been reviewed"));
                        }
                        if (duplicate(cause)) {
                            return Future.failedFuture(new MallException(MallErrorCode.CONFLICT, cause.getMessage()));
                        }
                        return Future.failedFuture(cause);
                    });
        });
    }

    @Override
    public Future<PageResult<ProductReview>> listMemberReviews(MallScope scope, long memberId, String orderNo,
                                                               int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            return repository.listByMember(pool, scope.tenantId(), memberId, orderNo, page, pageSize);
        });
    }

    @Override
    public Future<StoreReviewPage> listStoreSpuReviews(MallScope scope, long spuId, Integer rating,
                                                       int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(spuId > 0, "spuId", "spuId must be positive");
            if (rating != null) {
                require(rating >= 1 && rating <= 5, "rating", "rating must be between 1 and 5");
            }
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            String tenantId = scope.tenantId();
            return Future.all(
                            repository.summarizeForStorefront(pool, tenantId, spuId),
                            repository.listForStorefront(pool, tenantId, spuId, rating, page, pageSize))
                    .map(all -> {
                        var summary = (io.ledgermall.core.model.ReviewSummary) all.resultAt(0);
                        PageResult<ProductReview> reviews = all.resultAt(1);
                        return new StoreReviewPage(summary, reviews.items(), reviews.total(),
                                reviews.page(), reviews.pageSize());
                    });
        });
    }

    @Override
    public Future<PageResult<ProductReview>> listAdminReviews(MallScope scope, Long spuId, Long merchantId,
                                                              ReviewStatus status, int page, int pageSize) {
        return listAdminReviews(scope, spuId, merchantId, status, null, null, null, null, page, pageSize);
    }

    @Override
    public Future<PageResult<ProductReview>> listAdminReviews(MallScope scope, Long spuId, Long merchantId,
                                                              ReviewStatus status, Integer rating, Boolean replied,
                                                              java.time.Instant from, java.time.Instant to,
                                                              int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            if (rating != null) {
                require(rating >= 1 && rating <= 5, "rating", "rating must be between 1 and 5");
            }
            if (from != null && to != null && from.isAfter(to)) {
                require(false, "from", "from must not be after to");
            }
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            return merchantGuard.merchantFilter(scope, "r.merchant_id").compose(filter -> {
                if (merchantId != null && !filter.sqlFragment().isEmpty()) {
                    long scopedId = ((Number) filter.params().getFirst()).longValue();
                    if (scopedId != merchantId) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.MERCHANT_SCOPE_DENIED,
                                "Cannot query reviews for another merchant: " + merchantId));
                    }
                }
                return repository.listAdmin(pool, scope.tenantId(), filter, spuId, merchantId, status,
                        rating, replied, from, to, page, pageSize);
            });
        });
    }

    @Override
    public Future<ProductReview> replyReview(MallScope scope, String reviewNo, String reply) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normReviewNo = requireNonBlank(reviewNo, "reviewNo", 64);
            String normReply = requireNonBlank(reply, "reply", 1000);
            String tenantId = scope.tenantId();
            return pool.withTransaction(conn -> repository.lockRawByReviewNo(conn, tenantId, normReviewNo)
                    .compose(row -> {
                        if (row == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.REVIEW_NOT_FOUND, "reviewNo", "Review not found: " + normReviewNo));
                        }
                        long id = row.getLong("id");
                        long merchantId = row.getLong("merchant_id");
                        return merchantGuard.assertWriteAllowed(scope, merchantId)
                                .compose(ignored -> repository.updateReply(
                                        conn, tenantId, id, normReply, scope.operatorId()))
                                .compose(ignored -> repository.findById(conn, tenantId, id, false));
                    }));
        });
    }

    @Override
    public Future<ProductReview> updateReviewStatus(MallScope scope, String reviewNo, ReviewStatus status) {
        return checked(() -> {
            require(scope != null && scope.isAdminPlatform(), "scope", "Admin scope is required");
            String normReviewNo = requireNonBlank(reviewNo, "reviewNo", 64);
            require(status != null, "status", "status is required");
            String tenantId = scope.tenantId();
            return pool.withTransaction(conn -> repository.lockRawByReviewNo(conn, tenantId, normReviewNo)
                    .compose(row -> {
                        if (row == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.REVIEW_NOT_FOUND, "reviewNo", "Review not found: " + normReviewNo));
                        }
                        long id = row.getLong("id");
                        long merchantId = row.getLong("merchant_id");
                        return merchantGuard.assertWriteAllowed(scope, merchantId)
                                .compose(ignored -> repository.updateStatus(conn, tenantId, id, status))
                                .compose(ignored -> repository.findById(conn, tenantId, id, false))
                                .compose(updated -> ProductSearchSyncPublisher.publish(
                                        outboxPort, conn, tenantId, updated.spuId()).map(updated));
                    }));
        });
    }

    @Override
    public Future<Integer> autoReviewCompletedOrder(MallScope scope, String orderNo) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            String normOrderNo = requireNonBlank(orderNo, "orderNo", 64);
            String tenantId = scope.tenantId();
            return pool.withTransaction(conn -> orderRepository.lockOrderByNo(conn, tenantId, normOrderNo)
                    .compose(order -> {
                        if (order == null || order.status() != OrderStatus.COMPLETED) {
                            return Future.succeededFuture(0);
                        }
                        return orderRepository.lockItemsByOrderId(conn, tenantId, order.id())
                                .compose(items -> insertMissingAutoReviews(conn, tenantId, order, items));
                    }));
        });
    }

    private Future<Integer> insertMissingAutoReviews(io.vertx.sqlclient.SqlConnection conn, String tenantId,
                                                     MallOrder order, List<OrderItem> items) {
        var counter = new int[]{0};
        Future<Void> chain = Future.succeededFuture();
        for (OrderItem item : items) {
            if (item.refundedQty() >= item.quantity()) {
                continue;
            }
            String reviewNo = idGenerator.nextId("REV");
            chain = chain.compose(ignored -> repository.insertAutoIgnore(
                            conn, tenantId, reviewNo, order.id(), order.orderNo(),
                            item.id(), order.memberId(), order.merchantId(), item.spuId(), item.skuId())
                    .compose(inserted -> {
                        if (Boolean.TRUE.equals(inserted)) {
                            counter[0]++;
                            return ProductSearchSyncPublisher.publish(outboxPort, conn, tenantId, item.spuId());
                        }
                        return Future.<Void>succeededFuture();
                    }));
        }
        return chain.map(ignored -> counter[0]);
    }

    private static String normalizeContent(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.strip();
        require(trimmed.codePointCount(0, trimmed.length()) <= 1000,
                "content", "content exceeds 1000 characters");
        return trimmed;
    }

    private static List<String> normalizeImages(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        require(raw.size() <= MAX_IMAGES, "images", "At most " + MAX_IMAGES + " images allowed");
        var out = new ArrayList<String>(raw.size());
        for (String img : raw) {
            String url = requireNonBlank(img, "images", 512);
            out.add(url);
        }
        return List.copyOf(out);
    }
}
