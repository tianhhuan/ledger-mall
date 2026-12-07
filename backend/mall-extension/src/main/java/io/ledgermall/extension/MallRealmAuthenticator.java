package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.adminplatform.api.RealmAuthenticator;
import io.adminplatform.api.TenantScope;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.Member;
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
 * HS256 JWT + Redis session/min_ver authenticator for C-end mall members under scheme {@code mallBearerAuth}.
 */
public final class MallRealmAuthenticator implements RealmAuthenticator {
    public static final String SCHEME = "mallBearerAuth";
    public static final String REALM = MallPrincipal.REALM;
    private static final String ISSUER = "ledger-mall";
    private static final String ALGORITHM = "HS256";
    private static final int DEFAULT_TTL_SECONDS = 28_800;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();

    private final Redis redis;
    private final String redisPrefix;
    private final byte[] jwtSecretBytes;
    private final int ttlSeconds;

    public MallRealmAuthenticator(Redis redis, String rawPrefix, String mallJwtSecret, String baseJwtSecret) {
        this(redis, rawPrefix, mallJwtSecret, baseJwtSecret, DEFAULT_TTL_SECONDS);
    }

    public MallRealmAuthenticator(Redis redis, String rawPrefix, String mallJwtSecret,
                                  String baseJwtSecret, int ttlSeconds) {
        this.redis = Objects.requireNonNull(redis, "redis");
        String prefix = rawPrefix == null || rawPrefix.isBlank() ? "admin-platform:" : rawPrefix;
        this.redisPrefix = prefix.endsWith(":") ? prefix : prefix + ":";
        if (mallJwtSecret == null || mallJwtSecret.isBlank()) {
            throw new IllegalArgumentException("APP_MODULE_MALL_JWT_SECRET is required");
        }
        byte[] secretBytes = mallJwtSecret.getBytes(StandardCharsets.UTF_8);
        if (secretBytes.length < 32) {
            throw new IllegalArgumentException("APP_MODULE_MALL_JWT_SECRET must contain at least 32 bytes");
        }
        if (baseJwtSecret != null && !baseJwtSecret.isBlank() && mallJwtSecret.equals(baseJwtSecret)) {
            throw new IllegalArgumentException("APP_MODULE_MALL_JWT_SECRET must not match APP_JWT_SECRET");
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

    public Future<IssuedToken> issueSession(Member member, MallChannel channel) {
        Objects.requireNonNull(member, "member");
        MallChannel effectiveChannel = channel != null ? channel : member.registerChannel();
        String jti = randomJti();
        long nowSec = Instant.now().getEpochSecond();
        long expSec = nowSec + ttlSeconds;

        JsonObject header = new JsonObject().put("alg", ALGORITHM).put("typ", "JWT");
        JsonObject payload = new JsonObject()
                .put("iss", ISSUER)
                .put("realm", REALM)
                .put("sub", Long.toUnsignedString(member.id()))
                .put("mno", member.memberNo())
                .put("tid", member.tenantId())
                .put("chn", effectiveChannel.name())
                .put("jti", jti)
                .put("ver", member.tokenVersion())
                .put("iat", nowSec)
                .put("exp", expSec);

        String signingInput = encodeJson(header) + "." + encodeJson(payload);
        String token = signingInput + "." + sign(signingInput);
        String sessionVal = new JsonObject()
                .put("memberId", member.id())
                .put("memberNo", member.memberNo())
                .put("tenantId", member.tenantId())
                .put("channel", effectiveChannel.name())
                .put("ver", member.tokenVersion())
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

    public Future<Void> revokeAllForMember(long memberId, long minTokenVersion) {
        long minVerTtl = Math.max(ttlSeconds, 86_400L);
        return redis.send(Request.cmd(Command.SET)
                        .arg(minVerKey(memberId))
                        .arg(Long.toString(minTokenVersion))
                        .arg("EX")
                        .arg(Long.toString(minVerTtl)))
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
                        .arg(minVerKey(parsed.memberId())))
                .timeout(5, TimeUnit.SECONDS)
                .compose(resp -> {
                    if (resp == null || resp.size() < 2) {
                        return Future.failedFuture(ApiException.unauthorized());
                    }
                    Response sessionResp = resp.get(0);
                    Response minVerResp = resp.get(1);
                    if (sessionResp == null) {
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
                            null,
                            parsed.channel());
                    if (ctx != null) {
                        ctx.put("mallTenantId", parsed.tenantId());
                    }
                    return Future.succeededFuture(new MallPrincipal(
                            parsed.memberId(),
                            parsed.memberNo(),
                            parsed.tenantId(),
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
        String mno = claims.getString("mno");
        String tid = claims.getString("tid");
        String chn = claims.getString("chn");
        String jti = claims.getString("jti");
        Long ver = claims.getLong("ver");
        if (isBlank(sub) || isBlank(mno) || isBlank(tid) || isBlank(chn) || isBlank(jti) || ver == null || ver < 1) {
            throw ApiException.unauthorized();
        }
        long memberId;
        try {
            memberId = Long.parseLong(sub);
            if (memberId <= 0) {
                throw ApiException.unauthorized();
            }
        } catch (NumberFormatException badSub) {
            throw ApiException.unauthorized();
        }
        return new ParsedClaims(memberId, mno, tid, chn, jti, ver);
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
        return redisPrefix + "mall:session:" + jti;
    }

    private String minVerKey(long memberId) {
        return redisPrefix + "mall:member:min_ver:" + memberId;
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

    private record ParsedClaims(long memberId, String memberNo, String tenantId,
                                String channel, String jti, long tokenVersion) {}
}
