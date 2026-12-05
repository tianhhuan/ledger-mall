import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  clickEnabled,
  E2eHarness,
  loginAdminUi,
  loginMerchantUi,
  logoutMerchantUi,
  setBpsInput,
  setMoneyInput,
  type MountedAppContext,
} from './harness'

async function submitOnboardingUi(
  harness: E2eHarness,
  ctx: MountedAppContext,
  opts: {
    merchantCode: string
    merchantName: string
    licenseNo: string
    contactName: string
    contactMobile: string
    commissionBps: string
    bankName: string
    bankHolder: string
    bankAccountNo: string
    ownerUsername: string
    ownerPassword: string
  },
): Promise<{ applicationNo: string; maskedBank: string }> {
  await harness.waitUntil(() => ctx.wrapper.find('[data-testid="ob-merchant-code"]').exists(), 'onboarding form')
  await ctx.wrapper.get('[data-testid="ob-merchant-code"]').setValue(opts.merchantCode)
  await ctx.wrapper.get('[data-testid="ob-merchant-name"]').setValue(opts.merchantName)
  await ctx.wrapper.get('[data-testid="ob-license-no"]').setValue(opts.licenseNo)
  await ctx.wrapper.get('[data-testid="ob-contact-name"]').setValue(opts.contactName)
  await ctx.wrapper.get('[data-testid="ob-contact-mobile"]').setValue(opts.contactMobile)
  await setBpsInput(ctx.wrapper, 'ob-commission-bps', opts.commissionBps)
  await ctx.wrapper.get('[data-testid="ob-bank-name"]').setValue(opts.bankName)
  await ctx.wrapper.get('[data-testid="ob-bank-holder"]').setValue(opts.bankHolder)
  await ctx.wrapper.get('[data-testid="ob-bank-no"]').setValue(opts.bankAccountNo)
  await ctx.wrapper.get('[data-testid="ob-owner-username"]').setValue(opts.ownerUsername)
  await ctx.wrapper.get('[data-testid="ob-owner-password"]').setValue(opts.ownerPassword)
  await clickEnabled(harness, ctx.wrapper, '[data-testid="ob-submit-btn"]', `onboarding submit ${opts.merchantCode}`)

  await harness.waitUntil(
    () =>
      ctx.wrapper.find('[data-testid="onboarding-receipt-no"]').exists() &&
      ctx.wrapper.text().includes(opts.merchantCode),
    `onboarding receipt for ${opts.merchantCode}`,
  )
  const applicationNo = ctx.wrapper.get('[data-testid="onboarding-receipt-no"]').text().trim()
  const maskedBank = ctx.wrapper.get('[data-testid="onboarding-receipt-masked-bank"]').text().trim()
  expect(maskedBank).not.toContain(opts.bankAccountNo)
  expect(maskedBank).not.toContain('v1:')
  expect(maskedBank).toContain('*')
  expect(maskedBank).toContain(opts.bankAccountNo.slice(-4))
  return { applicationNo, maskedBank }
}

async function createMerchantProductUi(
  harness: E2eHarness,
  ctx: MountedAppContext,
  opts: {
    spuCode: string
    categoryId: string
    title: string
    skuCode: string
    skuName: string
    priceYuan: string
    stock: string
    shippingTemplateId: string
  },
): Promise<void> {
  await harness.waitUntil(() => ctx.wrapper.find('[data-testid="open-create-spu-btn"]').exists(), 'open create spu btn')
  await ctx.wrapper.get('[data-testid="open-create-spu-btn"]').trigger('click')
  await harness.waitUntil(() => ctx.wrapper.find('[data-testid="create-spu-code"]').exists(), 'merchant create spu modal')
  await ctx.wrapper.get('[data-testid="create-spu-code"]').setValue(opts.spuCode)
  await ctx.wrapper.get('[data-testid="create-spu-category"]').setValue(opts.categoryId)
  await ctx.wrapper.get('[data-testid="create-spu-title"]').setValue(opts.title)
  await ctx.wrapper.get('#spu-ship-tpl').setValue(opts.shippingTemplateId)
  await ctx.wrapper.get('[data-testid="sku-code-0"]').setValue(opts.skuCode)
  await ctx.wrapper.get('[data-testid="sku-name-0"]').setValue(opts.skuName)
  await ctx.wrapper.get('[data-testid="sku-stock-0"]').setValue(opts.stock)
  await setMoneyInput(ctx.wrapper, 'sku-price-0', opts.priceYuan)
  await clickEnabled(harness, ctx.wrapper, '[data-testid="create-spu-submit"]', `create spu ${opts.spuCode}`)

  await harness.waitUntil(
    () => ctx.wrapper.find(`[data-testid="publish-spu-${opts.spuCode}"]`).exists(),
    `publish btn for ${opts.spuCode}`,
  )
  await clickEnabled(harness, ctx.wrapper, `[data-testid="publish-spu-${opts.spuCode}"]`, `publish ${opts.spuCode}`)
  await harness.waitUntil(
    () => ctx.wrapper.find(`[data-testid="spu-audit-${opts.spuCode}"]`).text().includes('待审核'),
    `${opts.spuCode} status PENDING`,
  )
}

describe('Path B (mall-app-b2b2c) Full-Stack Zero-Balance Tri-Portal E2E', () => {
  let harness: E2eHarness | null = null

  afterEach(() => {
    harness?.cleanup()
    harness = null
    vi.unstubAllEnvs()
  })

  it('executes full B2B2C journey: onboarding, 3-tier commission, split checkout, 27200 settlement, payout to zero, reconcile & freeze eviction', async () => {
    vi.stubEnv('VITE_ENABLE_MOCK_PAY', 'true')
    harness = new E2eHarness()
    const { auditor, env } = harness
    expect(env.path).toBe('b2b2c')

    // =========================================================================
    // Step 1: Path B isolation gates (Admin /b2c/* & Storefront /loyalty)
    // =========================================================================
    const admin = await harness.mountAdmin('/login')
    await loginAdminUi(admin, env.adminUsername, env.adminPassword)
    expect(admin.wrapper.get('[data-testid="deployment-badge"]').text()).toContain('Path B')

    await admin.navigate('/b2c/loyalty')
    await harness.waitUntil(
      () => admin.router.currentRoute.value.name === 'module-disabled',
      'admin /b2c/loyalty blocked to /403-module-disabled in B2B2C',
    )
    expect(auditor.countCalls('admin', /^\/api\/v1\/mall\/admin\/b2c\//)).toBe(0)

    const storefrontProbe = await harness.mountStorefront('/loyalty')
    await harness.waitUntil(
      () => storefrontProbe.router.currentRoute.value.name === 'feature-unavailable',
      'storefront /loyalty blocked to /feature-unavailable in B2B2C',
    )
    expect(auditor.countCalls('storefront', /^\/api\/v1\/mall\/b2c\//)).toBe(0)

    // =========================================================================
    // Step 2: Public onboarding (A & B) -> Admin approval + Categories + Free Shipping + 3-tier Commission
    // =========================================================================
    const merchantOnboardA = await harness.mountMerchant('/onboarding')
    const bankA = '6222021202001234567'
    const appA = await submitOnboardingUi(harness, merchantOnboardA, {
      merchantCode: 'MCH_ALPHA',
      merchantName: '阿尔法严选店',
      licenseNo: '91330100MA2ALPHA01',
      contactName: '张阿尔法',
      contactMobile: '13800001111',
      commissionBps: '800',
      bankName: '招商银行杭州分行',
      bankHolder: '阿尔法电子商务有限公司',
      bankAccountNo: bankA,
      ownerUsername: 'alpha_owner',
      ownerPassword: 'AlphaPass123!',
    })

    // Refresh idempotency key and submit Merchant B on the same onboarding page
    await merchantOnboardA.wrapper.get('[data-testid="ob-refresh-idem-btn"]').trigger('click')
    const bankB = '6222021202007654321'
    const appB = await submitOnboardingUi(harness, merchantOnboardA, {
      merchantCode: 'MCH_BETA',
      merchantName: '贝塔品质店',
      licenseNo: '91330100MA2BETA002',
      contactName: '李贝塔',
      contactMobile: '13800002222',
      commissionBps: '500',
      bankName: '工商银行杭州分行',
      bankHolder: '贝塔商贸有限公司',
      bankAccountNo: bankB,
      ownerUsername: 'beta_owner',
      ownerPassword: 'BetaPass123!',
    })
    expect(appB.applicationNo).not.toBe(appA.applicationNo)

    const adminMerchants = await harness.mountAdmin('/b2b2c/merchants')
    await harness.waitUntil(
      () => adminMerchants.wrapper.find(`[data-testid="inspect-app-${appA.applicationNo}"]`).exists(),
      'appA in admin queue',
    )
    await adminMerchants.wrapper.get(`[data-testid="inspect-app-${appA.applicationNo}"]`).trigger('click')
    await harness.waitUntil(
      () => adminMerchants.wrapper.find('[data-testid="approve-commission-input"] input').exists(),
      'appA drawer',
    )
    expect(adminMerchants.wrapper.get('[data-testid="drawer-masked-bank"]').text()).not.toContain(bankA)
    await setBpsInput(adminMerchants.wrapper, 'approve-commission-input', '800')
    await clickEnabled(harness, adminMerchants.wrapper, '[data-testid="approve-app-btn"]', 'approve appA')
    await harness.waitUntil(
      () =>
        auditor.findLastResponse<{ applicationNo: string; status: string; approvedMerchantId?: string }>(
          'admin',
          'POST',
          `/api/v1/mall/admin/merchants/applications/${appA.applicationNo}/review`,
        )?.status === 'APPROVED',
      'appA approved',
    )
    const merchantIdA = auditor.findLastResponse<{ approvedMerchantId: string }>(
      'admin',
      'POST',
      `/api/v1/mall/admin/merchants/applications/${appA.applicationNo}/review`,
    )!.approvedMerchantId

    await harness.waitUntil(
      () => adminMerchants.wrapper.find(`[data-testid="inspect-app-${appB.applicationNo}"]`).exists(),
      'appB in admin queue after refresh',
    )
    await adminMerchants.wrapper.get(`[data-testid="inspect-app-${appB.applicationNo}"]`).trigger('click')
    await harness.waitUntil(
      () => adminMerchants.wrapper.find('[data-testid="approve-commission-input"] input').exists(),
      'appB drawer',
    )
    await setBpsInput(adminMerchants.wrapper, 'approve-commission-input', '500')
    await clickEnabled(harness, adminMerchants.wrapper, '[data-testid="approve-app-btn"]', 'approve appB')
    await harness.waitUntil(
      () =>
        auditor.findLastResponse<{ applicationNo: string; status: string; approvedMerchantId?: string }>(
          'admin',
          'POST',
          `/api/v1/mall/admin/merchants/applications/${appB.applicationNo}/review`,
        )?.status === 'APPROVED',
      'appB approved',
    )
    const merchantIdB = auditor.findLastResponse<{ approvedMerchantId: string }>(
      'admin',
      'POST',
      `/api/v1/mall/admin/merchants/applications/${appB.applicationNo}/review`,
    )!.approvedMerchantId

    // Admin creates Category 1 & Category 2
    await adminMerchants.navigate('/catalog/categories')
    await harness.waitUntil(() => adminMerchants.wrapper.find('[data-testid="create-category-btn"]').exists(), 'cat btn')

    await adminMerchants.wrapper.get('[data-testid="create-category-btn"]').trigger('click')
    await harness.waitUntil(() => adminMerchants.wrapper.find('[data-testid="category-code-input"]').exists(), 'cat1 modal')
    await adminMerchants.wrapper.get('[data-testid="category-code-input"]').setValue('B2B_CAT1')
    await adminMerchants.wrapper.get('[data-testid="category-name-input"]').setValue('高佣数码类目')
    await adminMerchants.wrapper.get('[data-testid="category-create-submit"]').trigger('click')
    await harness.waitUntil(() => adminMerchants.wrapper.text().includes('高佣数码类目'), 'cat1 created')
    const cat1Id = auditor.findLastResponse<{ id: string }>('admin', 'POST', '/api/v1/mall/admin/categories')!.id

    await adminMerchants.wrapper.get('[data-testid="create-category-btn"]').trigger('click')
    await harness.waitUntil(() => adminMerchants.wrapper.find('[data-testid="category-code-input"]').exists(), 'cat2 modal')
    await adminMerchants.wrapper.get('[data-testid="category-code-input"]').setValue('B2B_CAT2')
    await adminMerchants.wrapper.get('[data-testid="category-name-input"]').setValue('标准家居类目')
    await adminMerchants.wrapper.get('[data-testid="category-create-submit"]').trigger('click')
    await harness.waitUntil(() => adminMerchants.wrapper.text().includes('标准家居类目'), 'cat2 created')
    const cat2Id = auditor.findLastResponse<{ id: string }>('admin', 'POST', '/api/v1/mall/admin/categories')!.id

    // Admin creates default FREE shipping templates for Merchant A & Merchant B
    await adminMerchants.navigate('/fulfillment/shipping-templates')
    await harness.waitUntil(() => adminMerchants.wrapper.find('[data-testid="create-shipping-btn"]').exists(), 'ship btn')

    async function createFreeTemplateFor(merchantId: string, code: string, name: string): Promise<string> {
      await adminMerchants.wrapper.get('[data-testid="create-shipping-btn"]').trigger('click')
      await harness.waitUntil(() => adminMerchants.wrapper.find('[data-testid="shipping-code-input"]').exists(), 'ship drawer')
      await adminMerchants.wrapper.get('[data-testid="shipping-code-input"]').setValue(code)
      await adminMerchants.wrapper.get('[data-testid="shipping-name-input"]').setValue(name)
      const chargeSel = adminMerchants.wrapper
        .findAll('select')
        .find((s) => s.findAll('option').some((o) => o.element.value === 'FREE'))!
      await chargeSel.setValue('FREE')
      await setMoneyInput(adminMerchants.wrapper, 'shipping-threshold-input', '0')
      const mIdInput = adminMerchants.wrapper.find('input[placeholder="可选"]')
      await mIdInput.setValue(merchantId)
      await adminMerchants.wrapper.get('[data-testid="shipping-save-submit"]').trigger('click')
      await harness.waitUntil(() => adminMerchants.wrapper.text().includes(name), `shipping template ${code}`)
      return auditor.findLastResponse<{ template: { id: string } }>(
        'admin',
        'POST',
        '/api/v1/mall/admin/shipping-templates',
      )!.template.id
    }

    const shipTplA = await createFreeTemplateFor(merchantIdA, 'SHIP_MCH_A', '阿尔法包邮模板')
    const shipTplB = await createFreeTemplateFor(merchantIdB, 'SHIP_MCH_B', '贝塔包邮模板')

    // Admin configures Merchant A + Category 1 = 1200 bps override
    await adminMerchants.navigate('/b2b2c/commissions')
    await harness.waitUntil(
      () => adminMerchants.wrapper.find(`[data-testid="commission-merchant-select"] option[value="${merchantIdA}"]`).exists(),
      'merchantA in commission select',
    )
    await adminMerchants.wrapper.get('[data-testid="commission-merchant-select"]').setValue(merchantIdA)
    await adminMerchants.wrapper.get('[data-testid="add-commission-btn"]').trigger('click')
    await harness.waitUntil(() => adminMerchants.wrapper.find('[data-testid="commission-category-select"]').exists(), 'comm modal')
    await adminMerchants.wrapper.get('[data-testid="commission-category-select"]').setValue(cat1Id)
    await setBpsInput(adminMerchants.wrapper, 'commission-bps-input', '1200')
    await adminMerchants.wrapper.get('[data-testid="commission-save-submit"]').trigger('click')
    await harness.waitUntil(
      () => adminMerchants.wrapper.find(`[data-testid="commission-row-${cat1Id}"]`).exists(),
      '1200 bps commission row',
    )
    expect(adminMerchants.wrapper.get(`[data-testid="commission-row-${cat1Id}"]`).text()).toContain('1200 bps')

    // =========================================================================
    // Step 3: Merchant A OWNER creates OPERATOR & FINANCE; OPERATOR & Merchant B submit products -> Admin approves
    // =========================================================================
    const merchant = await harness.mountMerchant('/login')
    await loginMerchantUi(merchant, 'alpha_owner', 'AlphaPass123!')
    await merchant.navigate('/operators')
    await harness.waitUntil(() => merchant.wrapper.find('[data-testid="open-create-operator-btn"]').exists(), 'operators page')

    async function createSubOperator(username: string, password: string, displayName: string, role: 'OPERATOR' | 'FINANCE') {
      await merchant.wrapper.get('[data-testid="open-create-operator-btn"]').trigger('click')
      await harness.waitUntil(() => merchant.wrapper.find('[data-testid="create-op-username"]').exists(), 'create op modal')
      await merchant.wrapper.get('[data-testid="create-op-username"]').setValue(username)
      await merchant.wrapper.get('[data-testid="create-op-password"]').setValue(password)
      await merchant.wrapper.get('[data-testid="create-op-display-name"]').setValue(displayName)
      await merchant.wrapper.get('[data-testid="create-op-role"]').setValue(role)
      await merchant.wrapper.get('[data-testid="create-op-submit"]').trigger('click')
      await harness.waitUntil(() => merchant.wrapper.find(`[data-testid="operator-row-${username}"]`).exists(), `op ${username}`)
    }

    await createSubOperator('alpha_op', 'OpPass123!', '阿尔法运营', 'OPERATOR')
    await createSubOperator('alpha_fin', 'FinPass123!', '阿尔法财务', 'FINANCE')

    // Switch to Merchant A OPERATOR -> submit mixed-category products (Cat 1: 10000 cents, Cat 2: 20000 cents)
    await logoutMerchantUi(merchant)
    await loginMerchantUi(merchant, 'alpha_op', 'OpPass123!')

    // Assert OPERATOR cannot access /operators or /settlements or /withdrawals
    auditor.setTag('merchant:operator-probe')
    await merchant.navigate('/operators')
    await harness.waitUntil(() => merchant.router.currentRoute.value.name === 'role-forbidden', 'op blocked /operators')
    await merchant.navigate('/settlements')
    await harness.waitUntil(() => merchant.router.currentRoute.value.name === 'role-forbidden', 'op blocked /settlements')
    expect(
      auditor.countCalls(
        'merchant',
        /^\/api\/v1\/mall\/merchant\/(operators|settlements|withdrawals)/,
        'merchant:operator-probe',
      ),
    ).toBe(0)
    auditor.setTag('default')

    await merchant.navigate('/products')
    await createMerchantProductUi(harness, merchant, {
      spuCode: 'SPU-A-CAT1',
      categoryId: cat1Id,
      title: '阿尔法高佣耳机 (Cat1)',
      skuCode: 'SKU-A-CAT1',
      skuName: '标准版',
      priceYuan: '100.00',
      stock: '10',
      shippingTemplateId: shipTplA,
    })
    await createMerchantProductUi(harness, merchant, {
      spuCode: 'SPU-A-CAT2',
      categoryId: cat2Id,
      title: '阿尔法智能台灯 (Cat2)',
      skuCode: 'SKU-A-CAT2',
      skuName: '护眼版',
      priceYuan: '200.00',
      stock: '10',
      shippingTemplateId: shipTplA,
    })

    // Switch to Merchant B OWNER -> submit Cat 2 product (15000 cents)
    await logoutMerchantUi(merchant)
    await loginMerchantUi(merchant, 'beta_owner', 'BetaPass123!')
    await merchant.navigate('/products')
    await createMerchantProductUi(harness, merchant, {
      spuCode: 'SPU-B-CAT2',
      categoryId: cat2Id,
      title: '贝塔香薰加湿器 (Cat2)',
      skuCode: 'SKU-B-CAT2',
      skuName: '经典白',
      priceYuan: '150.00',
      stock: '10',
      shippingTemplateId: shipTplB,
    })

    // Admin approves all 3 PENDING SPUs with autoOnSale=true
    const adminProducts = await harness.mountAdmin('/catalog/products')
    await harness.waitUntil(() => adminProducts.wrapper.text().includes('SPU-A-CAT1'), 'pending SPUs loaded')
    for (const code of ['SPU-A-CAT1', 'SPU-A-CAT2', 'SPU-B-CAT2']) {
      await harness.waitUntil(
        () => adminProducts.wrapper.find('[data-testid^="audit-spu-"]').exists(),
        `audit button for ${code}`,
      )
      const auditBtn = adminProducts.wrapper.find('[data-testid^="audit-spu-"]')
      await auditBtn.trigger('click')
      await harness.waitUntil(
        () => adminProducts.wrapper.find('[data-testid="audit-submit-btn"]').exists(),
        `audit modal for ${code}`,
      )
      await adminProducts.wrapper.get('[data-testid="audit-submit-btn"]').trigger('click')
      await harness.waitUntil(
        () => !adminProducts.wrapper.find('[data-testid="audit-submit-btn"]').exists(),
        `audit modal closed for ${code}`,
      )
    }
    await harness.waitUntil(
      () => adminProducts.wrapper.findAll('[data-testid^="audit-spu-"]').length === 0,
      'all 3 SPUs approved & ON_SALE',
    )

    // =========================================================================
    // Step 4: Storefront cross-merchant cart (2 groups), split checkout (¥450.00) & single pay
    // =========================================================================
    const storefront = await harness.mountStorefront('/register')
    await harness.waitUntil(() => storefront.wrapper.find('[data-testid="reg-mobile"]').exists(), 'buyer register')
    await storefront.wrapper.get('[data-testid="reg-mobile"]').setValue('13900002002')
    await storefront.wrapper.get('[data-testid="reg-nickname"]').setValue('PathB跨店买家')
    await storefront.wrapper.get('[data-testid="reg-password"]').setValue('BuyerPass123!')
    await storefront.wrapper.get('[data-testid="reg-confirm"]').setValue('BuyerPass123!')
    await storefront.wrapper.get('[data-testid="reg-submit"]').trigger('click')
    await harness.waitUntil(() => storefront.router.currentRoute.value.name === 'home', 'storefront home')

    await harness.waitUntil(
      () => storefront.wrapper.findAll('[data-testid^="product-card-"]').length >= 3,
      '3 SPUs on storefront home',
    )
    const spuIds = storefront.wrapper
      .findAll('[data-testid^="product-card-"]')
      .map((el) => el.attributes('data-testid')!.replace('product-card-', ''))

    for (let i = 0; i < spuIds.length; i += 1) {
      const id = spuIds[i]!
      await storefront.navigate(`/products/${id}`)
      await harness.waitUntil(() => storefront.wrapper.find('[data-testid="add-to-cart-btn"]').exists(), `spu ${id} detail`)
      await storefront.wrapper.get('[data-testid="add-to-cart-btn"]').trigger('click')
      await harness.waitUntil(
        () => storefront.wrapper.find('[data-testid="cart-badge"]').text() === String(i + 1),
        `cart badge ${i + 1}`,
      )
    }

    await storefront.navigate('/cart')
    await harness.waitUntil(
      () => storefront.wrapper.findAll('[data-testid="cart-merchant-group"]').length === 2,
      '2 merchant groups in cart',
    )
    expect(storefront.wrapper.get('[data-testid="cart-selected-total"]').text()).toBe('¥450.00')
    expect(storefront.wrapper.find('[data-testid="cart-split-hint"]').exists()).toBe(true)
    await storefront.wrapper.get('[data-testid="cart-checkout-btn"]').trigger('click')
    await harness.waitUntil(() => storefront.router.currentRoute.value.name === 'checkout', 'checkout route')

    await harness.waitUntil(
      () => storefront.wrapper.find('[data-testid="cross-merchant-split-notice"]').exists(),
      'cross-merchant split notice',
    )
    expect(storefront.wrapper.findAll('[data-testid="preview-group-card"]')).toHaveLength(2)
    expect(storefront.wrapper.get('[data-testid="checkout-pay-amount"]').text()).toBe('¥450.00')
    await storefront.wrapper.get('[data-testid="place-order-btn"]').trigger('click')
    await harness.waitUntil(() => storefront.router.currentRoute.value.name === 'pay', 'pay route')

    const placedResp = auditor.findLastResponse<{
      payOrder: { payOrderNo: string; payAmountCents: number }
      orders: Array<{
        order: { orderNo: string; merchantId: string; payableAmountCents: number }
        items: Array<{ id: string; skuId: string; quantity: number }>
      }>
    }>('storefront', 'POST', '/api/v1/mall/orders')!
    expect(placedResp.payOrder.payAmountCents).toBe(45_000)
    expect(placedResp.orders).toHaveLength(2)
    const subOrderA = placedResp.orders.find((o) => o.order.merchantId === merchantIdA)!
    const subOrderB = placedResp.orders.find((o) => o.order.merchantId === merchantIdB)!
    expect(subOrderA.items).toHaveLength(2)
    expect(subOrderB.items).toHaveLength(1)

    await harness.waitUntil(() => storefront.wrapper.find('[data-testid="pay-total-amount"]').exists(), 'pay total')
    expect(storefront.wrapper.get('[data-testid="pay-total-amount"]').text()).toBe('¥450.00')
    await storefront.wrapper.get('[data-testid="mock-pay-secret-input"]').setValue(env.mockPaySecret)
    await storefront.wrapper.get('[data-testid="mock-pay-callback-btn"]').trigger('click')
    await harness.waitUntil(() => storefront.wrapper.find('[data-testid="pay-success-banner"]').exists(), 'pay success')

    await storefront.wrapper.get('[data-testid="go-orders-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        storefront.wrapper.find(`[data-testid="order-status-${subOrderA.order.orderNo}"]`).exists() &&
        storefront.wrapper.find(`[data-testid="order-status-${subOrderB.order.orderNo}"]`).exists(),
      'both sub-orders visible in /orders',
    )
    expect(storefront.wrapper.get(`[data-testid="order-status-${subOrderA.order.orderNo}"]`).text()).toContain(
      '已支付',
    )
    expect(storefront.wrapper.get(`[data-testid="order-status-${subOrderB.order.orderNo}"]`).text()).toContain(
      '已支付',
    )

    // =========================================================================
    // Step 5: Merchant A OPERATOR ships sub-order A -> Buyer confirms receipt (COMPLETED)
    // =========================================================================
    const merchantOp = await harness.mountMerchant('/')
    await logoutMerchantUi(merchantOp)
    await loginMerchantUi(merchantOp, 'alpha_op', 'OpPass123!')
    await merchantOp.navigate('/orders')
    await harness.waitUntil(
      () => merchantOp.wrapper.find(`[data-testid="ship-order-${subOrderA.order.orderNo}"]`).exists(),
      'ship btn for subOrderA',
    )
    await merchantOp.wrapper.get(`[data-testid="ship-order-${subOrderA.order.orderNo}"]`).trigger('click')
    await harness.waitUntil(() => merchantOp.wrapper.find('[data-testid="ship-tracking-no"]').exists(), 'ship modal')
    await merchantOp.wrapper.get('[data-testid="ship-tracking-no"]').setValue('SF-B2B-A001')
    await merchantOp.wrapper.get('[data-testid="ship-item-id-0"]').setValue(subOrderA.items[0]!.id)
    await merchantOp.wrapper.get('[data-testid="ship-item-qty-0"]').setValue('1')
    const addShipLineBtn = merchantOp.wrapper.findAll('button').find((b) => b.text().includes('添加明细行'))!
    await addShipLineBtn.trigger('click')
    await harness.waitUntil(() => merchantOp.wrapper.find('[data-testid="ship-item-id-1"]').exists(), 'second ship line')
    await merchantOp.wrapper.get('[data-testid="ship-item-id-1"]').setValue(subOrderA.items[1]!.id)
    await merchantOp.wrapper.get('[data-testid="ship-item-qty-1"]').setValue('1')
    await merchantOp.wrapper.get('[data-testid="ship-submit-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        merchantOp.wrapper
          .find(`[data-testid="order-status-${subOrderA.order.orderNo}"]`)
          .text()
          .includes('已发货'),
      'subOrderA SHIPPED',
    )

    const storefrontOrderA = await harness.mountStorefront(`/orders/${subOrderA.order.orderNo}`)
    await harness.waitUntil(
      () => storefrontOrderA.wrapper.find('[data-testid="confirm-receipt-btn"]').exists(),
      'confirm receipt btn on subOrderA',
    )
    expect(storefrontOrderA.wrapper.get('[data-testid="shipment-tracking-no"]').text()).toContain('SF-B2B-A001')
    await storefrontOrderA.wrapper.get('[data-testid="confirm-receipt-btn"]').trigger('click')
    await harness.waitUntil(
      () => storefrontOrderA.wrapper.find('[data-testid="confirm-dialog-submit"]').exists(),
      'confirm receipt dialog',
    )
    await storefrontOrderA.wrapper.get('[data-testid="confirm-dialog-submit"]').trigger('click')
    await harness.waitUntil(
      () => storefrontOrderA.wrapper.find('[data-testid="detail-order-status"]').text().includes('已完成'),
      'subOrderA COMPLETED',
    )

    // =========================================================================
    // Step 6: Admin batch settlement (27200 cents) -> FINANCE role check, confirm & bind withdrawal
    // =========================================================================
    const adminSettle = await harness.mountAdmin('/b2b2c/settlements')
    await harness.waitUntil(
      () => adminSettle.wrapper.find('[data-testid="tab-settlement-jobs"]').exists(),
      'settlement jobs tab',
    )
    await adminSettle.wrapper.get('[data-testid="tab-settlement-jobs"]').trigger('click')
    await harness.waitUntil(
      () => adminSettle.wrapper.find('[data-testid="run-batch-settlement-btn"]').exists(),
      'run batch settlement btn',
    )
    await adminSettle.wrapper.get('[data-testid="run-batch-settlement-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.findLastResponse<{ generatedCount: number; skippedEmptyCount: number }>(
          'admin',
          'POST',
          '/api/v1/mall/admin/settlements/jobs/run',
        ) !== undefined,
      'batch settlement job completed',
    )
    const jobRun = auditor.findLastResponse<{
      totalMerchants: number
      generatedCount: number
      skippedEmptyCount: number
    }>('admin', 'POST', '/api/v1/mall/admin/settlements/jobs/run')!
    expect(jobRun.generatedCount).toBe(1)
    expect(jobRun.skippedEmptyCount).toBe(1)

    await adminSettle.wrapper.get('[data-testid="tab-settlements"]').trigger('click')
    await harness.waitUntil(() => adminSettle.wrapper.text().includes('272.00'), 'settlement ¥272.00 visible')
    const settleList = auditor.findLastResponse<{
      items: Array<{
        settlement: {
          settlementNo: string
          merchantId: string
          commissionCents: number
          netSettlementCents: number
        }
      }>
    }>('admin', 'GET', '/api/v1/mall/admin/settlements')!
    const settleA = settleList.items.find((s) => s.settlement.merchantId === merchantIdA)!
    expect(settleA.settlement.commissionCents).toBe(2800)
    expect(settleA.settlement.netSettlementCents).toBe(27_200)
    const settlementNoA = settleA.settlement.settlementNo

    // Switch merchant session from alpha_op -> alpha_fin (FINANCE)
    const merchantFin = await harness.mountMerchant('/')
    await logoutMerchantUi(merchantFin)
    await loginMerchantUi(merchantFin, 'alpha_fin', 'FinPass123!')

    // FINANCE role guard checks (zero unauthorized API calls)
    auditor.setTag('merchant:finance-probe')
    for (const forbiddenPath of ['/operators', '/products', '/orders']) {
      await merchantFin.navigate(forbiddenPath)
      await harness.waitUntil(
        () => merchantFin.router.currentRoute.value.name === 'role-forbidden',
        `FINANCE blocked on ${forbiddenPath}`,
      )
    }
    expect(
      auditor.countCalls(
        'merchant',
        /^\/api\/v1\/mall\/merchant\/(operators|spus|orders)/,
        'merchant:finance-probe',
      ),
    ).toBe(0)
    auditor.setTag('default')

    await merchantFin.navigate('/settlements')
    await harness.waitUntil(
      () => merchantFin.wrapper.find(`[data-testid="confirm-settlement-${settlementNoA}"]`).exists(),
      'confirm settlement btn',
    )
    await merchantFin.wrapper.get(`[data-testid="confirm-settlement-${settlementNoA}"]`).trigger('click')
    await harness.waitUntil(
      () => merchantFin.wrapper.find('[data-testid="confirm-dialog-submit"]').exists(),
      'confirm settlement dialog',
    )
    await merchantFin.wrapper.get('[data-testid="confirm-dialog-submit"]').trigger('click')
    await harness.waitUntil(
      () =>
        merchantFin.wrapper
          .find(`[data-testid="settlement-status-${settlementNoA}"]`)
          .text()
          .includes('已确认'),
      'settlement CONFIRMED',
    )

    await merchantFin.navigate('/withdrawals')
    await harness.waitUntil(
      () => merchantFin.wrapper.find('[data-testid="wd-available-balance"]').text() === '¥272.00',
      'available ¥272.00 before withdrawal',
    )
    expect(merchantFin.wrapper.get('[data-testid="wd-frozen-balance"]').text()).toBe('¥0.00')

    await merchantFin.wrapper.get('[data-testid="open-apply-withdrawal-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        merchantFin.wrapper
          .find(`[data-testid="wd-settlement-select"] option[value="${settlementNoA}"]`)
          .exists(),
      'settlement option in withdrawal select',
    )
    await merchantFin.wrapper.get('[data-testid="wd-settlement-select"]').setValue(settlementNoA)
    await merchantFin.wrapper.get('[data-testid="wd-submit-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        merchantFin.wrapper.find('[data-testid="wd-available-balance"]').text() === '¥0.00' &&
        merchantFin.wrapper.find('[data-testid="wd-frozen-balance"]').text() === '¥272.00',
      'balances updated after withdrawal apply (avail 0, frozen 272)',
    )
    const withdrawalApplied = auditor.findLastResponse<{
      withdrawal: { withdrawalNo: string; amountCents: number; status: string }
    }>('merchant', 'POST', '/api/v1/mall/merchant/withdrawals')!
    expect(withdrawalApplied.withdrawal.amountCents).toBe(27_200)
    const withdrawalNoA = withdrawalApplied.withdrawal.withdrawalNo

    // =========================================================================
    // Step 7: Admin approve-payout -> Merchant balance zeroed -> Reconcile balanced
    // =========================================================================
    const adminWd = await harness.mountAdmin('/b2b2c/withdrawals')
    await harness.waitUntil(
      () => adminWd.wrapper.find(`[data-testid="inspect-withdrawal-${withdrawalNoA}"]`).exists(),
      'withdrawal row in admin',
    )
    await adminWd.wrapper.get(`[data-testid="inspect-withdrawal-${withdrawalNoA}"]`).trigger('click')
    await harness.waitUntil(
      () => adminWd.wrapper.find('[data-testid="withdrawal-approve-btn"]').exists(),
      'withdrawal approve btn',
    )
    const drawerText = adminWd.wrapper.text()
    expect(drawerText).not.toContain(bankA)
    expect(drawerText).not.toContain('v1:')
    expect(drawerText).toContain(bankA.slice(-4))
    expect(drawerText).toContain('APPLY')
    expect(drawerText).toContain('PENDING_APPROVAL')

    await adminWd.wrapper.get('[data-testid="withdrawal-approve-btn"]').trigger('click')
    await harness.waitUntil(
      () => adminWd.wrapper.find('[data-testid="confirm-dialog-submit"]').exists(),
      'payout confirm dialog',
    )
    await adminWd.wrapper.get('[data-testid="confirm-dialog-submit"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.findLastResponse<{ withdrawal: { status: string } }>(
          'admin',
          'POST',
          `/api/v1/mall/admin/withdrawals/${withdrawalNoA}/approve-payout`,
        )?.withdrawal.status === 'PAID',
      'withdrawal PAID',
    )

    // Merchant FINANCE refreshes /withdrawals and confirms total=0, available=0, frozen=0
    const merchantFinRefresh = await harness.mountMerchant('/withdrawals')
    await harness.waitUntil(
      () => merchantFinRefresh.wrapper.find(`[data-testid="withdrawal-status-${withdrawalNoA}"]`).exists(),
      'merchant withdrawal row',
    )
    expect(
      merchantFinRefresh.wrapper.get(`[data-testid="withdrawal-status-${withdrawalNoA}"]`).text(),
    ).toContain('已打款')
    expect(merchantFinRefresh.wrapper.get('[data-testid="wd-available-balance"]').text()).toBe('¥0.00')
    expect(merchantFinRefresh.wrapper.get('[data-testid="wd-frozen-balance"]').text()).toBe('¥0.00')
    expect(merchantFinRefresh.wrapper.get('[data-testid="wd-total-balance"]').text()).toBe('¥0.00')

    // Admin double-entry ledger reconciliation
    const adminReconcile = await harness.mountAdmin('/ops/reconcile')
    await harness.waitUntil(
      () => adminReconcile.wrapper.find('[data-testid="trigger-reconcile-btn"]').exists(),
      'reconcile btn',
    )
    await adminReconcile.wrapper.get('[data-testid="trigger-reconcile-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.findLastResponse<{ balanced: boolean; discrepancyCount: number }>(
          'admin',
          'POST',
          '/api/v1/mall/admin/ops/reconcile-now',
        ) !== undefined,
      'reconcile response',
    )
    const recResult = auditor.findLastResponse<{ balanced: boolean; discrepancyCount: number }>(
      'admin',
      'POST',
      '/api/v1/mall/admin/ops/reconcile-now',
    )!
    expect(recResult.balanced).toBe(true)
    expect(recResult.discrepancyCount).toBe(0)
    await harness.waitUntil(() => adminReconcile.wrapper.text().includes('账目平衡'), 'reconcile table balanced')

    // =========================================================================
    // Step 8: Same-origin merchant freeze -> instant 401 eviction preserving admin & member tokens
    // =========================================================================
    expect(harness.listStorageKeys('lm_admin_').length).toBeGreaterThan(0)
    expect(harness.listStorageKeys('lm_merchant_').length).toBeGreaterThan(0)
    expect(harness.listStorageKeys('lm_member_').length).toBeGreaterThan(0)
    const adminTokenBefore = harness.storage.getItem('lm_admin_access_token')
    const memberTokenBefore = harness.storage.getItem('lm_member_access_token')

    await adminReconcile.navigate('/b2b2c/merchants')
    await harness.waitUntil(() => adminReconcile.wrapper.find('[data-testid="tab-merchants"]').exists(), 'merchants tab')
    await adminReconcile.wrapper.get('[data-testid="tab-merchants"]').trigger('click')
    await harness.waitUntil(
      () => adminReconcile.wrapper.find(`[data-testid="manage-merchant-${merchantIdA}"]`).exists(),
      'manage merchantA btn',
    )
    await adminReconcile.wrapper.get(`[data-testid="manage-merchant-${merchantIdA}"]`).trigger('click')
    await harness.waitUntil(
      () => adminReconcile.wrapper.find('[data-testid="freeze-merchant-btn"]').exists(),
      'freeze merchant btn',
    )
    await adminReconcile.wrapper.get('[data-testid="freeze-merchant-btn"]').trigger('click')
    await harness.waitUntil(
      () => adminReconcile.wrapper.find('[data-testid="confirm-dialog-submit"]').exists(),
      'freeze confirm dialog',
    )
    await adminReconcile.wrapper.get('[data-testid="confirm-dialog-submit"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.findLastResponse<{ status: string }>(
          'admin',
          'POST',
          `/api/v1/mall/admin/merchants/${merchantIdA}/status`,
        )?.status === 'FROZEN',
      'merchantA FROZEN',
    )

    // Merchant FINANCE refreshes -> triggers 401 -> clears ONLY lm_merchant_* & redirects to /login
    const merchantKicked = await harness.mountMerchant('/withdrawals')
    await harness.waitUntil(
      () => merchantKicked.router.currentRoute.value.name === 'login',
      'frozen merchant kicked back to /login',
    )
    expect(auditor.findLastStatus('merchant', 'GET', '/api/v1/mall/merchant/me')).toBe(401)
    expect(harness.listStorageKeys('lm_merchant_')).toHaveLength(0)
    expect(harness.storage.getItem('lm_admin_access_token')).toBe(adminTokenBefore)
    expect(harness.storage.getItem('lm_member_access_token')).toBe(memberTokenBefore)

    // Final hard assertions for Path B isolation
    expect(auditor.countCalls('admin', /^\/api\/v1\/mall\/admin\/b2c\//)).toBe(0)
    expect(auditor.countCalls('storefront', /^\/api\/v1\/mall\/b2c\//)).toBe(0)
  })
})
