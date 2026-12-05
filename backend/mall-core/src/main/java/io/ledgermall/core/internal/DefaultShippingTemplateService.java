package io.ledgermall.core.internal;

import io.ledgermall.core.command.CreateShippingTemplateCommand;
import io.ledgermall.core.command.ListShippingTemplatesQuery;
import io.ledgermall.core.command.ShippingTemplateRuleSpec;
import io.ledgermall.core.command.UpdateShippingTemplateCommand;
import io.ledgermall.core.error.MallErrorCode;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.PageResult;
import io.ledgermall.core.model.ShippingTemplateDetail;
import io.ledgermall.core.service.ShippingFeeCalculator;
import io.ledgermall.core.service.ShippingTemplateService;
import io.ledgermall.core.service.SqlMerchantGuard;
import io.ledgermall.core.spi.MerchantScopePolicy;
import io.vertx.core.Future;
import io.vertx.sqlclient.Pool;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import static io.ledgermall.core.internal.MallSql.*;

public final class DefaultShippingTemplateService implements ShippingTemplateService {
    private final Pool pool;
    private final SqlMerchantGuard merchantGuard;
    private final ShippingTemplateRepository repository = new ShippingTemplateRepository();
    private final ProductRepository productRepository = new ProductRepository();

    public DefaultShippingTemplateService(Pool pool, MerchantScopePolicy scopePolicy) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.merchantGuard = new SqlMerchantGuard(Objects.requireNonNull(scopePolicy, "scopePolicy"));
    }

    @Override
    public Future<ShippingTemplateDetail> createTemplate(MallScope scope, CreateShippingTemplateCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            String templateCode = requireNonBlank(command.templateCode(), "templateCode", 64);
            String name = requireNonBlank(command.name(), "name", 128);
            require(command.chargeType() != null, "chargeType", "chargeType is required");
            require(command.freeThresholdCents() >= 0, "freeThresholdCents", "freeThresholdCents must be >= 0");
            List<ShippingTemplateRuleSpec> normalizedRules = validateAndNormalizeRules(command.rules());

            return merchantGuard.resolveWriteMerchantId(scope, command.merchantId()).compose(merchantId ->
                    productRepository.findMerchant(pool, scope.tenantId(), merchantId).compose(meta -> {
                        if (meta == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MERCHANT_NOT_FOUND, "merchantId",
                                    "Merchant does not exist: " + merchantId));
                        }
                        if (!"ACTIVE".equals(meta.status())) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.MERCHANT_SCOPE_DENIED, "merchantId",
                                    "Merchant is not ACTIVE: " + merchantId));
                        }
                        return pool.withTransaction(conn -> repository.insertTemplate(
                                        conn, scope.tenantId(), merchantId, templateCode, name,
                                        command.chargeType(), command.freeThresholdCents())
                                .compose(tpl -> repository.replaceRules(
                                                conn, scope.tenantId(), tpl.id(), normalizedRules)
                                        .compose(ignored -> repository.findRulesByTemplateId(
                                                conn, scope.tenantId(), tpl.id()))
                                        .map(rules -> new ShippingTemplateDetail(tpl, rules))))
                                .recover(cause -> {
                                    if (duplicateConstraint(cause, "uk_mall_ship_tpl_code")) {
                                        return Future.failedFuture(new MallException(
                                                MallErrorCode.SHIPPING_TEMPLATE_CODE_EXISTS, "templateCode",
                                                "Shipping template code already exists: " + templateCode));
                                    }
                                    return Future.failedFuture(cause);
                                });
                    }));
        });
    }

    @Override
    public Future<ShippingTemplateDetail> updateTemplate(MallScope scope, UpdateShippingTemplateCommand command) {
        return checked(() -> {
            require(scope != null, "scope", "scope is required");
            require(command != null, "command", "command is required");
            require(command.templateId() > 0, "templateId", "templateId must be positive");
            String name = requireNonBlank(command.name(), "name", 128);
            require(command.chargeType() != null, "chargeType", "chargeType is required");
            require(command.freeThresholdCents() >= 0, "freeThresholdCents", "freeThresholdCents must be >= 0");
            require(command.status() != null, "status", "status is required");
            require(command.version() >= 1, "version", "version must be >= 1");
            List<ShippingTemplateRuleSpec> normalizedRules = validateAndNormalizeRules(command.rules());

            return pool.withTransaction(conn -> repository.lockById(conn, scope.tenantId(), command.templateId())
                    .compose(current -> {
                        if (current == null) {
                            return Future.failedFuture(new MallException(
                                    MallErrorCode.SHIPPING_TEMPLATE_NOT_FOUND, "templateId",
                                    "Shipping template not found: " + command.templateId()));
                        }
                        return merchantGuard.assertWriteAllowed(scope, current.merchantId()).compose(ignored -> {
                            if (current.version() != command.version()) {
                                return Future.failedFuture(new MallException(
                                        MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                        "Shipping template was concurrently modified"));
                            }
                            return repository.updateTemplate(
                                            conn, scope.tenantId(), current.id(), name, command.chargeType(),
                                            command.freeThresholdCents(), command.status(), command.version())
                                    .compose(updated -> {
                                        if (!updated) {
                                            return Future.failedFuture(new MallException(
                                                    MallErrorCode.OPTIMISTIC_LOCK_CONFLICT, "version",
                                                    "Shipping template was concurrently modified"));
                                        }
                                        return repository.replaceRules(
                                                        conn, scope.tenantId(), current.id(), normalizedRules)
                                                .compose(v -> Future.all(
                                                        repository.findById(conn, scope.tenantId(), current.id()),
                                                        repository.findRulesByTemplateId(
                                                                conn, scope.tenantId(), current.id())))
                                                .map(all -> new ShippingTemplateDetail(
                                                        all.resultAt(0), all.resultAt(1)));
                                    });
                        });
                    }));
        });
    }

    @Override
    public Future<PageResult<ShippingTemplateDetail>> listAdminTemplates(MallScope scope,
                                                                         ListShippingTemplatesQuery query) {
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
                            "Cannot query shipping templates of another merchant"));
                }
                return merchantGuard.merchantFilter(scope, "merchant_id")
                        .compose(filter -> repository.listAdmin(pool, scope.tenantId(), filter, query));
            });
        });
    }

    private static List<ShippingTemplateRuleSpec> validateAndNormalizeRules(List<ShippingTemplateRuleSpec> rawRules) {
        require(rawRules != null && !rawRules.isEmpty(), "rules", "At least one shipping rule is required");
        var seenRegions = new HashSet<String>();
        var normalized = new ArrayList<ShippingTemplateRuleSpec>(rawRules.size());
        boolean hasDefault = false;
        for (ShippingTemplateRuleSpec rule : rawRules) {
            require(rule != null, "rules", "Rule entry must not be null");
            String regionCode = requireNonBlank(rule.regionCode(), "rules.regionCode", 32);
            require(seenRegions.add(regionCode), "rules.regionCode",
                    "Duplicate regionCode in shipping template rules: " + regionCode);
            require(rule.firstUnit() >= 1, "rules.firstUnit", "firstUnit must be >= 1");
            require(rule.firstFeeCents() >= 0, "rules.firstFeeCents", "firstFeeCents must be >= 0");
            require(rule.extraUnit() >= 1, "rules.extraUnit", "extraUnit must be >= 1");
            require(rule.extraFeeCents() >= 0, "rules.extraFeeCents", "extraFeeCents must be >= 0");
            if (ShippingFeeCalculator.DEFAULT_REGION.equals(regionCode)) {
                hasDefault = true;
            }
            normalized.add(new ShippingTemplateRuleSpec(
                    regionCode, rule.firstUnit(), rule.firstFeeCents(), rule.extraUnit(), rule.extraFeeCents()));
        }
        require(hasDefault, "rules", "Shipping template rules must include regionCode = DEFAULT");
        return List.copyOf(normalized);
    }
}
