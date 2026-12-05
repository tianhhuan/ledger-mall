package io.ledgermall.core.service;

import io.ledgermall.core.command.CreateShippingTemplateCommand;
import io.ledgermall.core.command.ListShippingTemplatesQuery;
import io.ledgermall.core.command.UpdateShippingTemplateCommand;
import io.ledgermall.core.internal.DefaultShippingTemplateService;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ShippingTemplateDetail;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;

public interface ShippingTemplateService {
    Future<ShippingTemplateDetail> createTemplate(MallScope scope, CreateShippingTemplateCommand command);

    Future<ShippingTemplateDetail> updateTemplate(MallScope scope, UpdateShippingTemplateCommand command);

    Future<PageResult<ShippingTemplateDetail>> listAdminTemplates(MallScope scope, ListShippingTemplatesQuery query);

    static ShippingTemplateService create(Pool pool, MerchantScopePolicy scopePolicy) {
        return new DefaultShippingTemplateService(pool, scopePolicy);
    }
}
