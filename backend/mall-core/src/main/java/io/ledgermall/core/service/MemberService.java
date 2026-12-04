package io.ledgermall.core.service;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.ListMembersQuery;
import io.ledgermall.core.command.LoginMemberCommand;
import io.ledgermall.core.command.RegisterMemberCommand;
import io.ledgermall.core.internal.DefaultMemberService;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.Member;
import io.ledgermall.core.model.MemberStatus;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.spi.PasswordHasher;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;

/**
 * Member lifecycle service contract in mall-core.
 */
public interface MemberService {
    Future<Member> register(MallScope scope, RegisterMemberCommand command);

    Future<Member> authenticate(MallScope scope, LoginMemberCommand command);

    Future<Member> getById(MallScope scope, long memberId);

    Future<PageResult<Member>> listMembers(MallScope scope, ListMembersQuery query);

    Future<Member> updateStatus(MallScope scope, long memberId, MemberStatus targetStatus);

    static MemberService create(Pool pool, PasswordHasher passwordHasher, BizIdGenerator idGenerator) {
        return new DefaultMemberService(pool, passwordHasher, idGenerator);
    }
}
