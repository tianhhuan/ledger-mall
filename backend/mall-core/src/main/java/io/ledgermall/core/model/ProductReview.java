package io.ledgermall.core.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Product review bound 1-to-1 to an order item ({@code order_item_id}).
 */
public record ProductReview(
        long id,
        String tenantId,
        String reviewNo,
        long orderId,
        String orderNo,
        long orderItemId,
        long memberId,
        String memberNickname,
        String memberAvatarUrl,
        long merchantId,
        long spuId,
        String spuTitle,
        long skuId,
        String skuName,
        int rating,
        String content,
        List<String> images,
        boolean anonymous,
        boolean auto,
        ReviewStatus status,
        String merchantReply,
        Long repliedBy,
        Instant repliedAt,
        long version,
        Instant createdAt,
        Instant updatedAt) {
    public ProductReview {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(reviewNo, "reviewNo");
        Objects.requireNonNull(orderNo, "orderNo");
        Objects.requireNonNull(memberNickname, "memberNickname");
        Objects.requireNonNull(skuName, "skuName");
        content = content == null ? "" : content;
        images = images == null ? List.of() : List.copyOf(images);
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
