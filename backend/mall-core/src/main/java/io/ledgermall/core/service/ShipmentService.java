package io.ledgermall.core.service;

import io.adminplatform.infra.BizIdGenerator;
import io.ledgermall.core.command.CreateShipmentCommand;
import io.ledgermall.core.internal.DefaultShipmentService;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.ShipmentDetail;
import io.ledgermall.core.spi.MallOutboxPort;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.List;

public interface ShipmentService {
    Future<ShipmentDetail> createShipment(MallScope scope, String orderNo, CreateShipmentCommand command);

    Future<List<ShipmentDetail>> listAdminOrderShipments(MallScope scope, String orderNo);

    Future<List<ShipmentDetail>> listMemberOrderShipments(MallScope scope, long memberId, String orderNo);

    static ShipmentService create(Pool pool,
                                  MerchantScopePolicy scopePolicy,
                                  MallOutboxPort outboxPort,
                                  BizIdGenerator idGenerator) {
        return create(pool, scopePolicy, outboxPort, idGenerator,
                DefaultShipmentService.DEFAULT_AUTO_CONFIRM_SECONDS);
    }

    static ShipmentService create(Pool pool,
                                  MerchantScopePolicy scopePolicy,
                                  MallOutboxPort outboxPort,
                                  BizIdGenerator idGenerator,
                                  long autoConfirmSeconds) {
        return new DefaultShipmentService(pool, scopePolicy, outboxPort, idGenerator, autoConfirmSeconds);
    }
}
