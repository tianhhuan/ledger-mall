package io.ledgermall.core.internal;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.Member;
import io.ledgermall.core.model.MemberOAuthBinding;
import io.ledgermall.core.model.MemberStatus;
import io.ledgermall.core.model.OAuthProvider;
import io.ledgermall.core.service.MemberOAuthService;
import io.ledgermall.core.spi.PasswordHasher;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

import static io.ledgermall.core.internal.MallSql.*;

/**
 * Default reactive implementation of {@link MemberOAuthService}.
 */
public final class DefaultMemberOAuthService implements MemberOAuthService {
    private static final Pattern MOBILE_PATTERN = Pattern.compile("^1[3-9][0-9]{9}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Pool pool;
    private final PasswordHasher passwordHasher;
    private final BizIdGenerator idGenerator;
    private final MemberRepository memberRepository = new MemberRepository();
    private final MemberOAuthRepository oauthRepository = new MemberOAuthRepository();

    public DefaultMemberOAuthService(Pool pool, PasswordHasher passwordHasher, BizIdGenerator idGenerator) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.passwordHasher = Objects.requireNonNull(passwordHasher, "passwordHasher");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
    }

    @Override
    public Future<Member> findMemberByOAuth(MallScope scope, OAuthProvider provider, String appId, String openId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(provider != null, "provider", "provider is required");
            String normAppId = requireNonBlank(appId, "appId", 64);
            String normOpenId = requireNonBlank(openId, "openId", 128);
            return oauthRepository.findByProviderOpenId(pool, scope.tenantId(), provider, normAppId, normOpenId)
                    .compose(binding -> {
                        if (binding == null) {
                            return Future.succeededFuture(null);
                        }
                        return memberRepository.findById(pool, scope.tenantId(), binding.memberId())
                                .compose(member -> {
                                    if (member.status() != MemberStatus.ACTIVE) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.MEMBER_FROZEN,
                                                "Member account is " + member.status().name()));
                                    }
                                    return memberRepository.touchLastLogin(
                                            pool, scope.tenantId(), member.id(), Instant.now());
                                });
                    });
        });
    }

    @Override
    public Future<Member> quickBindByMobile(MallScope scope, OAuthProvider provider, String appId, String openId,
                                            String unionId, String oauthNickname, String avatarUrl,
                                            String mobile, String rawPassword, String nicknameOverride) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(provider != null, "provider", "provider is required");
            String normAppId = requireNonBlank(appId, "appId", 64);
            String normOpenId = requireNonBlank(openId, "openId", 128);
            String normUnionId = normalizeOptional(unionId, 128);
            String normMobile = normalizeMobile(mobile);
            String normOauthNick = normalizeOptional(oauthNickname, 128);
            String normAvatar = normalizeOptional(avatarUrl, 512);

            return memberRepository.findByMobile(pool, scope.tenantId(), normMobile).compose(stored -> {
                if (stored != null) {
                    if (rawPassword == null || rawPassword.isEmpty()) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.INVALID_ARGUMENT, "password",
                                "Existing mobile account requires password verification to bind WeChat"));
                    }
                    return passwordHasher.matches(rawPassword, stored.passwordHash()).compose(matched -> {
                        if (!Boolean.TRUE.equals(matched)) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.INVALID_CREDENTIALS, "Invalid mobile or password"));
                        }
                        if (stored.member().status() != MemberStatus.ACTIVE) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MEMBER_FROZEN,
                                    "Member account is " + stored.member().status().name()));
                        }
                        return pool.withTransaction(conn -> oauthRepository.insert(
                                        conn, scope.tenantId(), stored.member().id(), provider,
                                        normAppId, normOpenId, normUnionId, normOauthNick, normAvatar)
                                .recover(DefaultMemberOAuthService::mapDuplicateConflict)
                                .compose(ignored -> memberRepository.touchLastLogin(
                                        conn, scope.tenantId(), stored.member().id(), Instant.now())));
                    });
                }

                String effectivePassword;
                if (rawPassword != null && !rawPassword.isBlank()) {
                    validatePassword(rawPassword);
                    effectivePassword = rawPassword;
                } else {
                    effectivePassword = randomPassword();
                }
                String effectiveNickname = resolveNickname(nicknameOverride, normOauthNick, normMobile);
                MallChannel channel = scope.channel() != null ? scope.channel() : MallChannel.H5;
                String memberNo = idGenerator.nextId("MBR");

                return passwordHasher.hash(effectivePassword).compose(hash ->
                        pool.withTransaction(conn -> memberRepository.insert(
                                        conn, scope.tenantId(), memberNo, normMobile, hash, effectiveNickname, channel)
                                .recover(cause -> {
                                    if (duplicate(cause)) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.MEMBER_MOBILE_EXISTS, "mobile",
                                                "Mobile number is already registered"));
                                    }
                                    return Future.failedFuture(cause);
                                })
                                .compose(member -> oauthRepository.insert(
                                                conn, scope.tenantId(), member.id(), provider,
                                                normAppId, normOpenId, normUnionId, normOauthNick, normAvatar)
                                        .recover(DefaultMemberOAuthService::mapDuplicateConflict)
                                        .compose(ignored -> memberRepository.touchLastLogin(
                                                conn, scope.tenantId(), member.id(), Instant.now())))));
            });
        });
    }

    @Override
    public Future<MemberOAuthBinding> bindExistingMember(MallScope scope, long memberId, OAuthProvider provider,
                                                         String appId, String openId, String unionId,
                                                         String nickname, String avatarUrl) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(provider != null, "provider", "provider is required");
            String normAppId = requireNonBlank(appId, "appId", 64);
            String normOpenId = requireNonBlank(openId, "openId", 128);
            String normUnionId = normalizeOptional(unionId, 128);
            String normNick = normalizeOptional(nickname, 128);
            String normAvatar = normalizeOptional(avatarUrl, 512);

            return pool.withTransaction(conn -> memberRepository.findById(conn, scope.tenantId(), memberId)
                    .compose(member -> {
                        if (member.status() != MemberStatus.ACTIVE) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MEMBER_FROZEN,
                                    "Member account is " + member.status().name()));
                        }
                        return oauthRepository.insert(
                                        conn, scope.tenantId(), memberId, provider,
                                        normAppId, normOpenId, normUnionId, normNick, normAvatar)
                                .recover(DefaultMemberOAuthService::mapDuplicateConflict);
                    }));
        });
    }

    @Override
    public Future<List<MemberOAuthBinding>> listBindings(MallScope scope, long memberId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            return oauthRepository.listByMember(pool, scope.tenantId(), memberId);
        });
    }

    @Override
    public Future<Boolean> unbind(MallScope scope, long memberId, OAuthProvider provider) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(provider != null, "provider", "provider is required");
            return pool.withTransaction(conn -> oauthRepository.deleteByMemberAndProvider(
                    conn, scope.tenantId(), memberId, provider));
        });
    }

    @Override
    public Future<String> findOpenIdForMember(MallScope scope, long memberId, OAuthProvider provider) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(provider != null, "provider", "provider is required");
            return oauthRepository.findOpenIdByMemberAndProvider(pool, scope.tenantId(), memberId, provider);
        });
    }

    private static <T> Future<T> mapDuplicateConflict(Throwable cause) {
        if (duplicate(cause)) {
            return Future.failedFuture(new MallException(
                    MallErrorCode.CONFLICT, "openId",
                    "WeChat account is already bound or member already has a binding for this provider"));
        }
        return Future.failedFuture(cause);
    }

    private static String normalizeMobile(String raw) {
        String mobile = raw == null ? "" : raw.strip();
        require(MOBILE_PATTERN.matcher(mobile).matches(), "mobile",
                "mobile must be a valid 11-digit mainland mobile number");
        return mobile;
    }

    private static void validatePassword(String rawPassword) {
        byte[] bytes = rawPassword.getBytes(StandardCharsets.UTF_8);
        require(bytes.length >= 8 && bytes.length <= 72, "password",
                "password must be between 8 and 72 UTF-8 bytes");
    }

    private static String randomPassword() {
        byte[] buf = new byte[18];
        RANDOM.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    private static String resolveNickname(String override, String oauthNick, String mobile) {
        String n = normalizeOptional(override, 100);
        if (n != null) {
            return n;
        }
        String o = normalizeOptional(oauthNick, 100);
        if (o != null) {
            return o;
        }
        return "Member_" + mobile.substring(mobile.length() - 4);
    }

    private static String requireNonBlank(String raw, String field, int maxLen) {
        String val = raw == null ? "" : raw.strip();
        require(!val.isEmpty(), field, field + " is required");
        require(val.length() <= maxLen, field, field + " exceeds max length " + maxLen);
        return val;
    }

    private static String normalizeOptional(String raw, int maxLen) {
        if (raw == null) {
            return null;
        }
        String val = raw.strip();
        if (val.isEmpty()) {
            return null;
        }
        return val.length() <= maxLen ? val : val.substring(0, maxLen);
    }
}
