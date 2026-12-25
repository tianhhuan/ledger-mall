package io.ledgermall.core.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Phase H4 operational analytics models. All amounts are integer cents, all timestamps are UTC.
 * Daily aggregate rows are keyed by tenant + merchant (0 = platform consolidated row) + UTC business date.
 */
public final class AnalyticsModels {
    private AnalyticsModels() {}

    public enum ClientEventType {
        PRODUCT_VIEW,
        ADD_TO_CART,
        CHECKOUT_START
    }

    public record RecordEventCommand(
            String eventId,
            ClientEventType eventType,
            String visitorId,
            Long spuId,
            Long skuId,
            Instant occurredAt) {}

    public record RecordEventResult(
            String eventId,
            ClientEventType eventType,
            boolean duplicate,
            String merchantId,
            Instant occurredAt,
            Instant receivedAt) {
        public RecordEventResult {
            Objects.requireNonNull(eventId, "eventId");
            Objects.requireNonNull(eventType, "eventType");
            Objects.requireNonNull(merchantId, "merchantId");
            Objects.requireNonNull(occurredAt, "occurredAt");
            Objects.requireNonNull(receivedAt, "receivedAt");
        }
    }

    public record DailyPoint(
            String date,
            long paidGmvCents,
            long paidOrderCount,
            long itemPayableCents,
            long paidMemberCount,
            long repeatMemberCount,
            long refundTotalCents,
            long refundCount,
            long netTurnoverCents,
            long couponIssuedCount,
            long couponUsedCount,
            long groupCreatedCount,
            long groupSucceededCount,
            long groupFailedCount,
            long productViewVisitors,
            long addToCartVisitors,
            long checkoutVisitors,
            long paidVisitors) {
        public DailyPoint {
            Objects.requireNonNull(date, "date");
        }
    }

    public record MemberRankItem(
            long memberId,
            String nickname,
            long paidOrderCount,
            long paidGmvCents,
            long refundTotalCents,
            long netSpendCents,
            boolean repeatPurchaser) {
        public MemberRankItem {
            Objects.requireNonNull(nickname, "nickname");
        }
    }

    public record CouponRankItem(
            long templateId,
            String templateName,
            long issuedCount,
            long usedCount,
            long redemptionRateBps) {
        public CouponRankItem {
            Objects.requireNonNull(templateName, "templateName");
        }
    }

    public record GroupBuyRankItem(
            long activityId,
            String activityTitle,
            long createdGroups,
            long succeededGroups,
            long failedGroups,
            long successRateBps) {
        public GroupBuyRankItem {
            Objects.requireNonNull(activityTitle, "activityTitle");
        }
    }

    public record Funnel(
            long productViewVisitors,
            long addToCartVisitors,
            long checkoutVisitors,
            long paidVisitors,
            long viewToCartRateBps,
            long cartToCheckoutRateBps,
            long checkoutToPaidRateBps,
            long viewToPaidRateBps) {}

    public record Report(
            Instant from,
            Instant to,
            Long merchantId,
            Instant dataUpdatedAt,
            long paidGmvCents,
            long paidOrderCount,
            long itemPayableCents,
            long refundTotalCents,
            long refundCount,
            long netTurnoverCents,
            long paidMemberCount,
            long repeatMemberCount,
            long repeatPurchaseRateBps,
            long couponIssuedCount,
            long couponUsedCount,
            long couponRedemptionRateBps,
            long groupCreatedCount,
            long groupSucceededCount,
            long groupFailedCount,
            long groupSuccessRateBps,
            List<DailyPoint> daily,
            List<ProductSalesRankItem> productRanking,
            List<MemberRankItem> memberRanking,
            List<CouponRankItem> couponRanking,
            List<GroupBuyRankItem> groupBuyRanking,
            Funnel funnel) {
        public Report {
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            Objects.requireNonNull(dataUpdatedAt, "dataUpdatedAt");
            daily = daily == null ? List.of() : List.copyOf(daily);
            productRanking = productRanking == null ? List.of() : List.copyOf(productRanking);
            memberRanking = memberRanking == null ? List.of() : List.copyOf(memberRanking);
            couponRanking = couponRanking == null ? List.of() : List.copyOf(couponRanking);
            groupBuyRanking = groupBuyRanking == null ? List.of() : List.copyOf(groupBuyRanking);
            funnel = Objects.requireNonNull(funnel, "funnel");
        }
    }

    public record RecomputeResult(
            Instant from,
            Instant to,
            Long merchantId,
            int recomputedRows,
            Instant dataUpdatedAt) {
        public RecomputeResult {
            Objects.requireNonNull(from, "from");
            Objects.requireNonNull(to, "to");
            Objects.requireNonNull(dataUpdatedAt, "dataUpdatedAt");
        }
    }
}
