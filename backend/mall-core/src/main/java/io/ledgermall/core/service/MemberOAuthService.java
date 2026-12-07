package io.ledgermall.core.service;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.internal.DefaultMemberOAuthService;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.Member;
import io.ledgermall.core.model.MemberOAuthBinding;
import io.ledgermall.core.model.OAuthProvider;
import io.ledgermall.core.spi.PasswordHasher;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;

/**
 * Member OAuth login, quick mobile binding, and binding management service.
 */
public interface MemberOAuthService {
    Future<Member> findMemberByOAuth(MallScope scope, OAuthProvider provider, String appId, String openId);

    Future<Member> quickBindByMobile(MallScope scope, OAuthProvider provider, String appId, String openId,
                                     String unionId, String oauthNickname, String avatarUrl,
                                     String mobile, String rawPassword, String nicknameOverride);

    Future<MemberOAuthBinding> bindExistingMember(MallScope scope, long memberId, OAuthProvider provider,
                                                  String appId, String openId, String unionId,
                                                  String nickname, String avatarUrl);

    Future<List<MemberOAuthBinding>> listBindings(MallScope scope, long memberId);

    Future<Boolean> unbind(MallScope scope, long memberId, OAuthProvider provider);

    Future<String> findOpenIdForMember(MallScope scope, long memberId, OAuthProvider provider);

    static MemberOAuthService create(Pool pool, PasswordHasher passwordHasher, BizIdGenerator idGenerator) {
        return new DefaultMemberOAuthService(pool, passwordHasher, idGenerator);
    }
}
