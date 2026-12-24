package io.ledgermall.b2c;

import io.ledgermall.b2c.B2cLoyaltyModels.AdjustPointsResult;
import io.ledgermall.b2c.B2cLoyaltyModels.CheckinCalendarDay;
import io.ledgermall.b2c.B2cLoyaltyModels.CheckinRecord;
import io.ledgermall.b2c.B2cLoyaltyModels.CheckinResultView;
import io.ledgermall.b2c.B2cLoyaltyModels.CheckinRule;
import io.ledgermall.b2c.B2cLoyaltyModels.CheckinStatusView;
import io.ledgermall.b2c.B2cLoyaltyModels.LoyaltyProfileView;
import io.ledgermall.b2c.B2cLoyaltyModels.MemberLoyaltyAccount;
import io.ledgermall.b2c.B2cLoyaltyModels.MemberTier;
import io.ledgermall.b2c.B2cLoyaltyModels.PointsLedgerEntry;
import io.ledgermall.b2c.B2cLoyaltyModels.RedeemCouponResult;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.UserCoupon;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.Function;

final class B2cJson {
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);

    private B2cJson() {}

    static JsonObject tier(MemberTier tier) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(tier.id()))
                .put("tierCode", tier.tierCode())
                .put("tierName", tier.tierName())
                .put("minGrowthValue", tier.minGrowthValue())
                .put("pointsRateBps", tier.pointsRateBps())
                .put("sortOrder", tier.sortOrder())
                .put("status", tier.status())
                .put("createdAt", utc(tier.createdAt()))
                .put("updatedAt", utc(tier.updatedAt()));
    }

    static JsonObject tierList(List<MemberTier> tiers) {
        var arr = new JsonArray();
        for (MemberTier t : tiers) {
            arr.add(tier(t));
        }
        return new JsonObject().put("items", arr);
    }

    static JsonObject account(MemberLoyaltyAccount acc) {
        return new JsonObject()
                .put("memberId", Long.toUnsignedString(acc.memberId()))
                .put("tierCode", acc.tierCode())
                .put("growthValue", acc.growthValue())
                .put("pointsBalance", acc.pointsBalance())
                .put("lifetimePointsEarned", acc.lifetimePointsEarned())
                .put("lifetimePointsSpent", acc.lifetimePointsSpent())
                .put("version", acc.version())
                .put("createdAt", utc(acc.createdAt()))
                .put("updatedAt", utc(acc.updatedAt()));
    }

    static JsonObject loyaltyProfile(LoyaltyProfileView view) {
        var json = new JsonObject().put("account", account(view.account()));
        if (view.currentTier() != null) {
            json.put("currentTier", tier(view.currentTier()));
        }
        if (view.nextTier() != null) {
            json.put("nextTier", tier(view.nextTier()));
        }
        return json;
    }

    static JsonObject pointsLedger(PointsLedgerEntry entry) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(entry.id()))
                .put("memberId", Long.toUnsignedString(entry.memberId()))
                .put("changeType", entry.changeType())
                .put("deltaPoints", entry.deltaPoints())
                .put("balanceAfter", entry.balanceAfter())
                .put("growthDelta", entry.growthDelta())
                .put("idempotencyKey", entry.idempotencyKey())
                .put("createdAt", utc(entry.createdAt()));
        if (entry.refType() != null) {
            json.put("refType", entry.refType());
        }
        if (entry.refId() != null) {
            json.put("refId", entry.refId());
        }
        if (entry.remark() != null) {
            json.put("remark", entry.remark());
        }
        return json;
    }

    static JsonObject pointsLedgerPage(PageResult<PointsLedgerEntry> page) {
        return page(page, B2cJson::pointsLedger);
    }

    static JsonObject userCoupon(UserCoupon coupon) {
        if (coupon == null) {
            return null;
        }
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(coupon.id()))
                .put("couponNo", coupon.couponNo())
                .put("templateId", Long.toUnsignedString(coupon.templateId()))
                .put("memberId", Long.toUnsignedString(coupon.memberId()))
                .put("merchantId", Long.toUnsignedString(coupon.merchantId()))
                .put("templateName", coupon.templateName())
                .put("discountType", coupon.discountType().name())
                .put("thresholdCents", coupon.thresholdCents())
                .put("discountValue", coupon.discountValue())
                .put("status", coupon.status().name())
                .put("validFrom", utc(coupon.validFrom()))
                .put("validTo", utc(coupon.validTo()));
        return json;
    }

    static JsonObject redeemResult(RedeemCouponResult result) {
        var json = new JsonObject()
                .put("account", account(result.account()))
                .put("ledgerEntry", pointsLedger(result.ledgerEntry()))
                .put("idempotentReplay", result.idempotentReplay());
        if (result.coupon() != null) {
            json.put("coupon", userCoupon(result.coupon()));
        }
        return json;
    }

    static JsonObject adjustResult(AdjustPointsResult result) {
        return new JsonObject()
                .put("account", account(result.account()))
                .put("ledgerEntry", pointsLedger(result.ledgerEntry()))
                .put("idempotentReplay", result.idempotentReplay());
    }

    static JsonObject checkinRule(CheckinRule rule) {
        var json = new JsonObject()
                .put("id", Long.toUnsignedString(rule.id()))
                .put("tenantId", rule.tenantId())
                .put("timezone", rule.timezone())
                .put("basePoints", rule.basePoints())
                .put("cycleDays", rule.cycleDays())
                .put("cycleBonusPoints", rule.cycleBonusPoints())
                .put("effectiveFrom", utc(rule.effectiveFrom()))
                .put("status", rule.status())
                .put("version", rule.version())
                .put("createdBy", rule.createdBy() == null ? null : Long.toUnsignedString(rule.createdBy()))
                .put("createdAt", utc(rule.createdAt()))
                .put("updatedAt", utc(rule.updatedAt()));
        return json;
    }

    static JsonObject checkinRuleList(List<CheckinRule> rules) {
        var items = new JsonArray();
        for (CheckinRule r : rules) items.add(checkinRule(r));
        return new JsonObject().put("items", items);
    }

    static JsonObject checkinRecord(CheckinRecord record) {
        return new JsonObject()
                .put("id", Long.toUnsignedString(record.id()))
                .put("businessDate", record.businessDate().toString())
                .put("timezone", record.timezone())
                .put("ruleId", Long.toUnsignedString(record.ruleId()))
                .put("cycleDay", record.cycleDay())
                .put("streakDays", record.streakDays())
                .put("basePoints", record.basePoints())
                .put("bonusPoints", record.bonusPoints())
                .put("totalPoints", record.totalPoints())
                .put("createdAt", utc(record.createdAt()));
    }

    static JsonObject checkinRecordPage(PageResult<CheckinRecord> page) {
        return page(page, B2cJson::checkinRecord);
    }

    static JsonObject checkinCalendarDay(CheckinCalendarDay day) {
        return new JsonObject()
                .put("businessDate", day.businessDate().toString())
                .put("checkedIn", day.checkedIn())
                .put("points", day.points())
                .put("cycleDay", day.cycleDay())
                .put("isToday", day.isToday());
    }

    static JsonObject checkinStatus(CheckinStatusView view) {
        var calendar = new JsonArray();
        for (CheckinCalendarDay day : view.calendar()) calendar.add(checkinCalendarDay(day));
        var json = new JsonObject()
                .put("configured", view.configured())
                .put("todayBusinessDate", view.todayBusinessDate().toString())
                .put("timezone", view.timezone())
                .put("checkedInToday", view.checkedInToday())
                .put("currentStreakDays", view.currentStreakDays())
                .put("nextCycleDay", view.nextCycleDay())
                .put("todayBasePoints", view.todayBasePoints())
                .put("todayBonusPoints", view.todayBonusPoints())
                .put("calendar", calendar);
        if (view.currentRule() != null) json.put("currentRule", checkinRule(view.currentRule()));
        return json;
    }

    static JsonObject checkinResult(CheckinResultView result) {
        return new JsonObject()
                .put("record", checkinRecord(result.record()))
                .put("account", account(result.account()))
                .put("ledgerEntry", pointsLedger(result.ledgerEntry()))
                .put("idempotentReplay", result.idempotentReplay())
                .put("status", checkinStatus(result.status()));
    }

    private static <T> JsonObject page(PageResult<T> page, Function<T, JsonObject> mapper) {
        var items = new JsonArray();
        for (T item : page.items()) {
            items.add(mapper.apply(item));
        }
        return new JsonObject()
                .put("items", items)
                .put("total", page.total())
                .put("page", page.page())
                .put("pageSize", page.pageSize());
    }

    static String utc(Instant instant) {
        return UTC_MILLIS.format(instant.truncatedTo(ChronoUnit.MILLIS));
    }
}
