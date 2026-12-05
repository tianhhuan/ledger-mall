import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  clickEnabled,
  E2eHarness,
  loginAdminUi,
  setMoneyInput,
} from './harness'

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
      spu: { id: string }
      skus: Array<{ id: string; skuCode: string }>
    }>('admin', 'POST', '/api/v1/mall/admin/spus')
    const spuId = spuCreated!.spu.id
    const sku100Id = spuCreated!.skus.find((s) => s.skuCode === 'SKU-B2C-100')!.id

    // Publish self-operated SPU (auto-approves and puts ON_SALE in B2C)
    const publishBtn = admin.wrapper.findAll('button').find((b) => b.text().trim() === '发布')
    expect(publishBtn).toBeDefined()
    await publishBtn!.trigger('click')
    await harness.waitUntil(() => admin.wrapper.text().includes('在售中'), 'SPU published ON_SALE')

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
    await storefront.navigate(`/products/${spuId}`)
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
    await harness.waitUntil(() => storefront.wrapper.find('[data-testid="claim-template-id"]').exists(), 'claim coupon input')
    await storefront.wrapper.get('[data-testid="claim-template-id"]').setValue(couponTemplateId)
    await storefront.wrapper.get('[data-testid="claim-coupon-btn"]').trigger('click')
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
      () => storefrontOrder.wrapper.find('[data-testid^="after-sale-status-"]').exists(),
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
})
