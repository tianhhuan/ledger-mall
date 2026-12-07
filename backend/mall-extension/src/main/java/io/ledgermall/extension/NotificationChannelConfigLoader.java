package io.ledgermall.extension;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;

/**
 * Loads external notification channel credentials strictly from runtime settings / environment / read-only files.
 * Secrets, tokens, and webhook URLs are never persisted in the database or returned to frontend clients.
 */
public final class NotificationChannelConfigLoader {

    private NotificationChannelConfigLoader() {
    }

    public static NotificationChannelsConfig load(Function<String, String> lookup) {
        Objects.requireNonNull(lookup, "lookup");
        return new NotificationChannelsConfig(
                loadSmsConfig(lookup),
                loadEmailConfig(lookup),
                loadWebhookConfig(lookup));
    }

    public static SmsConfig loadSmsConfig(Function<String, String> lookup) {
        String provider = normalizeUpper(lookup.apply("APP_MODULE_MALL_SMS_PROVIDER"), "MOCK");
        String endpoint = trimOrNull(lookup.apply("APP_MODULE_MALL_SMS_ENDPOINT"));
        String accessKeyId = resolveSecret(
                lookup.apply("APP_MODULE_MALL_SMS_ACCESS_KEY_ID_PATH"),
                lookup.apply("APP_MODULE_MALL_SMS_ACCESS_KEY_ID"));
        String accessKeySecret = resolveSecret(
                lookup.apply("APP_MODULE_MALL_SMS_ACCESS_KEY_SECRET_PATH"),
                lookup.apply("APP_MODULE_MALL_SMS_ACCESS_KEY_SECRET"));
        String signName = trimOrNull(lookup.apply("APP_MODULE_MALL_SMS_SIGN_NAME"));
        int timeoutMs = parseTimeoutMs(lookup.apply("APP_MODULE_MALL_SMS_TIMEOUT_MS"), 5_000);
        return new SmsConfig(provider, endpoint, accessKeyId, accessKeySecret,
                signName == null ? "LedgerMall" : signName, timeoutMs);
    }

    public static EmailConfig loadEmailConfig(Function<String, String> lookup) {
        String provider = normalizeUpper(lookup.apply("APP_MODULE_MALL_EMAIL_PROVIDER"), "MOCK");
        String smtpHost = trimOrNull(lookup.apply("APP_MODULE_MALL_EMAIL_SMTP_HOST"));
        int smtpPort = parsePort(lookup.apply("APP_MODULE_MALL_EMAIL_SMTP_PORT"), 587);
        String username = trimOrNull(lookup.apply("APP_MODULE_MALL_EMAIL_SMTP_USERNAME"));
        String password = resolveSecret(
                lookup.apply("APP_MODULE_MALL_EMAIL_SMTP_PASSWORD_PATH"),
                lookup.apply("APP_MODULE_MALL_EMAIL_SMTP_PASSWORD"));
        String fromAddress = trimOrNull(lookup.apply("APP_MODULE_MALL_EMAIL_FROM"));
        int timeoutMs = parseTimeoutMs(lookup.apply("APP_MODULE_MALL_EMAIL_TIMEOUT_MS"), 5_000);
        return new EmailConfig(provider, smtpHost, smtpPort, username, password,
                fromAddress == null ? "noreply@ledgermall.local" : fromAddress, timeoutMs);
    }

    public static WebhookConfig loadWebhookConfig(Function<String, String> lookup) {
        String provider = normalizeUpper(lookup.apply("APP_MODULE_MALL_WEBHOOK_PROVIDER"), "MOCK");
        String webhookUrl = resolveSecret(
                lookup.apply("APP_MODULE_MALL_WEBHOOK_URL_PATH"),
                lookup.apply("APP_MODULE_MALL_WEBHOOK_URL"));
        String secret = resolveSecret(
                lookup.apply("APP_MODULE_MALL_WEBHOOK_SECRET_PATH"),
                lookup.apply("APP_MODULE_MALL_WEBHOOK_SECRET"));
        int timeoutMs = parseTimeoutMs(lookup.apply("APP_MODULE_MALL_WEBHOOK_TIMEOUT_MS"), 5_000);
        return new WebhookConfig(provider, webhookUrl, secret, timeoutMs);
    }

    public static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return null;
        }
        String trimmed = phone.trim();
        if (trimmed.length() <= 4) {
            return "****";
        }
        if (trimmed.length() <= 7) {
            return trimmed.substring(0, 2) + "****";
        }
        return trimmed.substring(0, 3) + "****" + trimmed.substring(trimmed.length() - 4);
    }

    public static String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        String trimmed = email.trim();
        int at = trimmed.indexOf('@');
        if (at <= 0) {
            return "***";
        }
        String local = trimmed.substring(0, at);
        String domain = trimmed.substring(at);
        return local.charAt(0) + "***" + domain;
    }

    public static String maskEndpoint(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme() == null ? "https" : uri.getScheme();
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return "***";
            }
            int port = uri.getPort();
            return port > 0
                    ? scheme + "://" + host + ":" + port + "/***"
                    : scheme + "://" + host + "/***";
        } catch (IllegalArgumentException ex) {
            return "***";
        }
    }

    private static String resolveSecret(String filePath, String inlineValue) {
        String path = trimOrNull(filePath);
        if (path != null) {
            try {
                return trimOrNull(Files.readString(Path.of(path), StandardCharsets.UTF_8));
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to read secret file: " + path, ex);
            }
        }
        return trimOrNull(inlineValue);
    }

    private static String normalizeUpper(String raw, String fallback) {
        String trimmed = trimOrNull(raw);
        return trimmed == null ? fallback : trimmed.toUpperCase(Locale.ROOT);
    }

    private static int parseTimeoutMs(String raw, int fallback) {
        String trimmed = trimOrNull(raw);
        if (trimmed == null) {
            return fallback;
        }
        try {
            int val = Integer.parseInt(trimmed);
            return val > 0 ? Math.min(val, 30_000) : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static int parsePort(String raw, int fallback) {
        String trimmed = trimOrNull(raw);
        if (trimmed == null) {
            return fallback;
        }
        try {
            int val = Integer.parseInt(trimmed);
            return (val >= 1 && val <= 65535) ? val : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static String trimOrNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    public record NotificationChannelsConfig(
            SmsConfig sms,
            EmailConfig email,
            WebhookConfig webhook
    ) {
    }

    public record SmsConfig(
            String provider,
            String endpoint,
            String accessKeyId,
            String accessKeySecret,
            String signName,
            int timeoutMs
    ) {
        public boolean isSandboxMode() {
            return "MOCK".equals(provider);
        }

        public boolean isConfigured() {
            return isSandboxMode() || (endpoint != null && accessKeyId != null && accessKeySecret != null);
        }
    }

    public record EmailConfig(
            String provider,
            String smtpHost,
            int smtpPort,
            String username,
            String password,
            String fromAddress,
            int timeoutMs
    ) {
        public boolean isSandboxMode() {
            return "MOCK".equals(provider);
        }

        public boolean isConfigured() {
            return isSandboxMode() || smtpHost != null;
        }
    }

    public record WebhookConfig(
            String provider,
            String webhookUrl,
            String secret,
            int timeoutMs
    ) {
        public boolean isSandboxMode() {
            return "MOCK".equals(provider);
        }

        public boolean isConfigured() {
            return isSandboxMode() || webhookUrl != null;
        }
    }
}
