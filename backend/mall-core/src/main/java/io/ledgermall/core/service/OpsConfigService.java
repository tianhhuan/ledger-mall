package io.ledgermall.core.service;

import io.ledgermall.core.internal.DefaultOpsConfigService;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.OpsConfigModels.OpsSlot;
import io.ledgermall.core.model.OpsConfigModels.OpsSlotType;
import io.ledgermall.core.model.OpsConfigModels.PlatformAgreement;
import io.ledgermall.core.model.PageResult;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.time.Instant;
import java.util.List;

/**
 * Service managing structured storefront operational slots (Banner / Kingkong / Featured)
 * and published platform agreements.
 */
public interface OpsConfigService {

    Future<PageResult<OpsSlot>> listAdminSlots(MallScope scope, OpsSlotType slotType,
                                               String status, int page, int pageSize);

    Future<OpsSlot> createSlot(MallScope scope, OpsSlotType slotType, String title, String subtitle,
                               String imageUrl, String linkUrl, Long spuId, int sortOrder,
                               String status, Instant startAt, Instant endAt);

    Future<OpsSlot> updateSlot(MallScope scope, long id, OpsSlotType slotType, String title, String subtitle,
                               String imageUrl, String linkUrl, Long spuId, int sortOrder,
                               String status, Instant startAt, Instant endAt, long version);

    Future<Boolean> deleteSlot(MallScope scope, long id);

    Future<List<OpsSlot>> listStoreSlots(MallScope scope, OpsSlotType slotType);

    Future<List<PlatformAgreement>> listAdminAgreements(MallScope scope);

    Future<PlatformAgreement> upsertAgreement(MallScope scope, String agreementCode, String title,
                                              String content, String versionNo, String status);

    Future<List<PlatformAgreement>> listStoreAgreements(MallScope scope);

    Future<PlatformAgreement> getStoreAgreement(MallScope scope, String agreementCode);

    static OpsConfigService create(Pool pool) {
        return new DefaultOpsConfigService(pool);
    }
}
