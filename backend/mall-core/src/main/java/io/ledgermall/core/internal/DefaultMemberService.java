package io.ledgermall.core.internal;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.ListMembersQuery;
import io.ledgermall.core.command.LoginMemberCommand;
import io.ledgermall.core.command.RegisterMemberCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.Member;
import io.ledgermall.core.model.MemberStatus;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.service.MemberService;
import io.ledgermall.core.spi.PasswordHasher;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

import static io.ledgermall.core.internal.MallSql.*;

/**
 * Default reactive implementation of {@link MemberService}.
 */
public final class DefaultMemberService implements MemberService {
    private static final Pattern MOBILE_PATTERN = Pattern.compile("^1[3-9][0-9]{9}$");

    private final Pool pool;
    private final PasswordHasher passwordHasher;
    private final BizIdGenerator idGenerator;
    private final MemberRepository repository = new MemberRepository();

    public DefaultMemberService(Pool pool, PasswordHasher passwordHasher, BizIdGenerator idGenerator) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.passwordHasher = Objects.requireNonNull(passwordHasher, "passwordHasher");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
    }

    @Override
    public Future<Member> register(MallScope scope, RegisterMemberCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            String mobile = normalizeMobile(command.mobile());
            validateRawPassword(command.rawPassword());
            String nickname = normalizeNickname(command.nickname(), mobile);
            MallChannel channel = command.registerChannel() != null ? command.registerChannel() : scope.channel();
            String memberNo = idGenerator.nextId("MBR");
            return passwordHasher.hash(command.rawPassword()).compose(hash ->
                    pool.withTransaction(conn -> repository.insert(
                            conn, scope.tenantId(), memberNo, mobile, hash, nickname, channel))
                            .recover(cause -> {
                                if (duplicate(cause)) {
                                    return Future.failedFuture(new MallException(
                                            MallErrorCode.MEMBER_MOBILE_EXISTS, "mobile",
                                            "Mobile number is already registered"));
                                }
                                return Future.failedFuture(cause);
                            }));
        });
    }

    @Override
    public Future<Member> authenticate(MallScope scope, LoginMemberCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            String mobile = command.mobile() == null ? "" : command.mobile().strip();
            require(!mobile.isEmpty(), "mobile", "mobile is required");
            require(command.rawPassword() != null && !command.rawPassword().isEmpty(), "password", "password is required");
            return repository.findByMobile(pool, scope.tenantId(), mobile).compose(stored -> {
                if (stored == null) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.INVALID_CREDENTIALS, "Invalid mobile or password"));
                }
                return passwordHasher.matches(command.rawPassword(), stored.passwordHash()).compose(matched -> {
                    if (!Boolean.TRUE.equals(matched)) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.INVALID_CREDENTIALS, "Invalid mobile or password"));
                    }
                    if (stored.member().status() != MemberStatus.ACTIVE) {
                        return Future.failedFuture(new MallException(
                                MallErrorCode.MEMBER_FROZEN,
                                "Member account is " + stored.member().status().name()));
                    }
                    return repository.touchLastLogin(pool, scope.tenantId(), stored.member().id(), Instant.now());
                });
            });
        });
    }

    @Override
    public Future<Member> getById(MallScope scope, long memberId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            return repository.findById(pool, scope.tenantId(), memberId);
        });
    }

    @Override
    public Future<PageResult<Member>> listMembers(MallScope scope, ListMembersQuery query) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(query != null, "query", "query is required");
            return repository.list(pool, scope.tenantId(), query);
        });
    }

    @Override
    public Future<Member> updateStatus(MallScope scope, long memberId, MemberStatus targetStatus) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(targetStatus != null, "status", "status is required");
            return pool.withTransaction(conn -> repository.updateStatus(conn, scope.tenantId(), memberId, targetStatus));
        });
    }

    private static String normalizeMobile(String mobile) {
        String trimmed = mobile == null ? null : mobile.strip();
        if (trimmed == null || !MOBILE_PATTERN.matcher(trimmed).matches()) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "mobile", "Invalid mobile number format");
        }
        return trimmed;
    }

    private static void validateRawPassword(String rawPassword) {
        if (rawPassword == null || rawPassword.length() < 6) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "password",
                    "Password must contain at least 6 characters");
        }
        if (rawPassword.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "password",
                    "Password exceeds 72 UTF-8 bytes");
        }
    }

    private static String normalizeNickname(String nickname, String mobile) {
        if (nickname == null || nickname.isBlank()) {
            return "会员" + mobile.substring(Math.max(0, mobile.length() - 4));
        }
        String trimmed = nickname.strip();
        if (trimmed.codePointCount(0, trimmed.length()) > 100) {
            throw new MallException(MallErrorCode.INVALID_ARGUMENT, "nickname",
                    "Nickname exceeds 100 characters");
        }
        return trimmed;
    }
}
