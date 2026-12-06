package io.ledgermall.core.service;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.CreateCouponTemplateCommand;
import io.ledgermall.core.command.ListCouponTemplatesQuery;
import io.ledgermall.core.internal.DefaultCouponService;
import io.ledgermall.core.model.CouponTemplate;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.UserCoupon;
import io.ledgermall.core.model.UserCouponStatus;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.SqlConnection;
import java.util.List;

/**
 * Coupon template management and member coupon claim service contract.
 */
public interface CouponService {
    Future<CouponTemplate> createTemplate(MallScope scope, CreateCouponTemplateCommand command);

    Future<PageResult<CouponTemplate>> listAdminTemplates(MallScope scope, ListCouponTemplatesQuery query);

    Future<PageResult<CouponTemplate>> listStoreTemplates(MallScope scope, Long merchantId, int page, int pageSize);

    Future<UserCoupon> claimCoupon(MallScope scope, long memberId, long templateId);

    Future<UserCoupon> claimCouponWithConnection(SqlConnection conn, MallScope scope, long memberId, long templateId);

    Future<List<UserCoupon>> listMemberCoupons(MallScope scope, long memberId, UserCouponStatus optionalStatus);

    static CouponService create(Pool pool, MerchantScopePolicy scopePolicy, BizIdGenerator idGenerator) {
        return new DefaultCouponService(pool, scopePolicy, idGenerator);
    }
}
