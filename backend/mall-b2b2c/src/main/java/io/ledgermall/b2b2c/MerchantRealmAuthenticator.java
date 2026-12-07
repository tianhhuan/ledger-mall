package io.ledgermall.b2b2c;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.adminplatform.api.RealmAuthenticator;
import io.adminplatform.api.TenantScope;
import io.vertx.core.Future;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import io.vertx.redis.client.Command;
import io.vertx.redis.client.Redis;
import io.vertx.redis.client.Request;
import io.vertx.redis.client.Response;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * HS256 JWT + Redis session/min_ver/merchant-frozen authenticator for {@code merchantBearerAuth}.
 */
public final class MerchantRealmAuthenticator implements RealmAuthenticator {
    public static final String SCHEME = "merchantBearerAuth";
    public static final String REALM = MerchantPrincipal.REALM;
    private static final String ISSUER = "ledger-mall";
    private static final String ALGORITHM = "HS256";
    private static final int DEFAULT_TTL_SECONDS = 86_400;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();

    private final Redis redis;
    private final String redisPrefix;
    private final byte[] jwtSecretBytes;
    private final int ttlSeconds;

    public MerchantRealmAuthenticator(Redis redis, String rawPrefix, String merchantJwtSecret,
                                      String baseJwtSecret, String mallJwtSecret) {
        this(redis, rawPrefix, merchantJwtSecret, baseJwtSecret, mallJwtSecret, DEFAULT_TTL_SECONDS);
    }

    public MerchantRealmAuthenticator(Redis redis, String rawPrefix, String merchantJwtSecret,
                                      String baseJwtSecret, String mallJwtSecret, int ttlSeconds) {
        this.redis = Objects.requireNonNull(redis, "redis");
        String prefix = rawPrefix == null || rawPrefix.isBlank() ? "admin-platform:" : rawPrefix;
        this.redisPrefix = prefix.endsWith(":") ? prefix : prefix + ":";
        if (merchantJwtSecret == null || merchantJwtSecret.isBlank()) {
            throw new IllegalArgumentException("APP_MODULE_MALL_MERCHANT_JWT_SECRET is required");
        }
        byte[] secretBytes = merchantJwtSecret.getBytes(StandardCharsets.UTF_8);
        if (secretBytes.length < 32) {
            throw new IllegalArgumentException("APP_MODULE_MALL_MERCHANT_JWT_SECRET must contain at least 32 bytes");
        }
        if (baseJwtSecret != null && !baseJwtSecret.isBlank() && merchantJwtSecret.equals(baseJwtSecret)) {
            throw new IllegalArgumentException("APP_MODULE_MALL_MERCHANT_JWT_SECRET must not match APP_JWT_SECRET");
        }
        if (mallJwtSecret != null && !mallJwtSecret.isBlank() && merchantJwtSecret.equals(mallJwtSecret)) {
            throw new IllegalArgumentException(
                    "APP_MODULE_MALL_MERCHANT_JWT_SECRET must not match APP_MODULE_MALL_JWT_SECRET");
        }
        if (ttlSeconds < 1) {
            throw new IllegalArgumentException("ttlSeconds must be positive");
        }
        this.jwtSecretBytes = secretBytes;
        this.ttlSeconds = ttlSeconds;
    }

    @Override
    public String scheme() {
        return SCHEME;
    }

    public record IssuedToken(String accessToken, int expiresInSeconds, String jti) {}

    public Future<IssuedToken> issueSession(MerchantOperator operator) {
        Objects.requireNonNull(operator, "operator");
        String jti = randomJti();
        long nowSec = Instant.now().getEpochSecond();
        long expSec = nowSec + ttlSeconds;

        JsonObject header = new JsonObject().put("alg", ALGORITHM).put("typ", "JWT");
        JsonObject payload = new JsonObject()
                .put("iss", ISSUER)
                .put("realm", REALM)
                .put("sub", Long.toUnsignedString(operator.id()))
                .put("ono", operator.operatorNo())
                .put("mid", operator.merchantId())
                .put("role", operator.roleCode().name())
                .put("tid", operator.tenantId())
                .put("jti", jti)
                .put("ver", operator.tokenVersion())
                .put("iat", nowSec)
                .put("exp", expSec);

        String signingInput = encodeJson(header) + "." + encodeJson(payload);
        String token = signingInput + "." + sign(signingInput);
        String sessionVal = new JsonObject()
                .put("operatorId", operator.id())
                .put("operatorNo", operator.operatorNo())
                .put("merchantId", operator.merchantId())
                .put("roleCode", operator.roleCode().name())
                .put("tenantId", operator.tenantId())
                .put("ver", operator.tokenVersion())
                .encode();

        return redis.send(Request.cmd(Command.SET)
                        .arg(sessionKey(jti))
                        .arg(sessionVal)
                        .arg("EX")
                        .arg(Integer.toString(ttlSeconds)))
                .timeout(5, TimeUnit.SECONDS)
                .map(ignored -> new IssuedToken(token, ttlSeconds, jti));
    }

    public Future<Void> revokeSession(String jti) {
        if (jti == null || jti.isBlank()) {
            return Future.succeededFuture();
        }
        return redis.send(Request.cmd(Command.DEL).arg(sessionKey(jti)))
                .timeout(5, TimeUnit.SECONDS)
                .mapEmpty();
    }

    public Future<Void> revokeAllForOperator(long operatorId, long minTokenVersion) {
        long minVerTtl = Math.max(ttlSeconds, 86_400L);
        return redis.send(Request.cmd(Command.SET)
                        .arg(minVerKey(operatorId))
                        .arg(Long.toString(minTokenVersion))
                        .arg("EX")
                        .arg(Long.toString(minVerTtl)))
                .timeout(5, TimeUnit.SECONDS)
                .mapEmpty();
    }

    public Future<Void> freezeMerchant(long merchantId) {
        return redis.send(Request.cmd(Command.SET)
                        .arg(frozenMerchantKey(merchantId))
                        .arg("1"))
                .timeout(5, TimeUnit.SECONDS)
                .mapEmpty();
    }

    public Future<Void> unfreezeMerchant(long merchantId) {
        return redis.send(Request.cmd(Command.DEL)
                        .arg(frozenMerchantKey(merchantId)))
                .timeout(5, TimeUnit.SECONDS)
                .mapEmpty();
    }

    @Override
    public Future<AuthPrincipal> authenticate(RoutingContext ctx, String bearerToken) {
        ParsedClaims parsed;
        try {
            parsed = parseAndVerify(bearerToken);
        } catch (ApiException unauthorized) {
            return Future.failedFuture(unauthorized);
        }

        return redis.send(Request.cmd(Command.MGET)
                        .arg(sessionKey(parsed.jti()))
                        .arg(minVerKey(parsed.operatorId()))
                        .arg(frozenMerchantKey(parsed.merchantId())))
                .timeout(5, TimeUnit.SECONDS)
                .compose(resp -> {
                    if (resp == null || resp.size() < 3) {
                        return Future.failedFuture(ApiException.unauthorized());
                    }
                    Response sessionResp = resp.get(0);
                    Response minVerResp = resp.get(1);
                    Response frozenResp = resp.get(2);
                    if (sessionResp == null || frozenResp != null) {
                        return Future.failedFuture(ApiException.unauthorized());
                    }
                    if (minVerResp != null) {
                        long minVer;
                        try {
                            minVer = Long.parseLong(minVerResp.toString());
                        } catch (NumberFormatException bad) {
                            return Future.failedFuture(ApiException.unauthorized());
                        }
                        if (parsed.tokenVersion() < minVer) {
                            return Future.failedFuture(ApiException.unauthorized());
                        }
                    }
                    TenantScope tenantScope = new TenantScope(
                            resolveNumericTenantId(parsed.tenantId()),
                            parsed.merchantId(),
                            "MERCHANT_PORTAL");
                    if (ctx != null) {
                        ctx.put("mallTenantId", parsed.tenantId());
                    }
                    return Future.succeededFuture(new MerchantPrincipal(
                            parsed.operatorId(),
                            parsed.operatorNo(),
                            parsed.merchantId(),
                            parsed.tenantId(),
                            parsed.roleCode(),
                            parsed.jti(),
                            tenantScope,
                            parsed.tokenVersion()));
                });
    }

    private ParsedClaims parseAndVerify(String token) {
        if (token == null || token.length() > 8192) {
            throw ApiException.unauthorized();
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) {
            throw ApiException.unauthorized();
        }
        JsonObject header;
        JsonObject claims;
        byte[] providedSig;
        try {
            header = new JsonObject(new String(URL_DECODER.decode(parts[0]), StandardCharsets.UTF_8));
            if (!ALGORITHM.equals(header.getString("alg"))
                    || header.containsKey("crit")
                    || header.containsKey("jku")
                    || header.containsKey("jwk")) {
                throw ApiException.unauthorized();
            }
            providedSig = URL_DECODER.decode(parts[2]);
            byte[] expectedSig = hmacSha256((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            if (!MessageDigest.isEqual(expectedSig, providedSig)) {
                throw ApiException.unauthorized();
            }
            claims = new JsonObject(new String(URL_DECODER.decode(parts[1]), StandardCharsets.UTF_8));
        } catch (ApiException unauthorized) {
            throw unauthorized;
        } catch (RuntimeException badToken) {
            throw ApiException.unauthorized();
        }

        if (!ISSUER.equals(claims.getString("iss")) || !REALM.equals(claims.getString("realm"))) {
            throw ApiException.unauthorized();
        }
        long exp = claims.getLong("exp", 0L);
        if (exp <= Instant.now().getEpochSecond()) {
            throw ApiException.unauthorized();
        }
        String sub = claims.getString("sub");
        String ono = claims.getString("ono");
        Object midRaw = claims.getValue("mid");
        String roleRaw = claims.getString("role");
        String tid = claims.getString("tid");
        String jti = claims.getString("jti");
        Long ver = claims.getLong("ver");
        if (isBlank(sub) || isBlank(ono) || midRaw == null || isBlank(roleRaw)
                || isBlank(tid) || isBlank(jti) || ver == null || ver < 1) {
            throw ApiException.unauthorized();
        }
        long operatorId;
        long merchantId;
        MerchantRole roleCode;
        try {
            operatorId = Long.parseLong(sub);
            merchantId = midRaw instanceof Number n ? n.longValue() : Long.parseLong(midRaw.toString());
            if (operatorId <= 0 || merchantId <= 0) {
                throw ApiException.unauthorized();
            }
            roleCode = MerchantRole.valueOf(roleRaw);
        } catch (RuntimeException badClaim) {
            throw ApiException.unauthorized();
        }
        return new ParsedClaims(operatorId, ono, merchantId, roleCode, tid, jti, ver);
    }

    private String sign(String signingInput) {
        return URL_ENCODER.encodeToString(hmacSha256(signingInput.getBytes(StandardCharsets.US_ASCII)));
    }

    private byte[] hmacSha256(byte[] input) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(jwtSecretBytes, "HmacSHA256"));
            return mac.doFinal(input);
        } catch (NoSuchAlgorithmException | InvalidKeyException impossible) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256", impossible);
        }
    }

    private static String encodeJson(JsonObject json) {
        return URL_ENCODER.encodeToString(json.encode().getBytes(StandardCharsets.UTF_8));
    }

    private static String randomJti() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return URL_ENCODER.encodeToString(bytes);
    }

    private String sessionKey(String jti) {
        return redisPrefix + "mall:merchant:session:" + jti;
    }

    private String minVerKey(long operatorId) {
        return redisPrefix + "mall:merchant:op:min_ver:" + operatorId;
    }

    private String frozenMerchantKey(long merchantId) {
        return redisPrefix + "mall:merchant:frozen:" + merchantId;
    }

    private static long resolveNumericTenantId(String tenantId) {
        if ("default".equals(tenantId)) {
            return 1L;
        }
        try {
            return Long.parseUnsignedLong(tenantId);
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record ParsedClaims(long operatorId, String operatorNo, long merchantId, MerchantRole roleCode,
                                String tenantId, String jti, long tokenVersion) {}
}
