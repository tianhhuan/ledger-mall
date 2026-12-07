package io.ledgermall.core.internal;

import io.ledgermall.core.spi.NotificationChannelSender.NotificationDispatchCommand;
import io.vertx.core.json.JsonObject;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders {@code {{placeholder}}} notification templates from domain dispatch commands and extra variables.
 */
public final class NotificationTemplateRenderer {

    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\{\\{\\s*([a-zA-Z0-9_.-]+)\\s*}}");

    private NotificationTemplateRenderer() {
    }

    public static String render(String template, NotificationDispatchCommand command, Map<String, Object> extraVars) {
        if (template == null || template.isEmpty()) {
            return "";
        }
        Map<String, String> vars = buildVariables(command, extraVars);
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(template);
        StringBuilder sb = new StringBuilder(template.length());
        while (matcher.find()) {
            String key = matcher.group(1);
            String val = vars.getOrDefault(key, "");
            matcher.appendReplacement(sb, Matcher.quoteReplacement(val));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    public static Map<String, String> buildVariables(
            NotificationDispatchCommand command, Map<String, Object> extraVars) {
        Map<String, String> vars = new HashMap<>();
        if (command != null) {
            putIfNonNull(vars, "tenantId", command.tenantId());
            putIfNonNull(vars, "recipientRealm", command.recipientRealm());
            vars.put("recipientId", Long.toUnsignedString(command.recipientId()));
            putIfNonNull(vars, "eventType", command.eventType());
            putIfNonNull(vars, "bizNo", command.bizNo());
            putIfNonNull(vars, "title", command.title());
            putIfNonNull(vars, "content", command.content());
            JsonObject payload = command.payloadJson();
            if (payload != null) {
                for (String key : payload.fieldNames()) {
                    Object value = payload.getValue(key);
                    if (value != null) {
                        vars.put(key, String.valueOf(value));
                    }
                }
                addYuanAlias(vars, payload, "amountCents", "amountYuan");
                addYuanAlias(vars, payload, "payAmountCents", "payAmountYuan");
                addYuanAlias(vars, payload, "refundAmountCents", "refundAmountYuan");
                if (!vars.containsKey("amountYuan")) {
                    if (vars.containsKey("payAmountYuan")) {
                        vars.put("amountYuan", vars.get("payAmountYuan"));
                    } else if (vars.containsKey("refundAmountYuan")) {
                        vars.put("amountYuan", vars.get("refundAmountYuan"));
                    }
                }
            }
        }
        if (extraVars != null) {
            for (Map.Entry<String, Object> entry : extraVars.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    vars.put(entry.getKey(), String.valueOf(entry.getValue()));
                }
            }
        }
        return vars;
    }

    private static void addYuanAlias(Map<String, String> vars, JsonObject payload, String centsKey, String yuanKey) {
        Object raw = payload.getValue(centsKey);
        if (raw instanceof Number num) {
            vars.put(yuanKey, BigDecimal.valueOf(num.longValue())
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP)
                    .toPlainString());
        }
    }

    private static void putIfNonNull(Map<String, String> vars, String key, String value) {
        if (value != null) {
            vars.put(key, value);
        }
    }
}
