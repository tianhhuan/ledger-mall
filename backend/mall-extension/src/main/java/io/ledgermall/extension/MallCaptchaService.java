package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Redis;
import io.vertx.redis.client.Request;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Lightweight SVG graphic captcha issuer and one-time Redis-backed verifier.
 * All Redis keys are strictly prefixed with {@code REDIS_KEY_PREFIX}.
 */
public final class MallCaptchaService {
    private static final char[] CHARS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ".toCharArray();
    private static final String[] COLORS = {"#1e293b", "#0f766e", "#1d4ed8", "#7c2d12", "#6d28d9"};
    private static final String VERIFY_AND_DELETE_LUA = """
            local val = redis.call('GET', KEYS[1])
            if not val then return 0 end
            redis.call('DEL', KEYS[1])
            if string.lower(val) == string.lower(ARGV[1]) then return 1 else return -1 end
            """;

    private final Redis redis;
    private final String prefix;
    private final SecureRandom random = new SecureRandom();

    public MallCaptchaService(Redis redis, String rawPrefix) {
        this.redis = Objects.requireNonNull(redis, "redis");
        this.prefix = MallRateLimiter.normalizePrefix(rawPrefix);
    }

    public String captchaKey(String captchaId) {
        return prefix + "mall:captcha:" + captchaId;
    }

    public String statsKey() {
        return prefix + "mall:risk:stats";
    }

    public Future<JsonObject> issue(int ttlSeconds) {
        int effectiveTtl = Math.max(30, ttlSeconds);
        String captchaId = UUID.randomUUID().toString().replace("-", "");
        String code = generateCode(4);
        String dataUrl = renderSvgDataUrl(code);
        return redis.send(Request.cmd(Command.SET)
                        .arg(captchaKey(captchaId))
                        .arg(code)
                        .arg("EX")
                        .arg(Integer.toString(effectiveTtl)))
                .timeout(3, TimeUnit.SECONDS)
                .compose(ignored -> incrementStat("captcha_issued").recover(err -> Future.succeededFuture()))
                .map(ignored -> new JsonObject()
                        .put("captchaId", captchaId)
                        .put("imageDataUrl", dataUrl)
                        .put("expiresInSeconds", effectiveTtl));
    }

    public Future<Boolean> verifyAndConsume(String captchaId, String captchaCode) {
        if (captchaId == null || captchaId.isBlank() || captchaCode == null || captchaCode.isBlank()) {
            return Future.succeededFuture(false);
        }
        return redis.send(Request.cmd(Command.EVAL)
                        .arg(VERIFY_AND_DELETE_LUA)
                        .arg("1")
                        .arg(captchaKey(captchaId.strip()))
                        .arg(captchaCode.strip()))
                .timeout(3, TimeUnit.SECONDS)
                .compose(resp -> {
                    long code = resp == null ? 0L : resp.toLong();
                    if (code == 1L) {
                        return Future.succeededFuture(true);
                    }
                    return incrementStat("captcha_failed")
                            .recover(err -> Future.succeededFuture())
                            .map(false);
                });
    }

    public Future<Void> requireValidCaptcha(String captchaId, String captchaCode) {
        if (captchaId == null || captchaId.isBlank() || captchaCode == null || captchaCode.isBlank()) {
            return Future.failedFuture(new ApiException(
                    422, "MALL_CAPTCHA_REQUIRED", "Graphic captcha verification is required"));
        }
        return verifyAndConsume(captchaId, captchaCode)
                .compose(valid -> valid
                        ? Future.succeededFuture()
                        : Future.failedFuture(new ApiException(
                                400, "MALL_CAPTCHA_INVALID", "Captcha is invalid or expired")));
    }

    private Future<Void> incrementStat(String field) {
        return redis.send(Request.cmd(Command.HINCRBY).arg(statsKey()).arg(field).arg("1"))
                .timeout(2, TimeUnit.SECONDS)
                .mapEmpty();
    }

    private String generateCode(int len) {
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append(CHARS[random.nextInt(CHARS.length)]);
        }
        return sb.toString();
    }

    private String renderSvgDataUrl(String code) {
        StringBuilder svg = new StringBuilder();
        svg.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"120\" height=\"40\" viewBox=\"0 0 120 40\">");
        svg.append("<rect width=\"120\" height=\"40\" rx=\"4\" fill=\"#f1f5f9\"/>");
        for (int i = 0; i < 4; i++) {
            int x1 = random.nextInt(120);
            int y1 = random.nextInt(40);
            int x2 = random.nextInt(120);
            int y2 = random.nextInt(40);
            String color = COLORS[random.nextInt(COLORS.length)];
            svg.append("<line x1=\"").append(x1).append("\" y1=\"").append(y1)
                    .append("\" x2=\"").append(x2).append("\" y2=\"").append(y2)
                    .append("\" stroke=\"").append(color).append("\" stroke-opacity=\"0.35\" stroke-width=\"1.2\"/>");
        }
        for (int i = 0; i < code.length(); i++) {
            int x = 16 + i * 24 + random.nextInt(5);
            int y = 27 + random.nextInt(5) - 2;
            int rot = random.nextInt(30) - 15;
            String color = COLORS[random.nextInt(COLORS.length)];
            svg.append("<text x=\"").append(x).append("\" y=\"").append(y)
                    .append("\" font-family=\"monospace\" font-size=\"22\" font-weight=\"bold\" fill=\"")
                    .append(color).append("\" transform=\"rotate(").append(rot).append(" ")
                    .append(x).append(" ").append(y).append(")\">")
                    .append(code.charAt(i)).append("</text>");
        }
        svg.append("</svg>");
        String b64 = Base64.getEncoder().encodeToString(svg.toString().getBytes(StandardCharsets.UTF_8));
        return "data:image/svg+xml;base64," + b64;
    }
}
