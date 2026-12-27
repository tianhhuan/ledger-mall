import { afterEach, describe, expect, it, vi } from 'vitest'
import { getAdminApi } from '@admin/stores/auth'
import { uploadAndPick } from './media'
import { createB2cAdminApi } from '@/api/b2cApi'
import { getStorefrontApi } from '@storefront/stores/auth'
import {
  clickEnabled,
  E2eHarness,
  loginAdminUi,
  nodeHttpFetch,
  setMoneyInput,
} from './harness'
import { smokeArticles, smokeDiscovery, smokeHomeLayout, smokeMemberCheckout, smokeMemberOrderJourney, smokePickupCredential } from './miniapp'

describe('Path A (mall-app-b2c) Full-Stack Tri-Portal E2E', () => {
  let harness: E2eHarness | null = null

  afterEach(() => {
    harness?.cleanup()
    harness = null
    vi.unstubAllEnvs()
  })

  it('executes full B2C journey across merchant/admin/storefront with isolation, loyalty clawback & reconcile', async () => {
    vi.stubEnv('VITE_ENABLE_MOCK_PAY', 'true')
    harness = new E2eHarness()
    const { auditor, env } = harness
    expect(env.path).toBe('b2c')

    // =========================================================================
    // Step 1: Tri-portal probing & Path A isolation
    // =========================================================================
    const merchantProbe = await harness.mountMerchant('/login')
    await harness.waitUntil(
      () => merchantProbe.router.currentRoute.value.name === 'service-unavailable',
      'merchant /login blocked to /service-unavailable in B2C',
    )
    await merchantProbe.navigate('/onboarding')
    await harness.waitUntil(
      () => merchantProbe.router.currentRoute.value.name === 'service-unavailable',
      'merchant /onboarding blocked to /service-unavailable in B2C',
    )
    expect(auditor.countCalls('merchant', /^\/api\/v1\/mall\/merchant\//)).toBe(0)
    expect(auditor.countCalls('merchant', /onboarding/)).toBe(0)

    const admin = await harness.mountAdmin('/login')
    await loginAdminUi(admin, env.adminUsername, env.adminPassword)
    expect(admin.wrapper.get('[data-testid="deployment-badge"]').text()).toContain('Path A')

    await admin.navigate('/b2b2c/merchants')
    await harness.waitUntil(
      () => admin.router.currentRoute.value.name === 'module-disabled',
      'admin /b2b2c/merchants blocked to /403-module-disabled in B2C',
    )
    expect(
      auditor.countCalls('admin', /^\/api\/v1\/mall\/admin\/(merchants|settlements|withdrawals)/),
    ).toBe(0)

    // =========================================================================
    // Step 2: Admin catalog, free shipping, self-operated SPU/SKUs & coupon
    // =========================================================================
    await admin.navigate('/catalog/categories')
    await harness.waitUntil(() => admin.wrapper.find('[data-testid="create-category-btn"]').exists(), 'create category btn')
    await admin.wrapper.get('[data-testid="create-category-btn"]').trigger('click')
    await harness.waitUntil(() => admin.wrapper.find('[data-testid="category-code-input"]').exists(), 'category modal')
    await admin.wrapper.get('[data-testid="category-code-input"]').setValue('B2C_AUDIO')
    await admin.wrapper.get('[data-testid="category-name-input"]').setValue('自营数码音频')
    await admin.wrapper.get('[data-testid="category-create-submit"]').trigger('click')
    await harness.waitUntil(() => admin.wrapper.text().includes('自营数码音频'), 'category created in table')

    await admin.navigate('/fulfillment/shipping-templates')
    await harness.waitUntil(() => admin.wrapper.find('[data-testid="create-shipping-btn"]').exists(), 'create shipping btn')
    await admin.wrapper.get('[data-testid="create-shipping-btn"]').trigger('click')
    await harness.waitUntil(() => admin.wrapper.find('[data-testid="shipping-code-input"]').exists(), 'shipping drawer')
    await admin.wrapper.get('[data-testid="shipping-code-input"]').setValue('SHIP_B2C_FREE')
    await admin.wrapper.get('[data-testid="shipping-name-input"]').setValue('自营全国包邮模板')
    // Select FREE chargeType inside drawer
    const shippingSelects = admin.wrapper.findAll('select')
    const chargeSelect = shippingSelects.find((s) =>
      s.findAll('option').some((o) => o.element.value === 'FREE'),
    )
    expect(chargeSelect).toBeDefined()
    await chargeSelect!.setValue('FREE')
    await setMoneyInput(admin.wrapper, 'shipping-threshold-input', '0')
    await admin.wrapper.get('[data-testid="shipping-save-submit"]').trigger('click')
    await harness.waitUntil(() => admin.wrapper.text().includes('自营全国包邮模板'), 'shipping template created')
    const shippingResp = auditor.findLastResponse<{ template: { id: string } }>(
      'admin',
      'POST',
      '/api/v1/mall/admin/shipping-templates',
    )
    const shippingTemplateId = shippingResp!.template.id

    await admin.navigate('/catalog/products')
    await harness.waitUntil(() => admin.wrapper.find('[data-testid="create-spu-btn"]').exists(), 'create spu btn')
    await admin.wrapper.get('[data-testid="create-spu-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        admin.wrapper.find('[data-testid="spu-code-input"]').exists() &&
        admin.wrapper.find('[data-testid="spu-category-select"] option:not([disabled])').exists() &&
        admin.wrapper
          .findAll('select')
          .some((s) => s.findAll('option').some((o) => o.element.value === shippingTemplateId)),
      'spu create modal with categories & shipping templates',
    )
    const cover = await uploadAndPick(harness, admin)
    await admin.wrapper.get('[data-testid="spu-code-input"]').setValue('SPU-B2C-001')
    await admin.wrapper.get('[data-testid="spu-title-input"]').setValue('自营旗舰降噪耳机')
    // Pick shipping template in modal
    const modalShippingSelect = admin.wrapper
      .findAll('select')
      .find((s) => s.findAll('option').some((o) => o.element.value === shippingTemplateId))
    expect(modalShippingSelect).toBeDefined()
    await modalShippingSelect!.setValue(shippingTemplateId)

    // SKU #1: 20000 cents (¥200.00), stock 10
    await admin.wrapper.get('[data-testid="sku-code-input"]').setValue('SKU-B2C-200')
    await admin.wrapper.get('[data-testid="sku-name-input"]').setValue('尊享礼盒版')
    await admin.wrapper.findAll('input[placeholder="标准版"]')[0]!.setValue('礼盒装')
    await setMoneyInput(admin.wrapper, 'sku-price-input', '200.00')
    await admin.wrapper.get('[data-testid="sku-stock-input"]').setValue('10')

    // Add SKU #2: 10000 cents (¥100.00), stock 10 (qty 2 = ¥200.00, supports partial 1-unit refund)
    const addSkuBtn = admin.wrapper.findAll('button').find((b) => b.text().includes('添加 SKU'))
    expect(addSkuBtn).toBeDefined()
    await addSkuBtn!.trigger('click')
    await harness.waitUntil(() => admin.wrapper.findAll('[data-testid="sku-code-input"]').length === 2, 'second SKU row')
    await admin.wrapper.findAll('[data-testid="sku-code-input"]')[1]!.setValue('SKU-B2C-100')
    await admin.wrapper.findAll('[data-testid="sku-name-input"]')[1]!.setValue('标准单品版')
    await admin.wrapper.findAll('input[placeholder="标准版"]')[1]!.setValue('单品装')
    await admin.wrapper.findAll('[data-testid="sku-price-input"] input')[1]!.setValue('100.00')
    await admin.wrapper.findAll('[data-testid="sku-stock-input"]')[1]!.setValue('10')

    await admin.wrapper.get('[data-testid="spu-create-submit"]').trigger('click')
    await harness.waitUntil(() => admin.wrapper.text().includes('SPU-B2C-001'), 'SPU created in table')

    const spuCreated = auditor.findLastResponse<{
      spu: { id: string; mainImageUrl: string }
      skus: Array<{ id: string; skuCode: string }>
    }>('admin', 'POST', '/api/v1/mall/admin/spus')
    expect(spuCreated!.spu.mainImageUrl).toBe(cover)
    const spuId = spuCreated!.spu.id
    const sku100Id = spuCreated!.skus.find((s) => s.skuCode === 'SKU-B2C-100')!.id

    // Publish self-operated SPU (auto-approves and puts ON_SALE in B2C)
    const publishBtn = admin.wrapper.findAll('button').find((b) => b.text().trim() === '发布')
    expect(publishBtn).toBeDefined()
    await publishBtn!.trigger('click')
    await harness.waitUntil(() => admin.wrapper.text().includes('在售中'), 'SPU published ON_SALE')

    await admin.navigate('/ops/slots-agreements')
    await harness.waitUntil(() => admin.wrapper.find('[data-testid="media-open"]').exists(), 'ops media picker')
    await admin.wrapper.get('[data-testid="media-open"]').trigger('click')
    await harness.waitUntil(() => admin.wrapper.find('[data-testid="media-item"]').exists(), 'reuse product image')
    await admin.wrapper.get('[data-testid="media-item"]').trigger('click')
    expect(admin.wrapper.get('[data-testid="media-delete"]').attributes('disabled')).toBeDefined()
    await admin.wrapper.get('[data-testid="media-select"]').trigger('click')
    await admin.wrapper.get('[data-testid="ops-slot-title-input"]').setValue('G1 reuse')
    await admin.wrapper.get('[data-testid="ops-slot-save-btn"]').trigger('click')
    await harness.waitUntil(() => admin.wrapper.text().includes('G1 reuse'), 'slot with product cover')
    expect(auditor.findLastResponse<{ imageUrl: string }>('admin', 'POST', '/api/v1/mall/admin/ops/slots')?.imageUrl).toBe(cover)
    const library = await getAdminApi().listMedia({ page: 1, keyword: 'g1' })
    expect(library.items[0]?.references).toBe(2)

    await admin.navigate('/ops/articles')
    await harness.waitUntil(() => admin.wrapper.find('[placeholder="分类名称"]').exists() && !admin.wrapper.find('fieldset[disabled]').exists(), 'article categories')
    await admin.wrapper.get('[placeholder="分类名称"]').setValue('上新')
    await admin.wrapper.get('[data-testid="category-save"]').trigger('click')
    await harness.waitUntil(() => admin.wrapper.text().includes('上新'), 'category saved')
    await admin.wrapper.get('[placeholder="内容标题"]').setValue('G2 新品')
    await admin.wrapper.get('[aria-label="内容类型"]').setValue('NOTICE')
    await admin.wrapper.get('[placeholder="关联商品 ID（可选）"]').setValue(spuId)
    await admin.wrapper.get('[placeholder="正文内容"]').setValue('新品上市')
    await admin.wrapper.get('[data-testid="draft-save"]').trigger('click')
    await harness.waitUntil(() => admin.wrapper.find('[data-testid="article-change"]').exists(), 'draft saved')
    const articleId = auditor.findLastResponse<{ id: string }>('admin', 'POST', '/api/v1/mall/admin/articles')!.id
    await admin.wrapper.get('[data-testid="article-change"]').trigger('click')
    await harness.waitUntil(() => admin.wrapper.text().includes('已发布'), 'article published')
    await smokeArticles(harness, articleId, spuId)

    await admin.navigate('/marketing/coupons')
    await harness.waitUntil(() => admin.wrapper.find('[data-testid="create-coupon-btn"]').exists(), 'create coupon btn')
    await admin.wrapper.get('[data-testid="create-coupon-btn"]').trigger('click')
    await harness.waitUntil(() => admin.wrapper.find('[data-testid="coupon-code-input"]').exists(), 'coupon modal')
    await admin.wrapper.get('[data-testid="coupon-code-input"]').setValue('CPN_B2C_100_10')
    await admin.wrapper.get('[data-testid="coupon-name-input"]').setValue('平台满100减10券')
    await setMoneyInput(admin.wrapper, 'coupon-threshold-input', '100.00')
    await setMoneyInput(admin.wrapper, 'coupon-discount-input', '10.00')
    // Allow member to claim + redeem with points on same template
    const quotaInputs = admin.wrapper.findAll('input[type="number"][min="1"]')
    expect(quotaInputs.length).toBeGreaterThanOrEqual(2)
    await quotaInputs[1]!.setValue('10')
    await admin.wrapper.get('[data-testid="coupon-create-submit"]').trigger('click')
    await harness.waitUntil(() => admin.wrapper.text().includes('CPN_B2C_100_10'), 'coupon created in table')
    const couponResp = auditor.findLastResponse<{ id: string }>(
      'admin',
      'POST',
      '/api/v1/mall/admin/coupon-templates',
    )
    const couponTemplateId = couponResp!.id

    // =========================================================================
    // Step 2b (G4): visual home layout editor -> save, publish, verify both ends, rollback
    // =========================================================================
    await admin.navigate('/ops/home-layout')
    await harness.waitUntil(
      () => admin.wrapper.findAll('[data-testid="layout-component"]').length === 2,
      'layout editor default NAV+SEARCH draft',
    )
    // Point the default NAV's first entry at the coupon center
    await admin.wrapper.get('[aria-label="组件 1 项 1 跳转"]').setValue('COUPON')
    await admin.wrapper.get('[aria-label="组件 1 项 1 名称"]').setValue('领券')
    await admin.wrapper.get('[aria-label="组件 1 项 1 目标ID"]').setValue(couponTemplateId)
    // Add PRODUCT component pointing at the live SPU
    await admin.wrapper.get('[data-testid="layout-add-select"]').setValue('PRODUCT')
    await admin.wrapper.get('[aria-label="组件 3 项 1 目标ID"]').setValue(spuId)
    // Add COUPON component pointing at the live template
    await admin.wrapper.get('[data-testid="layout-add-select"]').setValue('COUPON')
    await admin.wrapper.get('[aria-label="组件 4 项 1 跳转"]').setValue('COUPON')
    await admin.wrapper.get('[aria-label="组件 4 项 1 目标ID"]').setValue(couponTemplateId)
    await admin.wrapper.get('[data-testid="layout-save"]').trigger('click')
    await harness.waitUntil(() => admin.wrapper.text().includes('草稿版本 1'), 'layout draft v1 saved')
    await admin.wrapper.get('[data-testid="layout-publish"]').trigger('click')
    await harness.waitUntil(
      () => admin.wrapper.find('[data-testid="layout-notice"]').text().includes('已发布'),
      'layout v1 published',
    )

    // Storefront guest home renders the published layout with live data
    const layoutHome = await harness.mountStorefront('/')
    await harness.waitUntil(
      () => layoutHome.wrapper.find('[data-testid="layout-block-product"]').exists(),
      'storefront layout product block',
    )
    expect(layoutHome.wrapper.text()).toContain('库存')
    await harness.waitUntil(
      () => layoutHome.wrapper.find('[data-testid="layout-block-coupon"]').exists(),
      'storefront layout coupon block',
    )
    expect(layoutHome.wrapper.text()).toContain('平台满100减10券')
    layoutHome.unmount()

    // Miniapp consumes the same G3 protocol in the same order
    await smokeHomeLayout(harness, '平台满100减10券')

    // Edit draft -> publish v2 -> verify -> rollback to v1 -> verify restore
    // (the admin session token is still valid, so mount straight into the editor)
    const admin2 = await harness.mountAdmin('/ops/home-layout')
    await harness.waitUntil(
      () => admin2.wrapper.findAll('[data-testid="layout-component"]').length === 4,
      'layout editor reloaded with 4 components',
    )
    await admin2.wrapper.get('[aria-label="组件 3 标题"]').setValue('今日推荐2')
    await admin2.wrapper.get('[data-testid="layout-save"]').trigger('click')
    // v1 publish already bumped the draft to v2; this save creates draft v3
    await harness.waitUntil(() => admin2.wrapper.text().includes('草稿版本 3'), 'layout draft v3 saved')
    await admin2.wrapper.get('[data-testid="layout-publish"]').trigger('click')
    await harness.waitUntil(
      () => admin2.wrapper.find('[data-testid="layout-notice"]').text().includes('已发布'),
      'layout v2 published',
    )
    const layoutHome2 = await harness.mountStorefront('/')
    await harness.waitUntil(
      () => layoutHome2.wrapper.text().includes('今日推荐2'),
      'storefront shows v2 layout title',
    )
    layoutHome2.unmount()

    const admin3 = await harness.mountAdmin('/ops/home-layout')
    await harness.waitUntil(
      () => admin3.wrapper.find('[data-testid="layout-rollback-1"]').exists(),
      'layout history loaded for rollback',
    )
    await admin3.wrapper.get('[data-testid="layout-rollback-1"]').trigger('click')
    await harness.waitUntil(
      () => admin3.wrapper.find('[data-testid="layout-notice"]').text().includes('回滚'),
      'layout rolled back to v1',
    )
    const layoutHome3 = await harness.mountStorefront('/')
    await harness.waitUntil(
      () => layoutHome3.wrapper.text().includes('商品推荐') && !layoutHome3.wrapper.text().includes('今日推荐2'),
      'storefront restored v1 layout after rollback',
    )
    layoutHome3.unmount()

    // =========================================================================
    // Step 3: Storefront register, browse, add to cart, claim coupon, checkout & mock HMAC pay
    // =========================================================================
    const storefront = await harness.mountStorefront('/register')
    await harness.waitUntil(() => storefront.wrapper.find('[data-testid="reg-mobile"]').exists(), 'register form')
    await storefront.wrapper.get('[data-testid="reg-mobile"]').setValue('13900001001')
    await storefront.wrapper.get('[data-testid="reg-nickname"]').setValue('PathA测试买家')
    await storefront.wrapper.get('[data-testid="reg-password"]').setValue('BuyerPass123!')
    await storefront.wrapper.get('[data-testid="reg-confirm"]').setValue('BuyerPass123!')
    await storefront.wrapper.get('[data-testid="reg-submit"]').trigger('click')
    await harness.waitUntil(() => storefront.router.currentRoute.value.name === 'home', 'storefront home after register')

    await harness.waitUntil(
      () => storefront.wrapper.find(`[data-testid="product-card-${spuId}"]`).exists(),
      'product card on home',
    )
    await smokeDiscovery(harness)
    await storefront.wrapper.get('a[href="/articles?kind=NOTICE"]').trigger('click')
    await harness.waitUntil(() => storefront.wrapper.find('[data-testid="article-link"]').exists(), 'public notice list')
    await storefront.wrapper.get('[data-testid="article-link"]').trigger('click')
    await harness.waitUntil(() => storefront.wrapper.text().includes('新品上市'), 'notice detail')
    expect(storefront.wrapper.get('[data-testid="article-product"]').attributes('href')).toBe(`/products/${spuId}`)
    await storefront.wrapper.get('[data-testid="article-product"]').trigger('click')
    await harness.waitUntil(
      () => storefront.wrapper.find(`[data-testid="sku-option-${sku100Id}"]`).exists(),
      'sku option on product detail',
    )
    await storefront.wrapper.get(`[data-testid="sku-option-${sku100Id}"]`).trigger('click')
    await storefront.wrapper.get('[data-testid="qty-increase"]').trigger('click')
    expect(storefront.wrapper.get('[data-testid="qty-value"]').text()).toBe('2')
    await storefront.wrapper.get('[data-testid="add-to-cart-btn"]').trigger('click')
    await harness.waitUntil(() => storefront.wrapper.find('[data-testid="cart-badge"]').text() === '2', 'cart badge 2')

    await storefront.navigate('/coupons')
    await harness.waitUntil(
      () => storefront.wrapper.find(`[data-testid="claim-template-btn-${couponTemplateId}"]`).exists(),
      'claimable coupon card button',
    )
    await storefront.wrapper.get(`[data-testid="claim-template-btn-${couponTemplateId}"]`).trigger('click')
    await harness.waitUntil(
      () => storefront.wrapper.find('[data-testid="recently-claimed-card"]').exists(),
      'recently claimed card',
    )
    const claimedCoupon = auditor.findLastResponse<{ couponNo: string }>(
      'storefront',
      'POST',
      `/api/v1/mall/coupons/${couponTemplateId}/claim`,
    )
    const couponNo = claimedCoupon!.couponNo

    await storefront.navigate('/checkout')
    await harness.waitUntil(
      () => storefront.wrapper.find(`[data-testid="checkout-coupon-select"] option[value="${couponNo}"]`).exists(),
      'claimed coupon in checkout select',
    )
    await storefront.wrapper.get('[data-testid="checkout-coupon-select"]').setValue(couponNo)
    await harness.waitUntil(
      () => storefront.wrapper.find('[data-testid="checkout-pay-amount"]').text() === '¥190.00',
      'checkout pay amount ¥190.00',
    )
    await storefront.wrapper.get('[data-testid="place-order-btn"]').trigger('click')
    await harness.waitUntil(() => storefront.router.currentRoute.value.name === 'pay', 'navigate to pay view')

    await harness.waitUntil(() => storefront.wrapper.find('[data-testid="pay-total-amount"]').exists(), 'pay total amount')
    expect(storefront.wrapper.get('[data-testid="pay-total-amount"]').text()).toBe('¥190.00')
    expect(storefront.wrapper.find('[data-testid="mock-pay-panel"]').exists()).toBe(true)
    const subOrderEl = storefront.wrapper.find('[data-testid^="pay-suborder-"]')
    expect(subOrderEl.exists()).toBe(true)
    const orderNo = subOrderEl.attributes('data-testid')!.replace('pay-suborder-', '')

    await storefront.wrapper.get('[data-testid="mock-pay-secret-input"]').setValue(env.mockPaySecret)
    await storefront.wrapper.get('[data-testid="mock-pay-callback-btn"]').trigger('click')
    await harness.waitUntil(
      () => storefront.wrapper.find('[data-testid="pay-success-banner"]').exists(),
      'pay success banner',
    )

    // =========================================================================
    // Step 4: Admin ship -> Storefront confirm receipt -> Loyalty SILVER & redeem
    // =========================================================================
    const adminOrders = await harness.mountAdmin('/trade/orders')
    await harness.waitUntil(() => adminOrders.wrapper.text().includes(orderNo), 'order in admin orders list')
    const detailBtn = adminOrders.wrapper.findAll('button').find((b) => b.text().includes('详情与发货'))
    expect(detailBtn).toBeDefined()
    await detailBtn!.trigger('click')
    await harness.waitUntil(
      () => adminOrders.wrapper.find('[data-testid="open-ship-modal-btn"]').exists(),
      'open ship modal btn',
    )
    await adminOrders.wrapper.get('[data-testid="open-ship-modal-btn"]').trigger('click')
    await harness.waitUntil(
      () => adminOrders.wrapper.find('[data-testid="ship-tracking-input"]').exists(),
      'ship tracking input',
    )
    await adminOrders.wrapper.get('[data-testid="ship-tracking-input"]').setValue('SF-B2C-0001')
    await adminOrders.wrapper.get('[data-testid="ship-submit-btn"]').trigger('click')
    await harness.waitUntil(() => adminOrders.wrapper.text().includes('SF-B2C-0001'), 'shipment created in drawer')

    const storefrontOrder = await harness.mountStorefront(`/orders/${orderNo}`)
    await harness.waitUntil(
      () => storefrontOrder.wrapper.find('[data-testid="confirm-receipt-btn"]').exists(),
      'confirm receipt btn',
    )
    expect(storefrontOrder.wrapper.get('[data-testid="shipment-tracking-no"]').text()).toContain('SF-B2C-0001')
    await storefrontOrder.wrapper.get('[data-testid="confirm-receipt-btn"]').trigger('click')
    await harness.waitUntil(
      () => storefrontOrder.wrapper.find('[data-testid="confirm-dialog-submit"]').exists(),
      'confirm receipt dialog',
    )
    await storefrontOrder.wrapper.get('[data-testid="confirm-dialog-submit"]').trigger('click')
    await harness.waitUntil(
      () => storefrontOrder.wrapper.find('[data-testid="detail-order-status"]').text().includes('已完成'),
      'order status COMPLETED',
    )

    // Miniapp full-stack order journey: parcel/tracks, evidence upload, after-sale cancel, completed-order review
    await smokeMemberOrderJourney(harness, orderNo, 'SF-B2C-0001')

    await storefrontOrder.navigate('/loyalty')
    await harness.waitUntil(
      () => storefrontOrder.wrapper.find('[data-testid="loyalty-points-balance"]').exists(),
      'loyalty balance visible',
    )
    expect(storefrontOrder.wrapper.get('[data-testid="loyalty-points-balance"]').text().trim()).toBe('190')
    expect(storefrontOrder.wrapper.get('[data-testid="loyalty-growth-value"]').text().trim()).toBe('19000')
    expect(storefrontOrder.wrapper.get('[data-testid="loyalty-tier-badge"]').text().trim()).toBe('SILVER')

    // Redeem 10 points -> 180 remaining
    await storefrontOrder.wrapper.get('[data-testid="redeem-template-id"]').setValue(couponTemplateId)
    await storefrontOrder.wrapper.get('[data-testid="redeem-points-cost"]').setValue('10')
    await clickEnabled(harness, storefrontOrder.wrapper, '[data-testid="redeem-submit-btn"]', 'redeem 10 pts')
    await harness.waitUntil(
      () => storefrontOrder.wrapper.find('[data-testid="redeem-success-card"]').exists(),
      'redeem success card',
    )
    expect(storefrontOrder.wrapper.get('[data-testid="loyalty-points-balance"]').text().trim()).toBe('180')

    // Over-redeem (500 > 180) -> 409 MALL_B2C_INSUFFICIENT_POINTS
    await storefrontOrder.wrapper.get('[data-testid="redeem-refresh-idem"]').trigger('click')
    await storefrontOrder.wrapper.get('[data-testid="redeem-points-cost"]').setValue('500')
    await clickEnabled(harness, storefrontOrder.wrapper, '[data-testid="redeem-submit-btn"]', 'redeem 500 pts')
    await harness.waitUntil(
      () => storefrontOrder.wrapper.find('[data-testid="redeem-error"]').exists(),
      'redeem insufficient points error',
    )
    expect(storefrontOrder.wrapper.get('[data-testid="redeem-error"]').text()).toContain(
      'MALL_B2C_INSUFFICIENT_POINTS',
    )
    expect(
      auditor.findLastStatus('storefront', 'POST', '/api/v1/mall/b2c/loyalty/points/redeem-coupon'),
    ).toBe(409)

    // =========================================================================
    // Step 5: Partial after-sale refund (1 of 2 items = 10000 gross / 9500 paid) & clawback
    // =========================================================================
    await storefrontOrder.navigate(`/orders/${orderNo}`)
    await harness.waitUntil(
      () => storefrontOrder.wrapper.find('[data-testid="open-after-sale-btn"]').exists(),
      'open after sale btn',
    )
    await storefrontOrder.wrapper.get('[data-testid="open-after-sale-btn"]').trigger('click')
    await harness.waitUntil(
      () => storefrontOrder.wrapper.find('[data-testid="after-sale-submit-btn"]').exists(),
      'after sale modal',
    )
    const asQtyInput = storefrontOrder.wrapper.get('input[type="number"][min="0"]')
    await asQtyInput.setValue('1')
    await storefrontOrder.wrapper.get('[data-testid="after-sale-submit-btn"]').trigger('click')
    await harness.waitUntil(
      () => storefrontOrder.wrapper.text().includes('平台审核中') &&
        Boolean(auditor.findLastResponse('storefront', 'POST', '/api/v1/mall/after-sales')),
      'after sale card created',
    )
    const asApplied = auditor.findLastResponse<{
      afterSale: { afterSaleNo: string; status: string; refundGoodsCents: number; refundBuyerCents: number }
    }>('storefront', 'POST', '/api/v1/mall/after-sales')
    expect(asApplied!.afterSale.status).toBe('PLATFORM_REVIEWING')
    expect(asApplied!.afterSale.refundBuyerCents).toBe(9500)

    const adminAfterSales = await harness.mountAdmin('/trade/after-sales')
    await harness.waitUntil(
      () => adminAfterSales.wrapper.text().includes(asApplied!.afterSale.afterSaleNo),
      'after-sale in admin table',
    )
    const inspectAsBtn = adminAfterSales.wrapper
      .findAll('button')
      .find((b) => b.text().includes('查看与处理'))
    expect(inspectAsBtn).toBeDefined()
    await inspectAsBtn!.trigger('click')
    await harness.waitUntil(
      () => adminAfterSales.wrapper.findAll('button').some((b) => b.text().includes('同意退款（仲裁）')),
      'arbitrate approve btn',
    )
    const approveAsBtn = adminAfterSales.wrapper
      .findAll('button')
      .find((b) => b.text().includes('同意退款（仲裁）'))!
    await approveAsBtn.trigger('click')
    await harness.waitUntil(
      () => adminAfterSales.wrapper.find('[data-testid="confirm-dialog-submit"]').exists(),
      'after-sale confirm dialog',
    )
    await adminAfterSales.wrapper.get('[data-testid="confirm-dialog-submit"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.findLastResponse<{ afterSale: { status: string } }>(
          'admin',
          'POST',
          /\/api\/v1\/mall\/admin\/after-sales\/.*\/arbitrate$/,
        )?.afterSale.status === 'REFUNDED',
      'after-sale REFUNDED',
    )

    const storefrontLoyalty = await harness.mountStorefront('/loyalty')
    await harness.waitUntil(
      () => storefrontLoyalty.wrapper.find('[data-testid="ledger-row-AFTERSALE_CLAWBACK"]').exists(),
      'AFTERSALE_CLAWBACK ledger row',
    )
    const pointsAfterClawback = Number.parseInt(
      storefrontLoyalty.wrapper.get('[data-testid="loyalty-points-balance"]').text().trim(),
      10,
    )
    expect(pointsAfterClawback).toBeLessThan(180)
    expect(pointsAfterClawback).toBeGreaterThanOrEqual(0)
    expect(pointsAfterClawback).toBe(85)

    // B2C daily check-in full-stack smoke: admin rule, storefront calendar/streak, idempotent same-day credit
    const b2cAdminApi = createB2cAdminApi()
    await b2cAdminApi.createCheckinRule({
      effectiveFrom: new Date(Date.now() - 60_000).toISOString(),
      timezone: 'Asia/Shanghai',
      basePoints: 10,
      cycleDays: 7,
      cycleBonusPoints: 70,
      status: 'ACTIVE',
    })
    await storefrontLoyalty.navigate('/')
    await storefrontLoyalty.navigate('/loyalty')
    await harness.waitUntil(
      () => storefrontLoyalty.wrapper.find('[data-testid="checkin-card"]').exists() &&
        storefrontLoyalty.wrapper.find('[data-testid="checkin-calendar"]').exists() &&
        !storefrontLoyalty.wrapper.get('[data-testid="checkin-btn"]').attributes('disabled'),
      'storefront checkin card visible',
    )
    expect(storefrontLoyalty.wrapper.get('[data-testid="checkin-calendar"]').text()).toContain('今日')
    await storefrontLoyalty.wrapper.get('[data-testid="checkin-btn"]').trigger('click')
    await harness.waitUntil(
      () => storefrontLoyalty.wrapper.get('[data-testid="checkin-btn"]').text().includes('今日已签到') &&
        storefrontLoyalty.wrapper.find('[data-testid="checkin-history-list"], [data-testid^="checkin-history-"]').exists() &&
        storefrontLoyalty.wrapper.get('[data-testid="loyalty-points-balance"]').text().trim() === '95',
      'storefront checkin credited once',
    )
    expect(storefrontLoyalty.wrapper.get('[data-testid="checkin-streak"]').text()).toBe('1')

    // =========================================================================
    // Step 6: Platform double-entry ledger reconciliation
    // =========================================================================
    const adminReconcile = await harness.mountAdmin('/ops/reconcile')
    await harness.waitUntil(
      () => adminReconcile.wrapper.find('[data-testid="trigger-reconcile-btn"]').exists(),
      'trigger reconcile btn',
    )
    await adminReconcile.wrapper.get('[data-testid="trigger-reconcile-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.findLastResponse<{ balanced: boolean; discrepancyCount: number }>(
          'admin',
          'POST',
          '/api/v1/mall/admin/ops/reconcile-now',
        ) !== undefined,
      'reconcile-now response',
    )
    const recResult = auditor.findLastResponse<{ balanced: boolean; discrepancyCount: number }>(
      'admin',
      'POST',
      '/api/v1/mall/admin/ops/reconcile-now',
    )!
    expect(recResult.balanced).toBe(true)
    expect(recResult.discrepancyCount).toBe(0)
    await harness.waitUntil(() => adminReconcile.wrapper.text().includes('账目平衡'), 'reconcile table balanced')

    // Final hard assertions for Path A isolation
    expect(auditor.countCalls('merchant', /^\/api\/v1\/mall\/merchant\//)).toBe(0)
    expect(auditor.countCalls('merchant', /onboarding/)).toBe(0)
    expect(
      auditor.countCalls('admin', /^\/api\/v1\/mall\/admin\/(merchants|settlements|withdrawals)/),
    ).toBe(0)
  })

  it('executes S1-S3 full-stack flows in Path A (channels, bills, address, media, tracks, reviews, guarantees, overview/csv, coupon-return, seckill, distribution)', async () => {
    vi.stubEnv('VITE_ENABLE_MOCK_PAY', 'true')
    harness = new E2eHarness()
    const { auditor, env } = harness
    expect(env.path).toBe('b2c')

    // =========================================================================
    // S1-A: Admin payment channels, payment compensate & T+1 channel bill reconcile
    // =========================================================================
    const admin = await harness.mountAdmin('/login')
    await loginAdminUi(admin, env.adminUsername, env.adminPassword)
    await admin.navigate('/ops/payment-channels')
    await harness.waitUntil(
      () => admin.wrapper.find('[data-testid="trigger-payment-compensate-btn"]').exists(),
      'payment channels view loaded',
    )
    await clickEnabled(
      harness,
      admin.wrapper,
      '[data-testid="trigger-payment-compensate-btn"]',
      'trigger payment compensate',
    )
    await harness.waitUntil(
      () => admin.wrapper.find('[data-testid="compensate-summary-banner"]').exists(),
      'compensate summary banner',
    )

    const adminApi = getAdminApi()
    await admin.wrapper.get('[data-testid="tab-bills"]').trigger('click')
    await harness.waitUntil(
      () => admin.wrapper.find('[data-testid="run-channel-bill-btn"]').exists(),
      'channel bills tab loaded',
    )
    const billPage = await adminApi.listChannelBills({ page: 1, pageSize: 10 })
    expect(Array.isArray(billPage.items)).toBe(true)
    await expect(
      adminApi.reconcileChannelBill({
        channelCode: 'MOCK_GATEWAY',
        billDate: '2026-12-06',
        billType: 'ALL',
      }),
    ).rejects.toThrow(/not supported/i)

    // =========================================================================
    // S1-B & S2 & S3 Admin setup: Media presign/confirm, Guarantee, Category, Shipping, SPU, Coupon, Seckill, Distribution
    // =========================================================================
    const presign = await adminApi.presignMedia({
      fileName: 's1b-banner.png',
      contentType: 'image/png',
      sizeBytes: 67,
      bizFolder: 'admin',
    })
    expect(presign.objectKey).toBeTruthy()
    const uploadTarget = presign.uploadUrl.startsWith('/') ? `${env.apiUrl}${presign.uploadUrl}` : presign.uploadUrl
    const validPng = new Uint8Array([
      137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82,
      0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0, 31, 21, 196, 137,
      0, 0, 0, 10, 73, 68, 65, 84, 120, 156, 99, 0, 1, 0, 0, 5, 0, 1, 13, 10, 45, 180,
      0, 0, 0, 0, 73, 69, 78, 68, 174, 66, 96, 130,
    ])
    const putRes = await nodeHttpFetch(uploadTarget, {
      method: 'PUT',
      headers: { 'Content-Type': 'image/png' },
      body: validPng,
    })
    expect(putRes.ok).toBe(true)
    const confirmedMedia = await adminApi.confirmMedia({
      objectKey: presign.objectKey,
      fileName: 's1b-banner.png',
    })
    expect(confirmedMedia.url).toBeTruthy()

    const guarantee = await adminApi.createGuarantee({
      serviceCode: 'B2C_7D_RETURN',
      name: '七天无理由退货',
      description: '官方自营保障',
    })

    const cat = await adminApi.createCategory({ categoryCode: 'B2C_S3_CAT', name: 'S3自营专区', sortOrder: 2 })
    const ship = await adminApi.createShippingTemplate({
      templateCode: 'SHIP_B2C_S3_FREE',
      name: 'S3自营包邮',
      chargeType: 'FREE',
      freeThresholdCents: 0,
      rules: [{ regionCode: 'DEFAULT', firstUnit: 1, firstFeeCents: 0, extraUnit: 1, extraFeeCents: 0 }],
    })
    const createdSpu = await adminApi.createSpu({
      spuCode: 'SPU-B2C-S3',
      title: 'S3旗舰智能手表',
      categoryId: cat.id,
      shippingTemplateId: ship.id,
      skus: [
        {
          skuCode: 'SKU-B2C-S3-BLK',
          skuName: '曜石黑 44mm',
          spec: { 颜色: '曜石黑', 尺寸: '44mm' },
          salePriceCents: 10000,
          initialStock: 20,
        },
      ],
    })
    await adminApi.bindSpuGuarantees(createdSpu.spu.id, [guarantee.id])
    await adminApi.publishSpu(createdSpu.spu.id)
    const s3SpuId = createdSpu.spu.id
    const s3SkuId = createdSpu.skus[0]!.id

    const nowMs = Date.now()
    const s3Coupon = await adminApi.createCouponTemplate({
      templateCode: 'CPN_B2C_S3_RET',
      name: 'S3退券验证券',
      discountType: 'FIXED_AMOUNT',
      fundingParty: 'PLATFORM',
      platformShareBps: 10000,
      thresholdCents: 5000,
      discountValue: 1000,
      totalQuota: 50,
      perMemberLimit: 5,
      validFrom: new Date(nowMs - 60_000).toISOString(),
      validTo: new Date(nowMs + 86_400_000).toISOString(),
    })

    const seckillCreated = await adminApi.createSeckillActivity({
      title: 'PathA 整点秒杀',
      startAt: new Date(nowMs - 60_000).toISOString(),
      endAt: new Date(nowMs + 3_600_000).toISOString(),
      status: 'ACTIVE',
    })
    const seckillActivity = seckillCreated.activity
    await adminApi.upsertSeckillItem(seckillActivity.id, {
      skuId: s3SkuId,
      seckillPriceCents: 5000,
      totalStock: 10,
      onceLimit: 1,
      userTotalLimit: 1,
    })

    await adminApi.updateDistributionConfig({
      enabled: true,
      level1Bps: 500,
      level2Bps: 200,
      freezeDays: 7,
    })

    // =========================================================================
    // S1-B & S3: Storefront Member A (Addresses CRUD, Guarantee view, Coupon + Full Refund Safe Return, Invite Code)
    // =========================================================================
    const sfA = await harness.mountStorefront('/register')
    await harness.waitUntil(() => sfA.wrapper.find('[data-testid="reg-mobile"]').exists(), 'sfA register form')
    await sfA.wrapper.get('[data-testid="reg-mobile"]').setValue('13900001002')
    await sfA.wrapper.get('[data-testid="reg-nickname"]').setValue('PathA_S3买家A')
    await sfA.wrapper.get('[data-testid="reg-password"]').setValue('BuyerPass123!')
    await sfA.wrapper.get('[data-testid="reg-confirm"]').setValue('BuyerPass123!')
    await sfA.wrapper.get('[data-testid="reg-submit"]').trigger('click')
    await harness.waitUntil(() => sfA.router.currentRoute.value.name === 'home', 'sfA home')

    // S1-B: Address Book CRUD
    await sfA.navigate('/addresses')
    await harness.waitUntil(
      () => sfA.wrapper.find('[data-testid="open-create-address-btn"]').exists(),
      'open create address btn',
    )
    await sfA.wrapper.get('[data-testid="open-create-address-btn"]').trigger('click')
    await harness.waitUntil(() => sfA.wrapper.find('[data-testid="addr-book-name"]').exists(), 'address form')
    await sfA.wrapper.get('[data-testid="addr-book-name"]').setValue('张三')
    await sfA.wrapper.get('[data-testid="addr-book-mobile"]').setValue('13900001002')
    const sfAApi = getStorefrontApi()
    await harness.waitUntil(
      () => sfA.wrapper.findAll('[data-testid="addr-book-province"] option').some((o) => o.element.value !== ''),
      'province options loaded',
    )
    const provinceSelect = sfA.wrapper.get('[data-testid="addr-book-province"]')
    const firstProvinceOpt = provinceSelect.findAll('option').find((o) => o.element.value !== '')!
    await provinceSelect.setValue(firstProvinceOpt.element.value)
    await harness.waitUntil(
      () => sfA.wrapper.findAll('[data-testid="addr-book-city"] option').some((o) => o.element.value !== ''),
      'city options loaded',
    )
    const firstCityOpt = sfA.wrapper.findAll('[data-testid="addr-book-city"] option').find((o) => o.element.value !== '')!
    await sfA.wrapper.get('[data-testid="addr-book-city"]').setValue(firstCityOpt.element.value)
    await harness.waitUntil(
      () => sfA.wrapper.findAll('[data-testid="addr-book-district"] option').some((o) => o.element.value !== ''),
      'district options loaded',
    )
    const firstDistOpt = sfA.wrapper.findAll('[data-testid="addr-book-district"] option').find((o) => o.element.value !== '')!
    await sfA.wrapper.get('[data-testid="addr-book-district"]').setValue(firstDistOpt.element.value)
    await sfA.wrapper.get('[data-testid="addr-book-detail"]').setValue('西湖大道 100 号')
    await sfA.wrapper.get('[data-testid="addr-book-default"]').setValue(true)
    await clickEnabled(harness, sfA.wrapper, '[data-testid="addr-book-submit"]', 'save address')
    await harness.waitUntil(() => sfA.wrapper.text().includes('西湖大道 100 号'), 'saved address rendered')
    const addrList = await sfAApi.listAddresses()
    expect(addrList.items.length).toBeGreaterThanOrEqual(1)

    // S2: Product detail guarantees check & add to cart
    await sfA.navigate(`/products/${s3SpuId}`)
    await harness.waitUntil(
      () => sfA.wrapper.find('[data-testid="detail-guarantees"]').exists(),
      'detail guarantees rendered',
    )
    expect(sfA.wrapper.get('[data-testid="detail-guarantees"]').text()).toContain('七天无理由退货')
    await sfA.wrapper.get('[data-testid="add-to-cart-btn"]').trigger('click')
    await harness.waitUntil(() => sfA.wrapper.find('[data-testid="cart-badge"]').text() === '1', 'cart badge 1')

    // Claim coupon & checkout using saved address + payment channel query
    await smokeMemberCheckout(harness, s3SkuId, s3Coupon.id, 1000)
    const claimedS3 = await sfAApi.claimCoupon(s3Coupon.id)
    const channelsResp = await sfAApi.listPaymentChannels()
    expect(channelsResp.some((c) => c.channelCode === 'MOCK_GATEWAY')).toBe(true)

    await sfA.navigate('/checkout')
    await harness.waitUntil(
      () => sfA.wrapper.find('[data-testid="checkout-address-book"]').exists(),
      'checkout address book visible',
    )
    await harness.waitUntil(
      () =>
        sfA.wrapper.find(`[data-testid="checkout-coupon-select"] option[value="${claimedS3.couponNo}"]`).exists() ||
        sfA.wrapper
          .find(`[data-testid="checkout-platform-coupon-select"] option[value="${claimedS3.couponNo}"]`)
          .exists(),
      'S3 coupon option in checkout',
    )
    if (sfA.wrapper.find(`[data-testid="checkout-platform-coupon-select"] option[value="${claimedS3.couponNo}"]`).exists()) {
      await sfA.wrapper.get('[data-testid="checkout-platform-coupon-select"]').setValue(claimedS3.couponNo)
    } else {
      await sfA.wrapper.get('[data-testid="checkout-coupon-select"]').setValue(claimedS3.couponNo)
    }
    await harness.waitUntil(
      () => sfA.wrapper.find('[data-testid="checkout-pay-amount"]').text() === '¥90.00',
      'checkout pay amount ¥90.00',
    )
    await sfA.wrapper.get('[data-testid="place-order-btn"]').trigger('click')
    await harness.waitUntil(() => sfA.router.currentRoute.value.name === 'pay', 'navigate to pay')
    await harness.waitUntil(() => sfA.wrapper.find('[data-testid="pay-total-amount"]').exists(), 'pay total amount')
    const payOrderNo = String(sfA.router.currentRoute.value.params.payOrderNo)
    const polledPayOrder = await sfAApi.getPayOrder(payOrderNo)
    expect(polledPayOrder.payOrder.status).toBe('UNPAID')
    const subOrderA = sfA.wrapper.find('[data-testid^="pay-suborder-"]').attributes('data-testid')!.replace('pay-suborder-', '')
    await sfA.wrapper.get('[data-testid="mock-pay-secret-input"]').setValue(env.mockPaySecret)
    await sfA.wrapper.get('[data-testid="mock-pay-callback-btn"]').trigger('click')
    await harness.waitUntil(() => sfA.wrapper.find('[data-testid="pay-success-banner"]').exists(), 'pay success')

    // S3: Full-order refund -> safe coupon return to AVAILABLE/UNUSED
    await sfA.navigate(`/orders/${subOrderA}`)
    await harness.waitUntil(() => sfA.wrapper.find('[data-testid="open-after-sale-btn"]').exists(), 'after sale btn')
    await sfA.wrapper.get('[data-testid="open-after-sale-btn"]').trigger('click')
    await harness.waitUntil(() => sfA.wrapper.find('[data-testid="after-sale-submit-btn"]').exists(), 'after sale modal')
    await sfA.wrapper.get('[data-testid="after-sale-submit-btn"]').trigger('click')
    await harness.waitUntil(() => sfA.wrapper.find('[data-testid^="after-sale-status-"]').exists(), 'after sale created')
    const asA = auditor.findLastResponse<{ afterSale: { afterSaleNo: string } }>(
      'storefront',
      'POST',
      '/api/v1/mall/after-sales',
    )!
    await adminApi.arbitrateAfterSale(asA.afterSale.afterSaleNo, { decision: 'APPROVE', remark: 'S3 full refund coupon return' })
    const availableAfterRefund = await sfAApi.listMyCoupons('AVAILABLE')
    expect(availableAfterRefund.some((c) => c.couponNo === claimedS3.couponNo)).toBe(true)

    // S3: Get Member A invite code for 2-tier distribution
    await sfA.navigate('/distribution')
    await harness.waitUntil(() => sfA.wrapper.find('[data-testid="my-invite-code"]').exists(), 'invite code visible')
    const distProfileA = await sfAApi.getMyDistributionProfile()
    expect(distProfileA.inviteCode).toBeTruthy()

    // Logout Member A before registering Member B
    await sfA.wrapper.get('[data-testid="logout-btn"]').trigger('click')
    await harness.waitUntil(() => !harness.storage.getItem('lm_member_access_token'), 'sfA logged out')

    // =========================================================================
    // S1-B, S2, S3: Storefront Member B (Bind Invite Code, Order -> Tracks -> Review + Reply, Seckill limitPerUser, Commission Freeze)
    // =========================================================================
    const sfB = await harness.mountStorefront('/register')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid="reg-mobile"]').exists(), 'sfB register form')
    await sfB.wrapper.get('[data-testid="reg-mobile"]').setValue('13900001003')
    await sfB.wrapper.get('[data-testid="reg-nickname"]').setValue('PathA_S3下线B')
    await sfB.wrapper.get('[data-testid="reg-password"]').setValue('BuyerPass123!')
    await sfB.wrapper.get('[data-testid="reg-confirm"]').setValue('BuyerPass123!')
    await sfB.wrapper.get('[data-testid="reg-submit"]').trigger('click')
    await harness.waitUntil(() => sfB.router.currentRoute.value.name === 'home', 'sfB home')

    const sfBApi = getStorefrontApi()
    await sfBApi.bindDistributorReferrer({ inviteCode: distProfileA.inviteCode })

    // Member B places normal order -> Pay -> Admin Ship -> Tracks -> Confirm Receipt -> Review -> Admin Reply
    await sfB.navigate(`/products/${s3SpuId}`)
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid="add-to-cart-btn"]').exists(), 'sfB add to cart')
    await sfB.wrapper.get('[data-testid="add-to-cart-btn"]').trigger('click')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid="cart-badge"]').text() === '1', 'sfB cart 1')
    await sfB.navigate('/checkout')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid="addr-name"]').exists(), 'sfB checkout addr')
    await sfB.wrapper.get('[data-testid="addr-province"]').setValue('浙江省')
    await sfB.wrapper.get('[data-testid="addr-city"]').setValue('杭州市')
    await sfB.wrapper.get('[data-testid="addr-district"]').setValue('西湖区')
    await sfB.wrapper.get('[data-testid="addr-detail"]').setValue('文三路 88 号')
    await sfB.wrapper.get('[data-testid="addr-name"]').setValue('李四')
    await sfB.wrapper.get('[data-testid="addr-mobile"]').setValue('13900001003')
    await sfB.wrapper.get('[data-testid="place-order-btn"]').trigger('click')
    await harness.waitUntil(() => sfB.router.currentRoute.value.name === 'pay', 'sfB pay view')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid^="pay-suborder-"]').exists(), 'sfB pay suborder')
    const subOrderB = sfB.wrapper.find('[data-testid^="pay-suborder-"]').attributes('data-testid')!.replace('pay-suborder-', '')
    await sfB.wrapper.get('[data-testid="mock-pay-secret-input"]').setValue(env.mockPaySecret)
    await sfB.wrapper.get('[data-testid="mock-pay-callback-btn"]').trigger('click')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid="pay-success-banner"]').exists(), 'sfB pay success')

    // Admin ship
    const orderDetailB = await adminApi.getOrder(subOrderB)
    await adminApi.createShipment(subOrderB, {
      carrierCode: 'SF',
      carrierName: '顺丰速运',
      trackingNo: 'SF-S1B-TRACK-1',
      items: orderDetailB.items.map((i) => ({ orderItemId: i.id, quantity: i.quantity })),
    })

    // S1-B: Storefront query shipment tracks + confirm receipt + S2 review
    await sfB.navigate(`/orders/${subOrderB}`)
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid^="query-tracks-"]').exists(), 'query tracks btn')
    await sfB.wrapper.get('[data-testid^="query-tracks-"]').trigger('click')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid^="shipment-tracks-"]').exists(), 'shipment tracks rendered')

    await sfB.wrapper.get('[data-testid="confirm-receipt-btn"]').trigger('click')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid="confirm-dialog-submit"]').exists(), 'confirm dialog')
    await sfB.wrapper.get('[data-testid="confirm-dialog-submit"]').trigger('click')
    await harness.waitUntil(
      () => sfB.wrapper.find('[data-testid="detail-order-status"]').text().includes('已完成'),
      'sfB order COMPLETED',
    )

    // S2: Submit product review & Admin reply
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid^="open-review-"]').exists(), 'open review btn')
    await sfB.wrapper.get('[data-testid^="open-review-"]').trigger('click')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid="review-content-input"]').exists(), 'review input')
    await sfB.wrapper.get('[data-testid="review-content-input"]').setValue('表盘清晰，续航很棒！')
    await clickEnabled(harness, sfB.wrapper, '[data-testid="submit-review-btn"]', 'submit review')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid^="item-reviewed-"]').exists(), 'item reviewed badge')
    const reviewResp = auditor.findLastResponse<{ reviewNo: string }>(
      'storefront',
      'POST',
      `/api/v1/mall/orders/${subOrderB}/reviews`,
    )!
    await adminApi.replyReview(reviewResp.reviewNo, '感谢支持自营旗舰商品！')

    await sfB.navigate(`/products/${s3SpuId}`)
    await harness.waitUntil(
      () =>
        sfB.wrapper.find('[data-testid="detail-reviews-section"]').exists() &&
        sfB.wrapper.text().includes('表盘清晰，续航很棒！') &&
        sfB.wrapper.text().includes('感谢支持自营旗舰商品！'),
      'product detail shows review and admin reply',
    )

    // S3: Seckill order & limitPerUser interception
    await sfB.navigate(`/seckill/${seckillActivity.id}`)
    await harness.waitUntil(() => sfB.wrapper.find(`[data-testid="seckill-buy-btn-${s3SkuId}"]`).exists(), 'seckill buy btn')
    await sfB.wrapper.get(`[data-testid="seckill-buy-btn-${s3SkuId}"]`).trigger('click')
    await harness.waitUntil(() => sfB.router.currentRoute.value.name === 'pay', 'seckill navigated to pay')

    await sfB.navigate(`/seckill/${seckillActivity.id}`)
    await harness.waitUntil(() => sfB.wrapper.find(`[data-testid="seckill-buy-btn-${s3SkuId}"]`).exists(), 'seckill buy btn 2nd')
    await sfB.wrapper.get(`[data-testid="seckill-buy-btn-${s3SkuId}"]`).trigger('click')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid="seckill-error"]').exists(), 'seckill limitPerUser blocked')

    // S3: Verify Distribution Commission Freeze in Admin
    const distOrders = await adminApi.listDistributionOrders({
      beneficiaryMemberId: distProfileA.memberId,
      page: 1,
      pageSize: 10,
    })
    expect(distOrders.items.length).toBeGreaterThanOrEqual(1)
    expect(distOrders.items.some((o) => o.status === 'FROZEN' && o.commissionCents > 0)).toBe(true)

    // S2: Admin Financial Overview & CSV Export
    const adminOverview = await harness.mountAdmin('/')
    await harness.waitUntil(
      () => adminOverview.wrapper.find('[data-testid="admin-overview-paid-gmv"]').exists(),
      'admin overview paid gmv',
    )

    // Admin members segmentation real full-stack smoke: tag create, batch bind, detail summary & B2C loyalty
    await adminOverview.navigate('/members')
    await harness.waitUntil(
      () => adminOverview.wrapper.find('[data-testid^="member-row-"]').exists(),
      'admin members table',
    )
    await adminOverview.wrapper.get('[data-testid="tag-name-input"]').setValue('E2E高价值')
    await adminOverview.wrapper.get('[data-testid="create-tag-btn"]').trigger('click')
    await harness.waitUntil(
      () => Boolean(auditor.findLastResponse<{ id: string }>('admin', 'POST', '/api/v1/mall/admin/member-tags')),
      'admin tag response',
    )
    const tagResp = auditor.findLastResponse<{ id: string }>(
      'admin',
      'POST',
      '/api/v1/mall/admin/member-tags',
    )!
    expect(tagResp.id).toBeTruthy()
    await harness.waitUntil(
      () => adminOverview.wrapper.find(`[data-testid="tag-row-${tagResp.id}"]`).exists() &&
        adminOverview.wrapper.get('[data-testid="batch-target-select"]').findAll('option')
          .some((o) => o.element.value === `tag:${tagResp.id}`),
      'admin tag row and target option ready',
    )
    await adminOverview.wrapper.get('[data-testid^="select-member-"]').setValue(true)
    await adminOverview.wrapper.get('[data-testid="batch-target-select"]').setValue(`tag:${tagResp.id}`)
    await adminOverview.wrapper.get('[data-testid="batch-add-btn"]').trigger('click')
    await harness.waitUntil(
      () => adminOverview.wrapper.get(`[data-testid="tag-row-${tagResp.id}"]`).text().includes('1 人'),
      'admin tag member count updated',
    )
    await adminOverview.wrapper.get('[data-testid^="view-member-"]').trigger('click')
    await harness.waitUntil(
      () => adminOverview.wrapper.find('[data-testid="member-detail"]').exists() &&
        adminOverview.wrapper.text().includes('消费净额') &&
        adminOverview.wrapper.find('[data-testid="member-loyalty"]').exists(),
      'admin member detail summary and B2C loyalty',
    )
    expect(adminOverview.wrapper.get('[data-testid="member-detail"]').text()).toContain('****')
    const ordersCsvRes = await adminApi.exportOrdersCsv()
    expect(ordersCsvRes.text).toContain('order_no')

    // J1: bind an Admin, then fulfill a paid order with new pickup checkout disabled.
    const shop = await adminApi.createPickupStore({
      storeNo: 'E2E_SELF', name: '自营自提点', contactName: '店长', contactMobile: '13900001004',
      provinceName: '浙江省', cityName: '杭州市', districtName: '西湖区', detailAddress: '测试路1号',
      businessHours: Array.from({ length: 7 }, (_, i) => ({
        dayOfWeek: i + 1, openTime: '09:00', closeTime: '18:00', closed: false,
      })),
    })
    await adminApi.replacePickupStoreProducts(shop.id, { spuIds: [s3SpuId] })
    await adminOverview.navigate('/pickup')
    const field = (id: string) => adminOverview.wrapper.get(`[data-testid="admin-pickup-${id}"]`)
    await harness.waitUntil(() => adminOverview.wrapper.find('[data-testid="admin-pickup-staff-card"]').exists(), 'pickup staff')
    await field('staff-no').setValue('E2E_STAFF')
    await field('staff-name').setValue('测试核销员')
    await field('staff-mobile').setValue('13900001005')
    await field('staff-operator').setValue('1')
    await field('staff-add').trigger('click')
    await harness.waitUntil(() => adminOverview.wrapper.text().includes('E2E_STAFF'), 'staff binding saved')
    await field('setting-toggle').trigger('click')
    await harness.waitUntil(() => adminOverview.wrapper.text().includes('自提已开启'), 'pickup enabled')
    const pickup = await sfBApi.placeOrder({
      idempotencyKey: 'j1-e2e-pickup', items: [{ skuId: s3SkuId, quantity: 1 }],
      fulfillmentType: 'PICKUP', pickupStoreId: shop.id, payChannel: 'MOCK_GATEWAY',
    })
    const pickupNo = pickup.orders[0].order.orderNo
    const buyer = await harness.mountStorefront(`/pay/${pickup.payOrder.payOrderNo}`)
    await harness.waitUntil(() => buyer.wrapper.find('[data-testid="mock-pay-secret-input"]').exists(), 'pickup pay')
    await buyer.wrapper.get('[data-testid="mock-pay-secret-input"]').setValue(env.mockPaySecret)
    await buyer.wrapper.get('[data-testid="mock-pay-callback-btn"]').trigger('click')
    await harness.waitUntil(() => buyer.wrapper.find('[data-testid="pay-success-banner"]').exists(), 'pickup paid')
    const closed = await adminApi.updatePickupSetting({ enabled: false, version: (await adminApi.getPickupSetting()).version })
    expect(closed.enabled).toBe(false)
    const credential = await smokePickupCredential(harness, pickupNo)
    await expect(adminApi.lookupPickupVerification({ code: credential.first })).rejects.toMatchObject({
      status: 409, errorCode: 'MALL_PICKUP_CREDENTIAL_INVALID',
    })
    const scanned = await adminApi.lookupPickupVerification({ code: credential.current })
    expect(scanned.orderNo).toBe(pickupNo)
    expect(scanned.storeId).toBe(shop.id)
    const verifier = await harness.mountAdmin('/pickup/verify')
    const verify = (id: string) => verifier.wrapper.find(`[data-testid="admin-verify-${id}"]`)
    await harness.waitUntil(() => verify('code').exists(), 'admin verification')
    await verify('code').setValue(credential.shortCode)
    await verify('lookup-btn').trigger('click')
    await harness.waitUntil(() => verify('preview').exists(), 'admin order preview')
    expect(verify('preview').text()).toContain(pickupNo)
    await verify('confirm-btn').trigger('click')
    await harness.waitUntil(() => verify('success').exists() && verify('logs-card').text().includes('CONFIRM'), 'pickup audit')
    expect(verify('success').text()).toContain(pickupNo)
    expect((await sfBApi.getMyOrder(pickupNo)).order.status).toBe('COMPLETED')

    // Final hard assertions for Path A isolation
    expect(auditor.countCalls('merchant', /^\/api\/v1\/mall\/merchant\//)).toBe(0)
    expect(auditor.countCalls('admin', /^\/api\/v1\/mall\/admin\/(merchants|settlements|withdrawals)/)).toBe(0)
  }, 180_000)
})
