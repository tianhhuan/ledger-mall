package io.ledgermall.core.service;

import io.ledgermall.core.command.SaveMemberAddressCommand;
import io.ledgermall.core.internal.DefaultMemberAddressService;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.MemberAddress;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;

public interface MemberAddressService {
    int MAX_ADDRESSES_PER_MEMBER = 20;

    static MemberAddressService create(Pool pool) {
        return new DefaultMemberAddressService(pool);
    }

    Future<List<MemberAddress>> listAddresses(MallScope scope, long memberId);

    Future<MemberAddress> createAddress(MallScope scope, long memberId, SaveMemberAddressCommand command);

    Future<MemberAddress> updateAddress(MallScope scope, long memberId, long addressId, SaveMemberAddressCommand command);

    Future<List<MemberAddress>> deleteAddress(MallScope scope, long memberId, long addressId);

    Future<MemberAddress> setDefaultAddress(MallScope scope, long memberId, long addressId);
}
