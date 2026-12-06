package io.ledgermall.core.service;

import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.ShippingChargeType;
import io.ledgermall.core.model.ShippingTemplate;
import io.ledgermall.core.model.ShippingTemplateDetail;
import io.ledgermall.core.model.ShippingTemplateRule;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure shipping fee calculation engine grouping physical items by shipping template,
 * matching regional rules with DEFAULT fallback, applying free-shipping thresholds,
 * and ceiling-rounding extra steps.
 */
public final class ShippingFeeCalculator {
    public static final String DEFAULT_REGION = "DEFAULT";

    private ShippingFeeCalculator() {}

    public record ShippingLine(ItemType itemType, Long shippingTemplateId, long lineSubtotalCents,
                               int quantity, int weightGrams) {}

    public static long calculate(List<ShippingLine> lines,
                                 Map<Long, ShippingTemplateDetail> templatesById,
                                 String receiverRegionCode) {
        List<String> candidates = (receiverRegionCode == null || receiverRegionCode.isBlank())
                ? List.of()
                : List.of(receiverRegionCode.strip());
        return calculateWithCandidates(lines, templatesById, candidates);
    }

    public static long calculateWithCandidates(List<ShippingLine> lines,
                                               Map<Long, ShippingTemplateDetail> templatesById,
                                               List<String> candidateRegionCodes) {
        if (lines == null || lines.isEmpty()) {
            return 0L;
        }
        List<String> targets = new ArrayList<>();
        if (candidateRegionCodes != null) {
            for (String code : candidateRegionCodes) {
                if (code != null && !code.isBlank()) {
                    String trimmed = code.strip();
                    if (!targets.contains(trimmed)) {
                        targets.add(trimmed);
                    }
                }
            }
        }
        if (targets.isEmpty()) {
            targets.add(DEFAULT_REGION);
        }

        var grouped = new LinkedHashMap<Long, List<ShippingLine>>();
        for (ShippingLine line : lines) {
            if (line == null || line.itemType() != ItemType.PHYSICAL || line.shippingTemplateId() == null) {
                continue;
            }
            grouped.computeIfAbsent(line.shippingTemplateId(), ignored -> new ArrayList<>()).add(line);
        }
        if (grouped.isEmpty()) {
            return 0L;
        }

        long totalShippingCents = 0L;
        for (Map.Entry<Long, List<ShippingLine>> entry : grouped.entrySet()) {
            long templateId = entry.getKey();
            ShippingTemplateDetail detail = templatesById == null ? null : templatesById.get(templateId);
            if (detail == null) {
                throw new MallException(MallErrorCode.SHIPPING_TEMPLATE_NOT_FOUND, "shippingTemplateId",
                        "Shipping template not found: " + templateId);
            }
            long fee = calculateForTemplateGroup(detail, entry.getValue(), targets);
            totalShippingCents = Math.addExact(totalShippingCents, fee);
        }
        return totalShippingCents;
    }

    private static long calculateForTemplateGroup(ShippingTemplateDetail detail,
                                                  List<ShippingLine> groupLines,
                                                  List<String> targetRegions) {
        ShippingTemplate template = detail.template();
        if (template.chargeType() == ShippingChargeType.FREE) {
            return 0L;
        }
        long groupGoodsCents = 0L;
        long totalQty = 0L;
        long totalWeightGrams = 0L;
        for (ShippingLine line : groupLines) {
            groupGoodsCents = Math.addExact(groupGoodsCents, line.lineSubtotalCents());
            totalQty = Math.addExact(totalQty, line.quantity());
            totalWeightGrams = Math.addExact(totalWeightGrams,
                    Math.multiplyExact((long) line.weightGrams(), (long) line.quantity()));
        }
        if (template.freeThresholdCents() > 0L && groupGoodsCents >= template.freeThresholdCents()) {
            return 0L;
        }

        ShippingTemplateRule rule = matchRule(detail.rules(), targetRegions);
        return switch (template.chargeType()) {
            case FREE -> 0L;
            case FLAT -> rule.firstFeeCents();
            case BY_QTY -> calculateTieredFee(totalQty, rule);
            case BY_WEIGHT -> calculateTieredFee(totalWeightGrams, rule);
        };
    }

    private static ShippingTemplateRule matchRule(List<ShippingTemplateRule> rules, List<String> targetRegions) {
        for (String targetRegion : targetRegions) {
            for (ShippingTemplateRule rule : rules) {
                if (targetRegion.equals(rule.regionCode())) {
                    return rule;
                }
            }
        }
        ShippingTemplateRule defaultRule = null;
        for (ShippingTemplateRule rule : rules) {
            if (DEFAULT_REGION.equals(rule.regionCode())) {
                defaultRule = rule;
                break;
            }
        }
        if (defaultRule == null) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "rules",
                    "Shipping template is missing DEFAULT region rule");
        }
        return defaultRule;
    }

    private static long calculateTieredFee(long totalUnits, ShippingTemplateRule rule) {
        if (totalUnits <= 0L) {
            return 0L;
        }
        if (totalUnits <= rule.firstUnit()) {
            return rule.firstFeeCents();
        }
        long excess = totalUnits - rule.firstUnit();
        long extraSteps = (excess + rule.extraUnit() - 1L) / rule.extraUnit();
        return Math.addExact(rule.firstFeeCents(), Math.multiplyExact(extraSteps, rule.extraFeeCents()));
    }
}
