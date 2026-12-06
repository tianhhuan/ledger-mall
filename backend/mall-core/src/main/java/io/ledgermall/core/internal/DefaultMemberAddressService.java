package io.ledgermall.core.internal;

import io.ledgermall.core.command.SaveMemberAddressCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.internal.RegionRepository.RegionRow;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.MemberAddress;
import io.ledgermall.core.service.MemberAddressService;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlConnection;
import java.util.List;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.*;

public final class DefaultMemberAddressService implements MemberAddressService {
    private final Pool pool;
    private final MemberAddressRepository addressRepository = new MemberAddressRepository();
    private final RegionRepository regionRepository = new RegionRepository();

    public DefaultMemberAddressService(Pool pool) {
        this.pool = Objects.requireNonNull(pool, "pool");
    }

    @Override
    public Future<List<MemberAddress>> listAddresses(MallScope scope, long memberId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            return addressRepository.listActiveByMember(pool, scope.tenantId(), memberId);
        });
    }

    @Override
    public Future<MemberAddress> createAddress(MallScope scope, long memberId, SaveMemberAddressCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            ValidatedCommand validated = validateCommand(command);

            return pool.withTransaction(conn -> addressRepository.lockMember(conn, scope.tenantId(), memberId)
                    .compose(exists -> {
                        if (!Boolean.TRUE.equals(exists)) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MEMBER_NOT_FOUND, "memberId", "Member does not exist: " + memberId));
                        }
                        return resolveRegions(conn, validated.provinceId(), validated.cityId(), validated.districtId())
                                .compose(regions -> addressRepository.countActiveByMember(conn, scope.tenantId(), memberId)
                                        .compose(count -> {
                                            if (count >= MAX_ADDRESSES_PER_MEMBER) {
                                                return Future.failedFuture(new MallException(
                                                        MallErrorCode.ADDRESS_LIMIT_EXCEEDED, "address",
                                                        "Maximum " + MAX_ADDRESSES_PER_MEMBER
                                                                + " shipping addresses allowed per member"));
                                            }
                                            boolean makeDefault = count == 0L || validated.isDefault();
                                            Future<Void> clearFuture = makeDefault
                                                    ? addressRepository.clearDefaultForMember(
                                                            conn, scope.tenantId(), memberId)
                                                    : Future.succeededFuture();
                                            return clearFuture.compose(ignored -> addressRepository.insert(
                                                    conn, scope.tenantId(), memberId,
                                                    validated.receiverName(), validated.receiverMobile(),
                                                    regions.province().id(), regions.province().name(),
                                                    regions.province().areaCode(),
                                                    regions.city().id(), regions.city().name(),
                                                    regions.city().areaCode(),
                                                    regions.district().id(), regions.district().name(),
                                                    regions.district().areaCode(),
                                                    validated.detailAddress(), validated.postalCode(), makeDefault));
                                        }));
                    }));
        });
    }

    @Override
    public Future<MemberAddress> updateAddress(MallScope scope, long memberId, long addressId,
                                               SaveMemberAddressCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            require(addressId > 0L, "addressId", "addressId must be positive");
            ValidatedCommand validated = validateCommand(command);

            return pool.withTransaction(conn -> addressRepository.lockMember(conn, scope.tenantId(), memberId)
                    .compose(memberExists -> {
                        if (!Boolean.TRUE.equals(memberExists)) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MEMBER_NOT_FOUND, "memberId", "Member does not exist: " + memberId));
                        }
                        return addressRepository.findActiveById(conn, scope.tenantId(), memberId, addressId)
                                .compose(existing -> {
                                    if (existing == null) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.ADDRESS_NOT_FOUND, "id",
                                                "Shipping address not found: " + addressId));
                                    }
                                    return resolveRegions(conn, validated.provinceId(), validated.cityId(),
                                            validated.districtId()).compose(regions -> {
                                        if (validated.isDefault()) {
                                            return addressRepository.clearDefaultForMember(
                                                            conn, scope.tenantId(), memberId)
                                                    .compose(ignored -> addressRepository.update(
                                                            conn, scope.tenantId(), memberId, addressId,
                                                            validated.receiverName(), validated.receiverMobile(),
                                                            regions.province().id(), regions.province().name(),
                                                            regions.province().areaCode(),
                                                            regions.city().id(), regions.city().name(),
                                                            regions.city().areaCode(),
                                                            regions.district().id(), regions.district().name(),
                                                            regions.district().areaCode(),
                                                            validated.detailAddress(), validated.postalCode(), true));
                                        }
                                        if (!existing.isDefault()) {
                                            return addressRepository.update(
                                                    conn, scope.tenantId(), memberId, addressId,
                                                    validated.receiverName(), validated.receiverMobile(),
                                                    regions.province().id(), regions.province().name(),
                                                    regions.province().areaCode(),
                                                    regions.city().id(), regions.city().name(),
                                                    regions.city().areaCode(),
                                                    regions.district().id(), regions.district().name(),
                                                    regions.district().areaCode(),
                                                    validated.detailAddress(), validated.postalCode(), false);
                                        }
                                        // Existing was default and caller requested isDefault=false:
                                        // if another active address exists, promote latest one; otherwise keep default.
                                        return addressRepository.findLatestActiveExcluding(
                                                        conn, scope.tenantId(), memberId, addressId)
                                                .compose(fallback -> {
                                                    if (fallback == null) {
                                                        return addressRepository.update(
                                                                conn, scope.tenantId(), memberId, addressId,
                                                                validated.receiverName(), validated.receiverMobile(),
                                                                regions.province().id(), regions.province().name(),
                                                                regions.province().areaCode(),
                                                                regions.city().id(), regions.city().name(),
                                                                regions.city().areaCode(),
                                                                regions.district().id(), regions.district().name(),
                                                                regions.district().areaCode(),
                                                                validated.detailAddress(), validated.postalCode(), true);
                                                    }
                                                    return addressRepository.markAsDefault(
                                                                    conn, scope.tenantId(), memberId, fallback.id())
                                                            .compose(ignored -> addressRepository.update(
                                                                    conn, scope.tenantId(), memberId, addressId,
                                                                    validated.receiverName(), validated.receiverMobile(),
                                                                    regions.province().id(), regions.province().name(),
                                                                    regions.province().areaCode(),
                                                                    regions.city().id(), regions.city().name(),
                                                                    regions.city().areaCode(),
                                                                    regions.district().id(), regions.district().name(),
                                                                    regions.district().areaCode(),
                                                                    validated.detailAddress(), validated.postalCode(),
                                                                    false));
                                                });
                                    });
                                });
                    }));
        });
    }

    @Override
    public Future<List<MemberAddress>> deleteAddress(MallScope scope, long memberId, long addressId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            require(addressId > 0L, "addressId", "addressId must be positive");

            return pool.withTransaction(conn -> addressRepository.lockMember(conn, scope.tenantId(), memberId)
                    .compose(memberExists -> {
                        if (!Boolean.TRUE.equals(memberExists)) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MEMBER_NOT_FOUND, "memberId", "Member does not exist: " + memberId));
                        }
                        return addressRepository.findActiveById(conn, scope.tenantId(), memberId, addressId)
                                .compose(existing -> {
                                    if (existing == null) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.ADDRESS_NOT_FOUND, "id",
                                                "Shipping address not found: " + addressId));
                                    }
                                    return addressRepository.softDelete(conn, scope.tenantId(), memberId, addressId)
                                            .compose(ignored -> {
                                                if (!existing.isDefault()) {
                                                    return Future.succeededFuture();
                                                }
                                                return addressRepository.findLatestActive(
                                                                conn, scope.tenantId(), memberId)
                                                        .compose(nextDefault -> nextDefault == null
                                                                ? Future.succeededFuture()
                                                                : addressRepository.markAsDefault(
                                                                        conn, scope.tenantId(), memberId,
                                                                        nextDefault.id()));
                                            })
                                            .compose(ignored -> addressRepository.listActiveByMember(
                                                    conn, scope.tenantId(), memberId));
                                });
                    }));
        });
    }

    @Override
    public Future<MemberAddress> setDefaultAddress(MallScope scope, long memberId, long addressId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0L, "memberId", "memberId must be positive");
            require(addressId > 0L, "addressId", "addressId must be positive");

            return pool.withTransaction(conn -> addressRepository.lockMember(conn, scope.tenantId(), memberId)
                    .compose(memberExists -> {
                        if (!Boolean.TRUE.equals(memberExists)) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MEMBER_NOT_FOUND, "memberId", "Member does not exist: " + memberId));
                        }
                        return addressRepository.findActiveById(conn, scope.tenantId(), memberId, addressId)
                                .compose(existing -> {
                                    if (existing == null) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.ADDRESS_NOT_FOUND, "id",
                                                "Shipping address not found: " + addressId));
                                    }
                                    return addressRepository.clearDefaultForMember(conn, scope.tenantId(), memberId)
                                            .compose(ignored -> addressRepository.markAsDefault(
                                                    conn, scope.tenantId(), memberId, addressId))
                                            .compose(ignored -> addressRepository.findActiveById(
                                                    conn, scope.tenantId(), memberId, addressId));
                                });
                    }));
        });
    }

    private Future<ResolvedRegions> resolveRegions(SqlConnection conn, long provinceId, long cityId, long districtId) {
        return Future.all(
                        regionRepository.findActiveById(conn, provinceId),
                        regionRepository.findActiveById(conn, cityId),
                        regionRepository.findActiveById(conn, districtId))
                .map(all -> {
                    RegionRow p = all.resultAt(0);
                    RegionRow c = all.resultAt(1);
                    RegionRow d = all.resultAt(2);
                    if (p == null || p.level() != 1 || p.parentId() != 0L) {
                        throw new MallException(MallErrorCode.REGION_INVALID, "provinceId",
                                "Invalid provinceId: " + provinceId);
                    }
                    if (c == null || c.level() != 2 || c.parentId() != p.id()) {
                        throw new MallException(MallErrorCode.REGION_INVALID, "cityId",
                                "Invalid cityId " + cityId + " for provinceId " + provinceId);
                    }
                    if (d == null || d.level() != 3 || d.parentId() != c.id()) {
                        throw new MallException(MallErrorCode.REGION_INVALID, "districtId",
                                "Invalid districtId " + districtId + " for cityId " + cityId);
                    }
                    return new ResolvedRegions(p, c, d);
                });
    }

    private static ValidatedCommand validateCommand(SaveMemberAddressCommand command) {
        require(command != null, "command", "command is required");
        String receiverName = requireNonBlank(command.receiverName(), "receiverName", 64);
        String receiverMobile = requireNonBlank(command.receiverMobile(), "receiverMobile", 32);
        require(command.provinceId() > 0L, "provinceId", "provinceId must be positive");
        require(command.cityId() > 0L, "cityId", "cityId must be positive");
        require(command.districtId() > 0L, "districtId", "districtId must be positive");
        String detailAddress = requireNonBlank(command.detailAddress(), "detailAddress", 255);
        String postalCode = command.postalCode() == null || command.postalCode().isBlank()
                ? null : requireNonBlank(command.postalCode(), "postalCode", 16);
        return new ValidatedCommand(receiverName, receiverMobile, command.provinceId(), command.cityId(),
                command.districtId(), detailAddress, postalCode, command.isDefault());
    }

    private record ValidatedCommand(
            String receiverName,
            String receiverMobile,
            long provinceId,
            long cityId,
            long districtId,
            String detailAddress,
            String postalCode,
            boolean isDefault) {}

    private record ResolvedRegions(RegionRow province, RegionRow city, RegionRow district) {}
}
