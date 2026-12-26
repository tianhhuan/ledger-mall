package io.ledgermall.core.service;

import io.ledgermall.core.internal.DefaultPickupService;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OrderDetail;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.PickupModels;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;

public interface PickupService {
    Future<PickupModels.Setting> getSetting(MallScope scope);

    Future<PickupModels.Setting> updateSetting(MallScope scope, boolean enabled, Long expectedVersion);

    Future<PageResult<PickupModels.Store>> listStores(MallScope scope, Long merchantId,
                                                      PickupModels.StoreStatus status, int page, int pageSize);

    Future<PickupModels.Store> createStore(MallScope scope, Long merchantId, PickupModels.StoreCommand command);

    Future<PickupModels.Store> getStore(MallScope scope, long storeId);

    Future<PickupModels.Store> updateStore(MallScope scope, long storeId, long version,
                                           PickupModels.StoreCommand command);

    Future<PickupModels.Store> replaceStoreProducts(MallScope scope, long storeId, List<Long> spuIds);

    Future<PickupModels.Staff> createStaff(MallScope scope, long storeId, PickupModels.StaffCommand command);

    Future<PickupModels.Staff> updateStaff(MallScope scope, long staffId, long version,
                                           PickupModels.StaffCommand command);

    Future<PickupModels.Staff> disableStaff(MallScope scope, long staffId);

    Future<PickupModels.Options> getStorefrontOptions(MallScope scope, Long merchantId, List<Long> spuIds);

    Future<PickupModels.Credential> issuePickupCredential(MallScope scope, long memberId, String orderNo);

    Future<PickupModels.VerificationPreview> lookupPickupVerification(MallScope scope, String code, Long storeId);

    Future<OrderDetail> confirmPickupVerification(MallScope scope, String code, Long storeId,
                                                   String orderNo, Long previewId);

    Future<PageResult<PickupModels.VerifyLog>> listPickupVerificationLogs(MallScope scope, Long storeId,
                                                                           int page, int pageSize);

    static PickupService create(Pool pool, OrderService orderService) {
        return new DefaultPickupService(pool, orderService);
    }
}
