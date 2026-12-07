package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Redis;
import io.vertx.redis.client.Request;
import io.vertx.redis.client.Response;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.Row;
import io.vertx.sqlclient.Tuple;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Risk control service managing {@code mall_risk_blacklist}, {@code mall_risk_config},
 * Redis blacklist cache, login failure counters, and intercept audit stats.
 * All Redis keys are strictly prefixed with {@code REDIS_KEY_PREFIX}.
 */
public final class MallRiskService {
    private static final DateTimeFormatter UTC_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSX").withZone(ZoneOffset.UTC);

    public record RiskConfig(
            String tenantId,
            boolean registerCaptchaEnabled,
            boolean seckillCaptchaEnabled,
            int loginFailCaptchaThreshold,
            int loginFailWindowSeconds,
            int captchaTtlSeconds,
            Instant updatedAt) {

        static RiskConfig defaults(String tenantId) {
            return new RiskConfig(tenantId, false, false, 3, 900, 300, Instant.now());
        }

        JsonObject toJson() {
            return new JsonObject()
                    .put("tenantId", tenantId)
                    .put("registerCaptchaEnabled", registerCaptchaEnabled)
                    .put("seckillCaptchaEnabled", seckillCaptchaEnabled)
                    .put("loginFailCaptchaThreshold", loginFailCaptchaThreshold)
                    .put("loginFailWindowSeconds", loginFailWindowSeconds)
                    .put("captchaTtlSeconds", captchaTtlSeconds)
                    .put("updatedAt", UTC_MILLIS.format(updatedAt));
        }

        JsonObject toCaptchaPolicyJson() {
            return new JsonObject()
                    .put("registerCaptchaEnabled", registerCaptchaEnabled)
                    .put("seckillCaptchaEnabled", seckillCaptchaEnabled)
                    .put("loginFailCaptchaThreshold", loginFailCaptchaThreshold);
        }
    }

    private final Pool pool;
    private final Redis redis;
    private final String prefix;

    public MallRiskService(Pool pool, Redis redis, String rawPrefix) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.redis = Objects.requireNonNull(redis, "redis");
        this.prefix = MallRateLimiter.normalizePrefix(rawPrefix);
    }

    public String prefix() {
        return prefix;
    }

    public String blacklistCacheKey(String tenantId, String dimension, String targetValue) {
        return prefix + "mall:risk:bl:" + tenantId + ":" + dimension + ":" + targetValue;
    }

    public String configCacheKey(String tenantId) {
        return prefix + "mall:risk:config:" + tenantId;
    }

    public String loginFailKey(String tenantId, String mobile) {
        return prefix + "mall:risk:login_fail:" + tenantId + ":" + mobile;
    }

    public String statsKey() {
        return prefix + "mall:risk:stats";
    }

    public Future<Void> checkBlocked(String tenantId, String clientIp, String mobile, String memberId) {
        String effectiveTenant = normalizeTenant(tenantId);
        List<Future<Void>> checks = new ArrayList<>(3);
        if (clientIp != null && !clientIp.isBlank()) {
            checks.add(checkDimension(effectiveTenant, "IP", clientIp.strip()));
        }
        if (mobile != null && !mobile.isBlank()) {
            checks.add(checkDimension(effectiveTenant, "MOBILE", mobile.strip()));
        }
        if (memberId != null && !memberId.isBlank()) {
            checks.add(checkDimension(effectiveTenant, "MEMBER_ID", memberId.strip()));
        }
        if (checks.isEmpty()) {
            return Future.succeededFuture();
        }
        return Future.all(checks).mapEmpty();
    }

    private Future<Void> checkDimension(String tenantId, String dimension, String targetValue) {
        String cacheKey = blacklistCacheKey(tenantId, dimension, targetValue);
        return redis.send(Request.cmd(Command.GET).arg(cacheKey))
                .timeout(2, TimeUnit.SECONDS)
                .recover(ignored -> Future.succeededFuture(null))
                .compose(cached -> {
                    if (cached != null) {
                        return evaluateCachedValue(dimension, cached.toString());
                    }
                    return loadAndCacheBlacklist(tenantId, dimension, targetValue, cacheKey);
                });
    }

    private Future<Void> loadAndCacheBlacklist(String tenantId, String dimension, String targetValue, String cacheKey) {
        String sql = """
                SELECT reason, effective_at, expires_at
                FROM mall_risk_blacklist
                WHERE tenant_id = ? AND dimension = ? AND target_value = ? AND status = 'ACTIVE'
                LIMIT 1
                """;
        return pool.preparedQuery(sql)
                .execute(Tuple.of(tenantId, dimension, targetValue))
                .compose(rows -> {
                    if (!rows.iterator().hasNext()) {
                        return cacheValue(cacheKey, "NONE", 60L)
                                .mapEmpty();
                    }
                    Row row = rows.iterator().next();
                    Instant effectiveAt = toInstant(row.getLocalDateTime("effective_at"));
                    Instant expiresAt = toInstant(row.getLocalDateTime("expires_at"));
                    String reason = row.getString("reason");
                    long nowMs = System.currentTimeMillis();
                    if (expiresAt != null && expiresAt.toEpochMilli() <= nowMs) {
                        return cacheValue(cacheKey, "NONE", 60L).mapEmpty();
                    }
                    long effMs = effectiveAt == null ? 0L : effectiveAt.toEpochMilli();
                    long expMs = expiresAt == null ? 0L : expiresAt.toEpochMilli();
                    long ttl = expiresAt == null ? 300L
                            : Math.max(1L, Math.min(300L, (expMs - nowMs + 999L) / 1000L));
                    String encoded = "BLOCKED|" + effMs + "|" + expMs + "|" + sanitizePipe(reason);
                    return cacheValue(cacheKey, encoded, ttl)
                            .compose(ignored -> evaluateCachedValue(dimension, encoded));
                });
    }

    private Future<Void> evaluateCachedValue(String dimension, String cached) {
        if ("NONE".equals(cached)) {
            return Future.succeededFuture();
        }
        if (cached.startsWith("BLOCKED|")) {
            String[] parts = cached.split("\\|", 4);
            long effMs = parts.length > 1 ? parseLongSafe(parts[1]) : 0L;
            long expMs = parts.length > 2 ? parseLongSafe(parts[2]) : 0L;
            String reason = parts.length > 3 ? parts[3] : "Risk blacklist";
            long nowMs = System.currentTimeMillis();
            if (nowMs >= effMs && (expMs == 0L || nowMs < expMs)) {
                return incrementStat("blacklist_blocked:" + dimension)
                        .recover(ignored -> Future.succeededFuture())
                        .compose(ignored -> Future.failedFuture(new ApiException(
                                403, "MALL_RISK_BLOCKED", "Request blocked by risk blacklist: " + reason)));
            }
        }
        return Future.succeededFuture();
    }

    public Future<JsonObject> listBlacklist(String tenantId, String dimension, String status,
                                            String keyword, int page, int pageSize) {
        String effectiveTenant = normalizeTenant(tenantId);
        int safePage = Math.max(1, page);
        int safeSize = Math.min(100, Math.max(1, pageSize));
        int offset = (safePage - 1) * safeSize;

        StringBuilder where = new StringBuilder(" WHERE tenant_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(effectiveTenant);
        if (dimension != null && !dimension.isBlank()) {
            where.append(" AND dimension = ?");
            params.add(dimension.strip());
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND status = ?");
            params.add(status.strip());
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (target_value LIKE ? OR reason LIKE ?)");
            String like = "%" + keyword.strip() + "%";
            params.add(like);
            params.add(like);
        }

        String countSql = "SELECT COUNT(*) AS cnt FROM mall_risk_blacklist" + where;
        String listSql = """
                SELECT id, tenant_id, dimension, target_value, reason, status,
                       effective_at, expires_at, created_by, created_at, updated_at
                FROM mall_risk_blacklist
                """ + where + " ORDER BY id DESC LIMIT ? OFFSET ?";

        Tuple countTuple = Tuple.from(params);
        List<Object> listParams = new ArrayList<>(params);
        listParams.add(safeSize);
        listParams.add(offset);
        Tuple listTuple = Tuple.from(listParams);

        return pool.preparedQuery(countSql).execute(countTuple)
                .compose(countRows -> {
                    long total = countRows.iterator().next().getLong("cnt");
                    return pool.preparedQuery(listSql).execute(listTuple)
                            .map(rows -> {
                                JsonArray items = new JsonArray();
                                for (Row row : rows) {
                                    items.add(blacklistRowToJson(row));
                                }
                                return new JsonObject()
                                        .put("items", items)
                                        .put("total", total)
                                        .put("page", safePage)
                                        .put("pageSize", safeSize);
                            });
                });
    }

    public Future<JsonObject> upsertBlacklist(String tenantId, String dimension, String targetValue,
                                              String reason, String status, Instant effectiveAt,
                                              Instant expiresAt, Long adminUserId) {
        String effectiveTenant = normalizeTenant(tenantId);
        String cleanDim = dimension == null ? "" : dimension.strip();
        if (!List.of("IP", "MOBILE", "MEMBER_ID").contains(cleanDim)) {
            return Future.failedFuture(ApiException.invalid("dimension", "Unsupported dimension: " + dimension));
        }
        if (targetValue == null || targetValue.isBlank()) {
            return Future.failedFuture(ApiException.invalid("targetValue", "targetValue is required"));
        }
        if (reason == null || reason.isBlank()) {
            return Future.failedFuture(ApiException.invalid("reason", "reason is required"));
        }
        String cleanTarget = targetValue.strip();
        String cleanReason = reason.strip();
        String cleanStatus = (status == null || status.isBlank()) ? "ACTIVE" : status.strip();
        if (!List.of("ACTIVE", "DISABLED").contains(cleanStatus)) {
            return Future.failedFuture(ApiException.invalid("status", "Unsupported status: " + status));
        }
        Instant eff = effectiveAt == null ? Instant.now() : effectiveAt;
        if (expiresAt != null && !expiresAt.isAfter(eff)) {
            return Future.failedFuture(ApiException.invalid("expiresAt", "expiresAt must be after effectiveAt"));
        }

        LocalDateTime effLdt = LocalDateTime.ofInstant(eff, ZoneOffset.UTC);
        LocalDateTime expLdt = expiresAt == null ? null : LocalDateTime.ofInstant(expiresAt, ZoneOffset.UTC);

        String upsertSql = """
                INSERT INTO mall_risk_blacklist (
                    tenant_id, dimension, target_value, reason, status,
                    effective_at, expires_at, created_by
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    reason = VALUES(reason),
                    status = VALUES(status),
                    effective_at = VALUES(effective_at),
                    expires_at = VALUES(expires_at),
                    updated_at = CURRENT_TIMESTAMP(3)
                """;

        return pool.preparedQuery(upsertSql)
                .execute(Tuple.of(effectiveTenant, cleanDim, cleanTarget, cleanReason,
                        cleanStatus, effLdt, expLdt, adminUserId))
                .compose(ignored -> evictBlacklistCache(effectiveTenant, cleanDim, cleanTarget))
                .compose(ignored -> pool.preparedQuery("""
                        SELECT id, tenant_id, dimension, target_value, reason, status,
                               effective_at, expires_at, created_by, created_at, updated_at
                        FROM mall_risk_blacklist
                        WHERE tenant_id = ? AND dimension = ? AND target_value = ?
                        LIMIT 1
                        """)
                        .execute(Tuple.of(effectiveTenant, cleanDim, cleanTarget)))
                .map(rows -> blacklistRowToJson(rows.iterator().next()));
    }

    public Future<JsonObject> deleteBlacklist(String tenantId, long id) {
        String effectiveTenant = normalizeTenant(tenantId);
        return pool.preparedQuery("""
                SELECT id, dimension, target_value
                FROM mall_risk_blacklist
                WHERE tenant_id = ? AND id = ?
                LIMIT 1
                """)
                .execute(Tuple.of(effectiveTenant, id))
                .compose(rows -> {
                    if (!rows.iterator().hasNext()) {
                        return Future.failedFuture(new ApiException(
                                404, "MALL_RISK_BLACKLIST_NOT_FOUND", "Blacklist entry not found"));
                    }
                    Row row = rows.iterator().next();
                    String dim = row.getString("dimension");
                    String target = row.getString("target_value");
                    return pool.preparedQuery("DELETE FROM mall_risk_blacklist WHERE tenant_id = ? AND id = ?")
                            .execute(Tuple.of(effectiveTenant, id))
                            .compose(ignored -> evictBlacklistCache(effectiveTenant, dim, target))
                            .map(new JsonObject().put("deleted", true).put("id", Long.toString(id)));
                });
    }

    public Future<RiskConfig> getConfig(String tenantId) {
        String effectiveTenant = normalizeTenant(tenantId);
        String key = configCacheKey(effectiveTenant);
        return redis.send(Request.cmd(Command.GET).arg(key))
                .timeout(2, TimeUnit.SECONDS)
                .recover(ignored -> Future.succeededFuture(null))
                .compose(resp -> {
                    if (resp != null) {
                        try {
                            JsonObject obj = new JsonObject(resp.toString());
                            return Future.succeededFuture(new RiskConfig(
                                    obj.getString("tenantId", effectiveTenant),
                                    obj.getBoolean("registerCaptchaEnabled", false),
                                    obj.getBoolean("seckillCaptchaEnabled", false),
                                    obj.getInteger("loginFailCaptchaThreshold", 3),
                                    obj.getInteger("loginFailWindowSeconds", 900),
                                    obj.getInteger("captchaTtlSeconds", 300),
                                    Instant.parse(obj.getString("updatedAt"))));
                        } catch (RuntimeException ignored) {
                            // fall through to DB
                        }
                    }
                    return loadConfigFromDb(effectiveTenant)
                            .compose(cfg -> cacheValue(key, cfg.toJson().encode(), 60L).map(cfg));
                });
    }

    private Future<RiskConfig> loadConfigFromDb(String tenantId) {
        String sql = """
                SELECT tenant_id, register_captcha_enabled, seckill_captcha_enabled,
                       login_fail_captcha_threshold, login_fail_window_seconds,
                       captcha_ttl_seconds, updated_at
                FROM mall_risk_config
                WHERE tenant_id = ?
                LIMIT 1
                """;
        return pool.preparedQuery(sql).execute(Tuple.of(tenantId))
                .map(rows -> {
                    if (!rows.iterator().hasNext()) {
                        return RiskConfig.defaults(tenantId);
                    }
                    Row row = rows.iterator().next();
                    return new RiskConfig(
                            row.getString("tenant_id"),
                            Boolean.TRUE.equals(row.getBoolean("register_captcha_enabled")),
                            Boolean.TRUE.equals(row.getBoolean("seckill_captcha_enabled")),
                            row.getInteger("login_fail_captcha_threshold"),
                            row.getInteger("login_fail_window_seconds"),
                            row.getInteger("captcha_ttl_seconds"),
                            toInstant(row.getLocalDateTime("updated_at")));
                });
    }

    public Future<RiskConfig> updateConfig(String tenantId, boolean registerCaptchaEnabled,
                                           boolean seckillCaptchaEnabled, int loginFailCaptchaThreshold,
                                           Integer loginFailWindowSeconds, Integer captchaTtlSeconds,
                                           Long adminUserId) {
        String effectiveTenant = normalizeTenant(tenantId);
        int threshold = Math.max(1, Math.min(50, loginFailCaptchaThreshold));
        int window = loginFailWindowSeconds == null ? 900 : Math.max(60, Math.min(86400, loginFailWindowSeconds));
        int ttl = captchaTtlSeconds == null ? 300 : Math.max(30, Math.min(3600, captchaTtlSeconds));
        String sql = """
                INSERT INTO mall_risk_config (
                    tenant_id, register_captcha_enabled, seckill_captcha_enabled,
                    login_fail_captcha_threshold, login_fail_window_seconds,
                    captcha_ttl_seconds, updated_by
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    register_captcha_enabled = VALUES(register_captcha_enabled),
                    seckill_captcha_enabled = VALUES(seckill_captcha_enabled),
                    login_fail_captcha_threshold = VALUES(login_fail_captcha_threshold),
                    login_fail_window_seconds = VALUES(login_fail_window_seconds),
                    captcha_ttl_seconds = VALUES(captcha_ttl_seconds),
                    updated_by = VALUES(updated_by),
                    updated_at = CURRENT_TIMESTAMP(3)
                """;
        return pool.preparedQuery(sql)
                .execute(Tuple.of(effectiveTenant, registerCaptchaEnabled, seckillCaptchaEnabled,
                        threshold, window, ttl, adminUserId))
                .compose(ignored -> redis.send(Request.cmd(Command.DEL).arg(configCacheKey(effectiveTenant)))
                        .timeout(2, TimeUnit.SECONDS)
                        .recover(err -> Future.succeededFuture()))
                .compose(ignored -> loadConfigFromDb(effectiveTenant));
    }

    public Future<Integer> getLoginFailureCount(String tenantId, String mobile) {
        if (mobile == null || mobile.isBlank()) {
            return Future.succeededFuture(0);
        }
        return redis.send(Request.cmd(Command.GET).arg(loginFailKey(normalizeTenant(tenantId), mobile.strip())))
                .timeout(2, TimeUnit.SECONDS)
                .recover(ignored -> Future.succeededFuture(null))
                .map(resp -> resp == null ? 0 : (int) parseLongSafe(resp.toString()));
    }

    public Future<Void> recordLoginFailure(String tenantId, String mobile, int windowSeconds) {
        if (mobile == null || mobile.isBlank()) {
            return Future.succeededFuture();
        }
        String key = loginFailKey(normalizeTenant(tenantId), mobile.strip());
        int ttl = Math.max(60, windowSeconds);
        return redis.send(Request.cmd(Command.INCR).arg(key))
                .timeout(2, TimeUnit.SECONDS)
                .compose(ignored -> redis.send(Request.cmd(Command.EXPIRE).arg(key).arg(Integer.toString(ttl)))
                        .timeout(2, TimeUnit.SECONDS))
                .recover(ignored -> Future.succeededFuture())
                .mapEmpty();
    }

    public Future<Void> clearLoginFailure(String tenantId, String mobile) {
        if (mobile == null || mobile.isBlank()) {
            return Future.succeededFuture();
        }
        return redis.send(Request.cmd(Command.DEL).arg(loginFailKey(normalizeTenant(tenantId), mobile.strip())))
                .timeout(2, TimeUnit.SECONDS)
                .recover(ignored -> Future.succeededFuture())
                .mapEmpty();
    }

    public Future<JsonObject> getAuditStats() {
        return redis.send(Request.cmd(Command.HGETALL).arg(statsKey()))
                .timeout(2, TimeUnit.SECONDS)
                .recover(ignored -> Future.succeededFuture(null))
                .map(resp -> {
                    long rateLimitBlockedTotal = 0L;
                    long blacklistBlockedTotal = 0L;
                    long captchaIssuedTotal = 0L;
                    long captchaFailedTotal = 0L;
                    Map<String, Long> byOperation = new LinkedHashMap<>();
                    Map<String, Long> byDimension = new LinkedHashMap<>();
                    if (resp != null) {
                        for (String key : resp.getKeys()) {
                            Response valResp = resp.get(key);
                            long val = valResp == null ? 0L : valResp.toLong();
                            if (key.startsWith("rate_limit_blocked:")) {
                                String op = key.substring("rate_limit_blocked:".length());
                                byOperation.put(op, val);
                                rateLimitBlockedTotal += val;
                            } else if (key.startsWith("blacklist_blocked:")) {
                                String dim = key.substring("blacklist_blocked:".length());
                                byDimension.put(dim, val);
                                blacklistBlockedTotal += val;
                            } else if ("captcha_issued".equals(key)) {
                                captchaIssuedTotal = val;
                            } else if ("captcha_failed".equals(key)) {
                                captchaFailedTotal = val;
                            }
                        }
                    }
                    return new JsonObject()
                            .put("rateLimitBlockedTotal", rateLimitBlockedTotal)
                            .put("blacklistBlockedTotal", blacklistBlockedTotal)
                            .put("captchaIssuedTotal", captchaIssuedTotal)
                            .put("captchaFailedTotal", captchaFailedTotal)
                            .put("byOperation", new JsonObject(Map.copyOf(byOperation)))
                            .put("byDimension", new JsonObject(Map.copyOf(byDimension)));
                });
    }

    private Future<Void> evictBlacklistCache(String tenantId, String dimension, String targetValue) {
        return redis.send(Request.cmd(Command.DEL).arg(blacklistCacheKey(tenantId, dimension, targetValue)))
                .timeout(2, TimeUnit.SECONDS)
                .recover(ignored -> Future.succeededFuture())
                .mapEmpty();
    }

    private Future<Void> cacheValue(String key, String val, long ttlSeconds) {
        return redis.send(Request.cmd(Command.SET).arg(key).arg(val).arg("EX").arg(Long.toString(ttlSeconds)))
                .timeout(2, TimeUnit.SECONDS)
                .recover(ignored -> Future.succeededFuture())
                .mapEmpty();
    }

    private Future<Void> incrementStat(String field) {
        return redis.send(Request.cmd(Command.HINCRBY).arg(statsKey()).arg(field).arg("1"))
                .timeout(2, TimeUnit.SECONDS)
                .mapEmpty();
    }

    private static JsonObject blacklistRowToJson(Row row) {
        Long createdBy = row.getLong("created_by");
        Instant expiresAt = toInstant(row.getLocalDateTime("expires_at"));
        return new JsonObject()
                .put("id", Long.toString(row.getLong("id")))
                .put("tenantId", row.getString("tenant_id"))
                .put("dimension", row.getString("dimension"))
                .put("targetValue", row.getString("target_value"))
                .put("reason", row.getString("reason"))
                .put("status", row.getString("status"))
                .put("effectiveAt", UTC_MILLIS.format(toInstant(row.getLocalDateTime("effective_at"))))
                .put("expiresAt", expiresAt == null ? null : UTC_MILLIS.format(expiresAt))
                .put("createdBy", createdBy == null ? null : Long.toString(createdBy))
                .put("createdAt", UTC_MILLIS.format(toInstant(row.getLocalDateTime("created_at"))))
                .put("updatedAt", UTC_MILLIS.format(toInstant(row.getLocalDateTime("updated_at"))));
    }

    private static String normalizeTenant(String tenantId) {
        return (tenantId == null || tenantId.isBlank()) ? "default" : tenantId.strip();
    }

    private static Instant toInstant(LocalDateTime ldt) {
        return ldt == null ? null : ldt.toInstant(ZoneOffset.UTC);
    }

    private static long parseLongSafe(String raw) {
        try {
            return Long.parseLong(raw.strip());
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    private static String sanitizePipe(String raw) {
        return raw == null ? "" : raw.replace("|", "/");
    }
}
