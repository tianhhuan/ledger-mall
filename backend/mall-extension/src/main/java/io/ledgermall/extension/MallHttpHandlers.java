package io.ledgermall.extension;

import io.adminplatform.api.ApiException;
import io.adminplatform.api.AuthPrincipal;
import io.adminplatform.api.TenantScope;
import io.ledgermall.core.command.AddSkuCommand;
import io.ledgermall.core.command.AdjustInventoryCommand;
import io.ledgermall.core.command.AuditSpuCommand;
import io.ledgermall.core.command.CreateCategoryCommand;
import io.ledgermall.core.command.CreateCouponTemplateCommand;
import io.ledgermall.core.command.CreateSkuSpec;
import io.ledgermall.core.command.CreateSpuCommand;
import io.ledgermall.core.command.ListAdminSpusQuery;
import io.ledgermall.core.command.ListCouponTemplatesQuery;
import io.ledgermall.core.command.ListMembersQuery;
import io.ledgermall.core.command.ListOrdersQuery;
import io.ledgermall.core.command.ListStoreSpusQuery;
import io.ledgermall.core.command.LoginMemberCommand;
import io.ledgermall.core.command.OrderLineInput;
import io.ledgermall.core.command.PlaceOrderCommand;
import io.ledgermall.core.command.PreviewOrderCommand;
import io.ledgermall.core.command.RegisterMemberCommand;
import io.ledgermall.core.command.UpdateCategoryCommand;
import io.ledgermall.core.command.UpdateSpuCommand;
import io.ledgermall.core.command.UpsertCartItemCommand;
import io.ledgermall.core.error.MallException;
import io.ledgermall.core.model.AuditDecision;
import io.ledgermall.core.model.AuditStatus;
import io.ledgermall.core.model.CategoryStatus;
import io.ledgermall.core.model.CouponDiscountType;
import io.ledgermall.core.model.CouponTemplateStatus;
import io.ledgermall.core.model.ItemType;
import io.ledgermall.core.model.MallChannel;
import io.ledgermall.core.model.MallScope;
import io.ledgermall.core.model.MemberStatus;
import io.ledgermall.core.model.OrderStatus;
import io.ledgermall.core.model.SaleStatus;
import io.ledgermall.core.model.UserCouponStatus;
import io.ledgermall.core.service.CartService;
import io.ledgermall.core.service.CategoryService;
import io.ledgermall.core.service.CouponService;
import io.ledgermall.core.service.InventoryService;
import io.ledgermall.core.service.MemberService;
import io.ledgermall.core.service.OrderService;
import io.ledgermall.core.service.ProductService;
import io.ledgermall.core.spi.PaymentGateway.RawPaymentCallback;
import io.ledgermall.core.spi.PromoAllocationStrategy.FundingParty;
import io.vertx.core.Future;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.RoutingContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

final class MallHttpHandlers {
    private final MemberService memberService;
    private final CategoryService categoryService;
    private final ProductService productService;
    private final InventoryService inventoryService;
    private final CartService cartService;
    private final CouponService couponService;
    private final OrderService orderService;
    private final MallRealmAuthenticator authenticator;

    MallHttpHandlers(MemberService memberService,
                     CategoryService categoryService,
                     ProductService productService,
                     InventoryService inventoryService,
                     CartService cartService,
                     CouponService couponService,
                     OrderService orderService,
                     MallRealmAuthenticator authenticator) {
        this.memberService = Objects.requireNonNull(memberService, "memberService");
        this.categoryService = Objects.requireNonNull(categoryService, "categoryService");
        this.productService = Objects.requireNonNull(productService, "productService");
        this.inventoryService = Objects.requireNonNull(inventoryService, "inventoryService");
        this.cartService = Objects.requireNonNull(cartService, "cartService");
        this.couponService = Objects.requireNonNull(couponService, "couponService");
        this.orderService = Objects.requireNonNull(orderService, "orderService");
        this.authenticator = Objects.requireNonNull(authenticator, "authenticator");
    }

    Map<String, Function<RoutingContext, Future<?>>> handlers() {
        Map<String, Function<RoutingContext, Future<?>>> operations = Map.ofEntries(
                Map.entry("mallRegisterMember", this::register),
                Map.entry("mallLoginMember", this::login),
                Map.entry("mallLogoutMember", this::logout),
                Map.entry("mallGetCurrentMember", this::currentMember),
                Map.entry("mallListMembers", this::listMembers),
                Map.entry("mallUpdateMemberStatus", this::updateMemberStatus),
                Map.entry("mallListStoreCategories", this::listStoreCategories),
                Map.entry("mallListStoreSpus", this::listStoreSpus),
                Map.entry("mallGetStoreSpuDetail", this::getStoreSpuDetail),
                Map.entry("mallAdminListCategories", this::adminListCategories),
                Map.entry("mallAdminCreateCategory", this::adminCreateCategory),
                Map.entry("mallAdminUpdateCategory", this::adminUpdateCategory),
                Map.entry("mallAdminListSpus", this::adminListSpus),
                Map.entry("mallAdminCreateSpu", this::adminCreateSpu),
                Map.entry("mallAdminGetSpu", this::adminGetSpu),
                Map.entry("mallAdminUpdateSpu", this::adminUpdateSpu),
                Map.entry("mallAdminAddSku", this::adminAddSku),
                Map.entry("mallAdminPublishSpu", this::adminPublishSpu),
                Map.entry("mallAdminAuditSpu", this::adminAuditSpu),
                Map.entry("mallAdminChangeSpuSaleStatus", this::adminChangeSpuSaleStatus),
                Map.entry("mallAdminGetInventory", this::adminGetInventory),
                Map.entry("mallAdminAdjustInventory", this::adminAdjustInventory),
                Map.entry("mallAdminListInventoryLogs", this::adminListInventoryLogs),
                // Slice 1.3 cart, coupons, orders, payments
                Map.entry("mallGetCart", this::getCart),
                Map.entry("mallUpsertCartItem", this::upsertCartItem),
                Map.entry("mallRemoveCartItem", this::removeCartItem),
                Map.entry("mallAdminCreateCouponTemplate", this::adminCreateCouponTemplate),
                Map.entry("mallAdminListCouponTemplates", this::adminListCouponTemplates),
                Map.entry("mallClaimCoupon", this::claimCoupon),
                Map.entry("mallListMyCoupons", this::listMyCoupons),
                Map.entry("mallPreviewOrder", this::previewOrder),
                Map.entry("mallPlaceOrder", this::placeOrder),
                Map.entry("mallListMyOrders", this::listMyOrders),
                Map.entry("mallGetMyOrder", this::getMyOrder),
                Map.entry("mallCancelPayOrder", this::cancelPayOrder),
                Map.entry("mallConfirmBalancePayment", this::confirmBalancePayment),
                Map.entry("mallCompleteOrder", this::completeOrder),
                Map.entry("mallPaymentCallback", this::paymentCallback),
                Map.entry("mallAdminListOrders", this::adminListOrders),
                Map.entry("mallAdminGetOrder", this::adminGetOrder));
        return operations.entrySet().stream().collect(Collectors.toUnmodifiableMap(
                Map.Entry::getKey,
                entry -> ctx -> Future.succeededFuture(ctx)
                        .compose(req -> entry.getValue().apply(req).map(val -> (Object) val))
                        .recover(MallHttpHandlers::mapFailure)));
    }

    private Future<JsonObject> register(RoutingContext ctx) {
        JsonObject body = body(ctx);
        MallChannel channel = parseEnum(body.getString("channel"), MallChannel.class, "channel", MallChannel.H5);
        MallScope scope = MallScope.customer(MallScope.DEFAULT_TENANT, channel);
        return memberService.register(scope, new RegisterMemberCommand(
                body.getString("mobile"),
                body.getString("password"),
                body.getString("nickname"),
                channel)).map(MallJson::member);
    }

    private Future<JsonObject> login(RoutingContext ctx) {
        JsonObject body = body(ctx);
        MallChannel channel = parseEnum(body.getString("channel"), MallChannel.class, "channel", MallChannel.H5);
        MallScope scope = MallScope.customer(MallScope.DEFAULT_TENANT, channel);
        return memberService.authenticate(scope, new LoginMemberCommand(
                body.getString("mobile"),
                body.getString("password"),
                channel)).compose(member -> authenticator.issueSession(member, channel)
                .map(issued -> new JsonObject()
                        .put("tokenType", "Bearer")
                        .put("accessToken", issued.accessToken())
                        .put("expiresIn", issued.expiresInSeconds())
                        .put("member", MallJson.member(member))));
    }

    private Future<JsonObject> logout(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        return authenticator.revokeSession(principal.sessionId())
                .map(ignored -> new JsonObject().put("loggedOut", true));
    }

    private Future<JsonObject> currentMember(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        return memberService.getById(memberScope(principal), principal.id()).map(MallJson::member);
    }

    private Future<JsonObject> listMembers(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        MemberStatus status = parseEnum((String) params.get("status"), MemberStatus.class, "status", null);
        String mobile = (String) params.get("mobile");
        return memberService.listMembers(adminScope(principal), new ListMembersQuery(status, mobile, page, pageSize))
                .map(MallJson::memberPage);
    }

    private Future<JsonObject> updateMemberStatus(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long memberId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        MemberStatus targetStatus = requireEnum(body.getString("status"), MemberStatus.class, "status");
        return memberService.updateStatus(adminScope(principal), memberId, targetStatus).compose(updated -> {
            if (targetStatus == MemberStatus.FROZEN || targetStatus == MemberStatus.DISABLED) {
                return authenticator.revokeAllForMember(updated.id(), updated.tokenVersion())
                        .map(ignored -> MallJson.member(updated));
            }
            return Future.succeededFuture(MallJson.member(updated));
        });
    }

    private Future<JsonObject> listStoreCategories(RoutingContext ctx) {
        return categoryService.listActiveTree(storefrontScope(ctx)).map(MallJson::categoryTree);
    }

    private Future<JsonObject> listStoreSpus(RoutingContext ctx) {
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long categoryId = parseOptionalId((String) params.get("categoryId"), "categoryId");
        String keyword = (String) params.get("keyword");
        return productService.listStoreSpus(storefrontScope(ctx), new ListStoreSpusQuery(categoryId, keyword, page, pageSize))
                .map(MallJson::spuPage);
    }

    private Future<JsonObject> getStoreSpuDetail(RoutingContext ctx) {
        long spuId = parsePositiveId(ctx.pathParam("id"));
        return productService.getStoreSpuDetail(storefrontScope(ctx), spuId).map(MallJson::storeSpuDetail);
    }

    private Future<JsonObject> adminListCategories(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        return categoryService.listAdmin(adminScope(principal)).map(MallJson::categoryList);
    }

    private Future<JsonObject> adminCreateCategory(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        long parentId = parseNonNegativeId(body.getString("parentId"), "parentId");
        int sortOrder = body.getInteger("sortOrder", 0);
        return categoryService.create(adminScope(principal), new CreateCategoryCommand(
                parentId,
                body.getString("categoryCode"),
                body.getString("name"),
                sortOrder)).map(MallJson::category);
    }

    private Future<JsonObject> adminUpdateCategory(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long categoryId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        CategoryStatus status = requireEnum(body.getString("status"), CategoryStatus.class, "status");
        long version = body.getLong("version");
        int sortOrder = body.getInteger("sortOrder", 0);
        return categoryService.update(adminScope(principal), new UpdateCategoryCommand(
                categoryId,
                body.getString("name"),
                sortOrder,
                status,
                version)).map(MallJson::category);
    }

    private Future<JsonObject> adminListSpus(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = parseOptionalId((String) params.get("merchantId"), "merchantId");
        SaleStatus saleStatus = parseEnum((String) params.get("saleStatus"), SaleStatus.class, "saleStatus", null);
        AuditStatus auditStatus = parseEnum((String) params.get("auditStatus"), AuditStatus.class, "auditStatus", null);
        Long categoryId = parseOptionalId((String) params.get("categoryId"), "categoryId");
        String keyword = (String) params.get("keyword");
        return productService.listAdminSpus(adminScope(principal), new ListAdminSpusQuery(
                merchantId, saleStatus, auditStatus, categoryId, keyword, page, pageSize)).map(MallJson::spuPage);
    }

    private Future<JsonObject> adminCreateSpu(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        Long merchantId = parseOptionalId(body.getString("merchantId"), "merchantId");
        long categoryId = parsePositiveId(body.getString("categoryId"));
        ItemType itemType = parseEnum(body.getString("itemType"), ItemType.class, "itemType", ItemType.PHYSICAL);
        Long shippingTemplateId = parseOptionalId(body.getString("shippingTemplateId"), "shippingTemplateId");
        JsonObject attrsObj = body.getJsonObject("attributes");
        Map<String, Object> attributes = attrsObj == null ? null : attrsObj.getMap();
        JsonArray skusArray = body.getJsonArray("skus");
        List<CreateSkuSpec> skus = new ArrayList<>(skusArray == null ? 0 : skusArray.size());
        if (skusArray != null) {
            for (int i = 0; i < skusArray.size(); i++) {
                skus.add(parseSkuSpec(skusArray.getJsonObject(i)));
            }
        }
        return productService.createSpu(adminScope(principal), new CreateSpuCommand(
                merchantId,
                body.getString("spuCode"),
                categoryId,
                body.getString("title"),
                body.getString("subtitle"),
                body.getString("mainImageUrl"),
                itemType,
                shippingTemplateId,
                attributes,
                skus)).map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminGetSpu(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        return productService.getAdminSpu(adminScope(principal), spuId).map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminUpdateSpu(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        long categoryId = parsePositiveId(body.getString("categoryId"));
        ItemType itemType = requireEnum(body.getString("itemType"), ItemType.class, "itemType");
        Long shippingTemplateId = parseOptionalId(body.getString("shippingTemplateId"), "shippingTemplateId");
        JsonObject attrsObj = body.getJsonObject("attributes");
        Map<String, Object> attributes = attrsObj == null ? null : attrsObj.getMap();
        long version = body.getLong("version");
        return productService.updateSpu(adminScope(principal), new UpdateSpuCommand(
                spuId,
                categoryId,
                body.getString("title"),
                body.getString("subtitle"),
                body.getString("mainImageUrl"),
                itemType,
                shippingTemplateId,
                attributes,
                version)).map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminAddSku(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        CreateSkuSpec spec = parseSkuSpec(body(ctx));
        return productService.addSku(adminScope(principal), new AddSkuCommand(spuId, spec))
                .map(MallJson::adminSku);
    }

    private Future<JsonObject> adminPublishSpu(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        return productService.publishSpu(adminScope(principal), spuId).map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminAuditSpu(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        AuditDecision decision = requireEnum(body.getString("decision"), AuditDecision.class, "decision");
        boolean autoOnSale = body.getBoolean("autoOnSale", true);
        return productService.auditSpu(adminScope(principal), new AuditSpuCommand(
                spuId,
                decision,
                body.getString("auditRemark"),
                autoOnSale)).map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminChangeSpuSaleStatus(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long spuId = parsePositiveId(ctx.pathParam("id"));
        JsonObject body = body(ctx);
        SaleStatus saleStatus = requireEnum(body.getString("saleStatus"), SaleStatus.class, "saleStatus");
        return productService.changeSaleStatus(adminScope(principal), spuId, saleStatus)
                .map(MallJson::adminSpuDetail);
    }

    private Future<JsonObject> adminGetInventory(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long skuId = parsePositiveId(ctx.pathParam("skuId"));
        return inventoryService.getBySkuId(adminScope(principal), skuId).map(MallJson::inventory);
    }

    private Future<JsonObject> adminAdjustInventory(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long skuId = parsePositiveId(ctx.pathParam("skuId"));
        JsonObject body = body(ctx);
        long deltaQty = body.getLong("deltaQty");
        return inventoryService.adjustAvailable(adminScope(principal), new AdjustInventoryCommand(
                skuId,
                deltaQty,
                body.getString("idempotencyKey"),
                body.getString("bizNo"),
                body.getString("remark"))).map(MallJson::adjustInventoryResult);
    }

    private Future<JsonObject> adminListInventoryLogs(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        long skuId = parsePositiveId(ctx.pathParam("skuId"));
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        return inventoryService.listLogs(adminScope(principal), skuId, page, pageSize)
                .map(MallJson::inventoryLogPage);
    }

    // ---- Slice 1.3 handlers ----

    private Future<JsonObject> getCart(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        return cartService.getCart(memberScope(principal), principal.id()).map(MallJson::cartView);
    }

    private Future<JsonObject> upsertCartItem(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        JsonObject body = body(ctx);
        long skuId = parsePositiveIdFromField(body.getString("skuId"), "skuId");
        int quantity = body.getInteger("quantity");
        boolean selected = body.getBoolean("selected", true);
        return cartService.upsertItem(memberScope(principal), principal.id(),
                new UpsertCartItemCommand(skuId, quantity, selected)).map(MallJson::cartView);
    }

    private Future<JsonObject> removeCartItem(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        long skuId = parsePositiveId(ctx.pathParam("skuId"));
        return cartService.removeItem(memberScope(principal), principal.id(), skuId).map(MallJson::cartView);
    }

    private Future<JsonObject> adminCreateCouponTemplate(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        JsonObject body = body(ctx);
        Long merchantId = parseOptionalNonNegativeId(body.getString("merchantId"), "merchantId");
        CouponDiscountType discountType = requireEnum(body.getString("discountType"),
                CouponDiscountType.class, "discountType");
        FundingParty fundingParty = requireEnum(body.getString("fundingParty"),
                FundingParty.class, "fundingParty");
        int platformShareBps = body.getInteger("platformShareBps");
        long thresholdCents = body.getLong("thresholdCents", 0L);
        long discountValue = body.getLong("discountValue");
        long maxDiscountCents = body.getLong("maxDiscountCents", 0L);
        int totalQuota = body.getInteger("totalQuota");
        int perMemberLimit = body.getInteger("perMemberLimit", 1);
        Instant validFrom = parseInstant(body.getString("validFrom"), "validFrom");
        Instant validTo = parseInstant(body.getString("validTo"), "validTo");
        return couponService.createTemplate(adminScope(principal), new CreateCouponTemplateCommand(
                merchantId,
                body.getString("templateCode"),
                body.getString("name"),
                discountType,
                fundingParty,
                platformShareBps,
                thresholdCents,
                discountValue,
                maxDiscountCents,
                totalQuota,
                perMemberLimit,
                validFrom,
                validTo)).map(MallJson::couponTemplate);
    }

    private Future<JsonObject> adminListCouponTemplates(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        Long merchantId = parseOptionalNonNegativeId((String) params.get("merchantId"), "merchantId");
        CouponTemplateStatus status = parseEnum((String) params.get("status"),
                CouponTemplateStatus.class, "status", null);
        return couponService.listAdminTemplates(adminScope(principal),
                new ListCouponTemplatesQuery(merchantId, status, page, pageSize)).map(MallJson::couponTemplatePage);
    }

    private Future<JsonObject> claimCoupon(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        long templateId = parsePositiveId(ctx.pathParam("templateId"));
        return couponService.claimCoupon(memberScope(principal), principal.id(), templateId)
                .map(MallJson::userCoupon);
    }

    private Future<JsonObject> listMyCoupons(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        UserCouponStatus status = parseEnum((String) params.get("status"), UserCouponStatus.class, "status", null);
        return couponService.listMemberCoupons(memberScope(principal), principal.id(), status)
                .map(MallJson::userCouponList);
    }

    private Future<JsonObject> previewOrder(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        JsonObject body = body(ctx);
        List<OrderLineInput> items = parseOrderLines(body.getJsonArray("items"));
        boolean fromCart = body.getBoolean("fromCart", false);
        String couponNo = body.getString("couponNo");
        return orderService.previewOrder(memberScope(principal), principal.id(),
                new PreviewOrderCommand(items, fromCart, couponNo)).map(MallJson::orderPreview);
    }

    private Future<JsonObject> placeOrder(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        JsonObject body = body(ctx);
        List<OrderLineInput> items = parseOrderLines(body.getJsonArray("items"));
        boolean fromCart = body.getBoolean("fromCart", false);
        Integer ttlSeconds = body.getInteger("ttlSeconds");
        return orderService.placeOrder(memberScope(principal), principal.id(), new PlaceOrderCommand(
                body.getString("idempotencyKey"),
                items,
                fromCart,
                body.getString("couponNo"),
                body.getString("payChannel"),
                body.getString("receiverName"),
                body.getString("receiverMobile"),
                body.getString("receiverAddress"),
                body.getString("buyerRemark"),
                ttlSeconds)).map(MallJson::placeOrderResult);
    }

    private Future<JsonObject> listMyOrders(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        OrderStatus status = parseEnum((String) params.get("status"), OrderStatus.class, "status", null);
        return orderService.listMemberOrders(memberScope(principal), principal.id(),
                new ListOrdersQuery(status, null, (String) params.get("orderNo"),
                        (String) params.get("payOrderNo"), page, pageSize)).map(MallJson::orderPage);
    }

    private Future<JsonObject> getMyOrder(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        return orderService.getMemberOrder(memberScope(principal), principal.id(), orderNo).map(MallJson::orderDetail);
    }

    private Future<JsonObject> cancelPayOrder(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String payOrderNo = ctx.pathParam("payOrderNo");
        return orderService.cancelPayOrder(memberScope(principal), principal.id(), payOrderNo).map(MallJson::payOrder);
    }

    private Future<JsonObject> confirmBalancePayment(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String payOrderNo = ctx.pathParam("payOrderNo");
        return orderService.confirmBalancePayment(memberScope(principal), principal.id(), payOrderNo)
                .map(MallJson::paymentCallbackResult);
    }

    private Future<JsonObject> completeOrder(RoutingContext ctx) {
        MallPrincipal principal = requireMallPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        return orderService.completeOrder(memberScope(principal), principal.id(), orderNo).map(MallJson::orderDetail);
    }

    private Future<JsonObject> paymentCallback(RoutingContext ctx) {
        String channel = ctx.pathParam("channel");
        String rawBody = ctx.body().asString();
        String signature = ctx.request().getHeader(MockPaymentGateway.SIGNATURE_HEADER);
        var headers = new LinkedHashMap<String, String>();
        ctx.request().headers().forEach(e -> headers.put(e.getKey(), e.getValue()));
        return orderService.handlePaymentCallback(
                MallScope.system(MallScope.DEFAULT_TENANT),
                channel,
                new RawPaymentCallback(rawBody == null ? "" : rawBody, signature, headers))
                .map(MallJson::paymentCallbackResult);
    }

    private Future<JsonObject> adminListOrders(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        Map<String, Object> params = parameters(ctx);
        int page = ((Number) params.getOrDefault("page", 1)).intValue();
        int pageSize = ((Number) params.getOrDefault("pageSize", 20)).intValue();
        OrderStatus status = parseEnum((String) params.get("status"), OrderStatus.class, "status", null);
        Long merchantId = parseOptionalId((String) params.get("merchantId"), "merchantId");
        return orderService.listAdminOrders(adminScope(principal),
                new ListOrdersQuery(status, merchantId, (String) params.get("orderNo"),
                        (String) params.get("payOrderNo"), page, pageSize)).map(MallJson::orderPage);
    }

    private Future<JsonObject> adminGetOrder(RoutingContext ctx) {
        AuthPrincipal principal = requireAdminPrincipal(ctx);
        String orderNo = ctx.pathParam("orderNo");
        return orderService.getAdminOrder(adminScope(principal), orderNo).map(MallJson::orderDetail);
    }

    // ---- Parsing & scope helpers ----

    private static List<OrderLineInput> parseOrderLines(JsonArray array) {
        if (array == null || array.isEmpty()) {
            return List.of();
        }
        var list = new ArrayList<OrderLineInput>(array.size());
        for (int i = 0; i < array.size(); i++) {
            JsonObject obj = array.getJsonObject(i);
            long skuId = parsePositiveIdFromField(obj.getString("skuId"), "items.skuId");
            int quantity = obj.getInteger("quantity");
            list.add(new OrderLineInput(skuId, quantity));
        }
        return list;
    }

    private static Instant parseInstant(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.invalid(field, field + " is required");
        }
        try {
            return Instant.parse(raw.strip());
        } catch (RuntimeException bad) {
            throw ApiException.invalid(field, "Invalid UTC timestamp for " + field + ": " + raw);
        }
    }

    private static CreateSkuSpec parseSkuSpec(JsonObject obj) {
        JsonObject specObj = obj.getJsonObject("spec");
        Map<String, Object> specMap = specObj == null ? Map.of() : specObj.getMap();
        return new CreateSkuSpec(
                obj.getString("skuCode"),
                obj.getString("skuName"),
                specMap,
                obj.getLong("salePriceCents"),
                obj.getLong("marketPriceCents", 0L),
                obj.getLong("costPriceCents", 0L),
                obj.getInteger("weightGrams", 0),
                obj.getString("warehouseCode"),
                obj.getLong("initialStock", 0L));
    }

    private static MallScope storefrontScope(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        if (principal instanceof MallPrincipal mallPrincipal) {
            return memberScope(mallPrincipal);
        }
        return MallScope.defaultCustomer();
    }

    private static MallScope memberScope(MallPrincipal principal) {
        MallChannel channel = parseEnum(principal.tenantScope().channel(), MallChannel.class, "channel",
                MallChannel.H5);
        return MallScope.customer(principal.mallTenantId(), channel, principal.id());
    }

    private static MallScope adminScope(AuthPrincipal principal) {
        TenantScope ts = principal.tenantScope();
        if (ts != null && ts.merchantId() != null) {
            return MallScope.merchant(MallScope.DEFAULT_TENANT, ts.merchantId(),
                    MallChannel.MERCHANT_PORTAL, principal.id());
        }
        return MallScope.adminPlatform(MallScope.DEFAULT_TENANT, principal.id());
    }

    private static MallPrincipal requireMallPrincipal(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        if (principal instanceof MallPrincipal mallPrincipal) {
            return mallPrincipal;
        }
        throw ApiException.unauthorized();
    }

    private static AuthPrincipal requireAdminPrincipal(RoutingContext ctx) {
        AuthPrincipal principal = ctx.get("principal");
        if (principal == null || principal instanceof MallPrincipal) {
            throw ApiException.unauthorized();
        }
        return principal;
    }

    private static <E extends Enum<E>> E parseEnum(String raw, Class<E> enumType, String field, E fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(enumType, raw);
        } catch (IllegalArgumentException invalid) {
            throw ApiException.invalid(field, "Unsupported " + field + ": " + raw);
        }
    }

    private static <E extends Enum<E>> E requireEnum(String raw, Class<E> enumType, String field) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.invalid(field, field + " is required");
        }
        return parseEnum(raw, enumType, field, null);
    }

    private static long parsePositiveId(String raw) {
        try {
            long id = Long.parseLong(raw);
            if (id <= 0) {
                throw ApiException.missing();
            }
            return id;
        } catch (NumberFormatException | NullPointerException bad) {
            throw ApiException.missing();
        }
    }

    private static long parsePositiveIdFromField(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.invalid(field, field + " is required");
        }
        try {
            long id = Long.parseLong(raw);
            if (id <= 0) {
                throw ApiException.invalid(field, field + " must be positive");
            }
            return id;
        } catch (NumberFormatException bad) {
            throw ApiException.invalid(field, "Invalid " + field + ": " + raw);
        }
    }

    private static Long parseOptionalId(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            long id = Long.parseLong(raw);
            if (id <= 0) {
                throw ApiException.invalid(field, field + " must be positive");
            }
            return id;
        } catch (NumberFormatException bad) {
            throw ApiException.invalid(field, "Invalid " + field + ": " + raw);
        }
    }

    private static Long parseOptionalNonNegativeId(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            long id = Long.parseLong(raw);
            if (id < 0) {
                throw ApiException.invalid(field, field + " must be >= 0");
            }
            return id;
        } catch (NumberFormatException bad) {
            throw ApiException.invalid(field, "Invalid " + field + ": " + raw);
        }
    }

    private static long parseNonNegativeId(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        try {
            long id = Long.parseLong(raw);
            if (id < 0) {
                throw ApiException.invalid(field, field + " must be >= 0");
            }
            return id;
        } catch (NumberFormatException bad) {
            throw ApiException.invalid(field, "Invalid " + field + ": " + raw);
        }
    }

    private static JsonObject body(RoutingContext ctx) {
        return ctx.get("jsonBody");
    }

    private static Map<String, Object> parameters(RoutingContext ctx) {
        return ctx.get("parameters");
    }

    private static <T> Future<T> mapFailure(Throwable failure) {
        if (failure instanceof ApiException api) {
            return Future.failedFuture(api);
        }
        if (failure instanceof MallException mall) {
            ApiException mapped = switch (mall.code()) {
                case INVALID_ARGUMENT, UNBALANCED_SETTLEMENT, PROMO_ALLOCATION_MISMATCH ->
                        ApiException.invalid(mall.field(), mall.getMessage());
                case INVALID_CREDENTIALS -> new ApiException(401, "MALL_INVALID_CREDENTIALS", mall.getMessage());
                case PAYMENT_SIGNATURE_INVALID ->
                        new ApiException(401, "MALL_PAYMENT_SIGNATURE_INVALID", mall.getMessage());
                case MEMBER_FROZEN -> new ApiException(403, "MALL_MEMBER_FROZEN", mall.getMessage());
                case MERCHANT_SCOPE_DENIED -> new ApiException(403, "MALL_MERCHANT_SCOPE_DENIED", mall.getMessage());
                case PRODUCT_PUBLISH_REJECTED ->
                        new ApiException(403, "MALL_PRODUCT_PUBLISH_REJECTED", mall.getMessage());
                case MEMBER_NOT_FOUND, MERCHANT_NOT_FOUND, CATEGORY_NOT_FOUND, SPU_NOT_FOUND,
                        SKU_NOT_FOUND, RESERVATION_NOT_FOUND, CART_ITEM_NOT_FOUND,
                        COUPON_TEMPLATE_NOT_FOUND, COUPON_NOT_FOUND, PAY_ORDER_NOT_FOUND,
                        ORDER_NOT_FOUND, PAYMENT_CHANNEL_NOT_FOUND ->
                        new ApiException(404, "MALL_" + mall.code().name(), mall.getMessage());
                case MEMBER_MOBILE_EXISTS, CATEGORY_CODE_EXISTS, SPU_CODE_EXISTS, SKU_CODE_EXISTS,
                        SKU_SPEC_DUPLICATE, SPU_EDIT_NOT_ALLOWED, PRODUCT_NOT_APPROVED, PRODUCT_NOT_AVAILABLE,
                        INSUFFICIENT_STOCK, RESERVATION_STATE_CONFLICT, INVENTORY_RESERVATION_CONFLICT,
                        RESERVATION_DUPLICATE, OPTIMISTIC_LOCK_CONFLICT, COUPON_QUOTA_EXCEEDED,
                        COUPON_CLAIM_LIMIT_EXCEEDED, COUPON_NOT_AVAILABLE, COUPON_THRESHOLD_NOT_MET,
                        COUPON_MERCHANT_MISMATCH, PAY_ORDER_ALREADY_CLOSED, PAYMENT_AMOUNT_MISMATCH,
                        ORDER_STATE_CONFLICT, INSUFFICIENT_BALANCE, CONFLICT ->
                        new ApiException(409, "MALL_" + mall.code().name(), mall.getMessage());
            };
            return Future.failedFuture(mapped);
        }
        return Future.failedFuture(failure);
    }
}
