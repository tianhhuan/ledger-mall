package io.ledgermall.core.internal;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.CreateCouponTemplateCommand;
import io.ledgermall.core.command.ListCouponTemplatesQuery;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.CouponDiscountType;
import io.ledgermall.core.model.CouponTemplate;
import io.ledgermall.core.model.CouponTemplateStatus;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.UserCoupon;
import io.ledgermall.core.model.UserCouponStatus;
import io.ledgermall.core.service.CouponService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.ledgermall.core.spi.PromoAllocationStrategy.FundingParty;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlConnection;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.*;

/**
 * Default reactive implementation of {@link CouponService}.
 */
public final class DefaultCouponService implements CouponService {
    private final Pool pool;
    private final MerchantScopePolicy scopePolicy;
    private final SqlMerchantGuard merchantGuard;
    private final BizIdGenerator idGenerator;
    private final CouponRepository repository = new CouponRepository();

    public DefaultCouponService(Pool pool, MerchantScopePolicy scopePolicy, BizIdGenerator idGenerator) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.scopePolicy = Objects.requireNonNull(scopePolicy, "scopePolicy");
        this.merchantGuard = new SqlMerchantGuard(scopePolicy);
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
    }

    @Override
    public Future<CouponTemplate> createTemplate(MallScope scope, CreateCouponTemplateCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            String templateCode = requireNonBlank(command.templateCode(), "templateCode", 64);
            String name = requireNonBlank(command.name(), "name", 128);
            require(command.discountType() != null, "discountType", "discountType is required");
            require(command.fundingParty() != null, "fundingParty", "fundingParty is required");
            if (!scope.isAdminPlatform()) {
                if (command.fundingParty() != FundingParty.MERCHANT) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.MERCHANT_SCOPE_DENIED, "fundingParty",
                            "Merchant coupon templates only support fundingParty=MERCHANT"));
                }
                require(command.platformShareBps() == 0, "platformShareBps",
                        "Merchant coupon templates require platformShareBps = 0");
            }
            validateFundingShare(command.fundingParty(), command.platformShareBps());
            require(command.thresholdCents() >= 0, "thresholdCents", "thresholdCents must be >= 0");
            require(command.discountValue() > 0, "discountValue", "discountValue must be positive");
            if (command.discountType() == CouponDiscountType.PERCENTAGE) {
                require(command.discountValue() <= 9_999L, "discountValue",
                        "PERCENTAGE discountValue (bps) must be between 1 and 9999");
            }
            require(command.maxDiscountCents() >= 0, "maxDiscountCents", "maxDiscountCents must be >= 0");
            require(command.totalQuota() > 0, "totalQuota", "totalQuota must be positive");
            require(command.perMemberLimit() > 0, "perMemberLimit", "perMemberLimit must be positive");
            require(command.validFrom() != null, "validFrom", "validFrom is required");
            require(command.validTo() != null, "validTo", "validTo is required");
            require(command.validTo().isAfter(command.validFrom()), "validTo", "validTo must be after validFrom");
            require(command.merchantId() == null || command.merchantId() >= 0, "merchantId",
                    "merchantId must be >= 0");

            return resolveTargetMerchantId(scope, command.merchantId()).compose(targetMerchantId -> {
                Future<Void> merchantCheck = targetMerchantId == 0L
                        ? Future.succeededFuture()
                        : repository.merchantExists(pool, scope.tenantId(), targetMerchantId).compose(exists ->
                                Boolean.TRUE.equals(exists)
                                        ? Future.succeededFuture()
                                        : Future.failedFuture(new MallException(
                                                MallErrorCode.MERCHANT_NOT_FOUND, "merchantId",
                                                "Merchant not found: " + targetMerchantId)));
                return merchantCheck.compose(ignored -> pool.withTransaction(conn -> repository.insertTemplate(
                                conn, scope.tenantId(), targetMerchantId, templateCode, name,
                                command.discountType(), command.fundingParty(), command.platformShareBps(),
                                command.thresholdCents(), command.discountValue(), command.maxDiscountCents(),
                                command.totalQuota(), command.perMemberLimit(),
                                command.validFrom(), command.validTo())))
                        .recover(cause -> {
                            if (duplicate(cause)) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.CONFLICT, "templateCode",
                                        "Coupon template code already exists: " + templateCode));
                            }
                            return Future.failedFuture(cause);
                        });
            });
        });
    }

    @Override
    public Future<PageResult<CouponTemplate>> listAdminTemplates(MallScope scope, ListCouponTemplatesQuery query) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(query != null, "query", "query is required");
            require(query.page() >= 1, "page", "page must be >= 1");
            require(query.pageSize() >= 1 && query.pageSize() <= 100, "pageSize", "pageSize must be between 1 and 100");
            return merchantGuard.requireReadScope(scope).compose(resolved -> {
                if (query.merchantId() != null && !resolved.platformGlobalRead()
                        && !Objects.equals(resolved.scopedMerchantId(), query.merchantId())) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.MERCHANT_SCOPE_DENIED, "merchantId",
                            "Cannot query coupon templates of another merchant"));
                }
                return merchantGuard.merchantFilter(scope, "merchant_id")
                        .compose(filter -> repository.listTemplates(pool, scope.tenantId(), filter, query));
            });
        });
    }

    @Override
    public Future<PageResult<CouponTemplate>> listStoreTemplates(MallScope scope, Long merchantId,
                                                                 int page, int pageSize) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(page >= 1, "page", "page must be >= 1");
            require(pageSize >= 1 && pageSize <= 100, "pageSize", "pageSize must be between 1 and 100");
            require(merchantId == null || merchantId >= 0, "merchantId", "merchantId must be >= 0");
            return repository.listStoreTemplates(pool, scope.tenantId(), merchantId, page, pageSize);
        });
    }

    @Override
    public Future<UserCoupon> claimCoupon(MallScope scope, long memberId, long templateId) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(templateId > 0, "templateId", "templateId must be positive");
            return pool.withTransaction(conn -> claimCouponWithConnection(conn, scope, memberId, templateId));
        });
    }

    @Override
    public Future<UserCoupon> claimCouponWithConnection(SqlConnection conn, MallScope scope, long memberId,
                                                        long templateId) {
        return checked(() -> {
            require(conn != null, "conn", "conn is required");
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            require(templateId > 0, "templateId", "templateId must be positive");
            return repository.incrementIssuedQuota(conn, scope.tenantId(), templateId)
                    .compose(rows -> {
                        if (rows == 0) {
                            return repository.findTemplateById(conn, scope.tenantId(), templateId).compose(tpl -> {
                                if (tpl == null) {
                                    return Future.failedFuture(new MallException(
                                            MallErrorCode.COUPON_TEMPLATE_NOT_FOUND, "templateId",
                                            "Coupon template not found: " + templateId));
                                }
                                if (tpl.status() != CouponTemplateStatus.ACTIVE) {
                                    return Future.failedFuture(new MallException(
                                            MallErrorCode.COUPON_NOT_AVAILABLE, "templateId",
                                            "Coupon template is not active: " + tpl.status()));
                                }
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.COUPON_QUOTA_EXCEEDED, "templateId",
                                        "Coupon template quota exceeded: " + templateId));
                            });
                        }
                        return repository.findTemplateById(conn, scope.tenantId(), templateId).compose(tpl -> {
                            if (Instant.now().isAfter(tpl.validTo())) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.COUPON_NOT_AVAILABLE, "templateId",
                                        "Coupon template has already expired"));
                            }
                            return repository.countMemberClaims(conn, scope.tenantId(), templateId, memberId)
                                    .compose(claimed -> {
                                        if (claimed >= tpl.perMemberLimit()) {
                                            return Future.failedFuture(new MallException(
                                                    MallErrorCode.COUPON_CLAIM_LIMIT_EXCEEDED, "templateId",
                                                    "Member claim limit exceeded for template: " + templateId));
                                        }
                                        String couponNo = idGenerator.nextId("CPN");
                                        return repository.insertUserCoupon(conn, scope.tenantId(), couponNo, tpl, memberId);
                                    });
                        });
                    });
        });
    }

    @Override
    public Future<List<UserCoupon>> listMemberCoupons(MallScope scope, long memberId, UserCouponStatus optionalStatus) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(memberId > 0, "memberId", "memberId must be positive");
            return repository.listMemberCoupons(pool, scope.tenantId(), memberId, optionalStatus);
        });
    }

    private Future<Long> resolveTargetMerchantId(MallScope scope, Long requestedMerchantId) {
        return scopePolicy.resolveScope(scope).compose(resolved -> {
            if (requestedMerchantId == null) {
                if (resolved.platformGlobalRead()) {
                    return Future.succeededFuture(0L);
                }
                return Future.succeededFuture(resolved.scopedMerchantId());
            }
            if (requestedMerchantId == 0L) {
                if (!resolved.platformGlobalRead()) {
                    return Future.failedFuture(new MallException(
                            MallErrorCode.MERCHANT_SCOPE_DENIED, "merchantId",
                            "Only platform-wide scope may create platform coupons (merchantId=0)"));
                }
                return Future.succeededFuture(0L);
            }
            return merchantGuard.assertWriteAllowed(scope, requestedMerchantId).map(requestedMerchantId);
        });
    }

    private static void validateFundingShare(FundingParty fundingParty, int platformShareBps) {
        switch (fundingParty) {
            case PLATFORM -> require(platformShareBps == 10_000, "platformShareBps",
                    "PLATFORM funding requires platformShareBps = 10000");
            case MERCHANT -> require(platformShareBps == 0, "platformShareBps",
                    "MERCHANT funding requires platformShareBps = 0");
            case SHARED -> require(platformShareBps >= 1 && platformShareBps <= 9_999, "platformShareBps",
                    "SHARED funding requires platformShareBps between 1 and 9999");
        }
    }
}
