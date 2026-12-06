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
  if (opts.categoryId) {
    await harness.waitUntil(() => {
      const el = ctx.wrapper.find('[data-testid="create-spu-category"]')
      if (!el.exists()) return false
      if (el.element.tagName !== 'SELECT') return true
      return el.find(`option[value="${opts.categoryId}"]`).exists()
    }, `category option ${opts.categoryId}`)
  }
  if (opts.shippingTemplateId) {
    await harness.waitUntil(() => {
      const el = ctx.wrapper.find('#spu-ship-tpl')
      if (!el.exists()) return false
      if (el.element.tagName !== 'SELECT') return true
      return el.find(`option[value="${opts.shippingTemplateId}"]`).exists()
    }, `shipping template option ${opts.shippingTemplateId}`)
  }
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

  it('executes full B2B2C journey: onboarding, 3-tier commission, split checkout, 27200 settlement, payout to zero, v0.4.0 clawback advance/auto-offset, reconcile & freeze eviction', async () => {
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
    await harness.waitUntil(
      () =>
        merchantOp.wrapper.find('[data-testid="ship-tracking-no"]').exists() &&
        merchantOp.wrapper.find('[data-testid="ship-item-check-0"]').exists() &&
        merchantOp.wrapper.find('[data-testid="ship-item-check-1"]').exists(),
      'ship modal with loaded order items',
    )
    await merchantOp.wrapper.get('[data-testid="ship-tracking-no"]').setValue('SF-B2B-A001')
    await merchantOp.wrapper.get('[data-testid="ship-item-qty-0"]').setValue('1')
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
    // Step 8 (v0.4.0 #1): Merchant B ships subOrderB (15000 -> 14250 net) -> Withdraw 10000 -> Available 4250
    // =========================================================================
    const merchantBeta = await harness.mountMerchant('/')
    await logoutMerchantUi(merchantBeta)
    await loginMerchantUi(merchantBeta, 'beta_owner', 'BetaPass123!')
    await merchantBeta.navigate('/orders')
    await harness.waitUntil(
      () => merchantBeta.wrapper.find(`[data-testid="ship-order-${subOrderB.order.orderNo}"]`).exists(),
      'ship btn for subOrderB',
    )
    await merchantBeta.wrapper.get(`[data-testid="ship-order-${subOrderB.order.orderNo}"]`).trigger('click')
    await harness.waitUntil(
      () =>
        merchantBeta.wrapper.find('[data-testid="ship-tracking-no"]').exists() &&
        merchantBeta.wrapper.find('[data-testid="ship-item-check-0"]').exists(),
      'ship modal for subOrderB',
    )
    await merchantBeta.wrapper.get('[data-testid="ship-tracking-no"]').setValue('SF-B2B-B001')
    await merchantBeta.wrapper.get('[data-testid="ship-item-qty-0"]').setValue('1')
    await merchantBeta.wrapper.get('[data-testid="ship-submit-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        merchantBeta.wrapper
          .find(`[data-testid="order-status-${subOrderB.order.orderNo}"]`)
          .text()
          .includes('已发货'),
      'subOrderB SHIPPED',
    )

    const sfOrderB1 = await harness.mountStorefront(`/orders/${subOrderB.order.orderNo}`)
    await harness.waitUntil(
      () => sfOrderB1.wrapper.find('[data-testid="confirm-receipt-btn"]').exists(),
      'confirm receipt btn on subOrderB',
    )
    expect(sfOrderB1.wrapper.get('[data-testid="shipment-tracking-no"]').text()).toContain('SF-B2B-B001')
    await sfOrderB1.wrapper.get('[data-testid="confirm-receipt-btn"]').trigger('click')
    await harness.waitUntil(
      () => sfOrderB1.wrapper.find('[data-testid="confirm-dialog-submit"]').exists(),
      'confirm receipt dialog for subOrderB',
    )
    await sfOrderB1.wrapper.get('[data-testid="confirm-dialog-submit"]').trigger('click')
    await harness.waitUntil(
      () => sfOrderB1.wrapper.find('[data-testid="detail-order-status"]').text().includes('已完成'),
      'subOrderB COMPLETED',
    )

    const merchantBetaWd1 = await harness.mountMerchant('/withdrawals')
    await harness.waitUntil(
      () => merchantBetaWd1.wrapper.find('[data-testid="wd-available-balance"]').text() === '¥142.50',
      'merchant B available ¥142.50 after settlement',
    )
    expect(merchantBetaWd1.wrapper.get('[data-testid="wd-frozen-balance"]').text()).toBe('¥0.00')
    expect(merchantBetaWd1.wrapper.get('[data-testid="wd-debt-balance"]').text()).toBe('¥0.00')

    const wdApplyCallsBeforeB1 = auditor.countCalls('merchant', '/api/v1/mall/merchant/withdrawals')
    await merchantBetaWd1.wrapper.get('[data-testid="open-apply-withdrawal-btn"]').trigger('click')
    await harness.waitUntil(
      () => merchantBetaWd1.wrapper.find('[data-testid="wd-amount-input"] input').exists(),
      'withdrawal amount input for merchant B',
    )
    await setMoneyInput(merchantBetaWd1.wrapper, 'wd-amount-input', '100.00')
    await merchantBetaWd1.wrapper.get('[data-testid="wd-submit-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.countCalls('merchant', '/api/v1/mall/merchant/withdrawals') > wdApplyCallsBeforeB1 &&
        merchantBetaWd1.wrapper.find('[data-testid="wd-available-balance"]').text() === '¥42.50' &&
        merchantBetaWd1.wrapper.find('[data-testid="wd-frozen-balance"]').text() === '¥100.00',
      'merchant B ¥100.00 withdrawal applied (avail ¥42.50, frozen ¥100.00)',
    )
    const wdAppliedB1 = auditor.findLastResponse<{
      withdrawal: { withdrawalNo: string; amountCents: number; status: string }
    }>('merchant', 'POST', '/api/v1/mall/merchant/withdrawals')!
    expect(wdAppliedB1.withdrawal.amountCents).toBe(10_000)
    const withdrawalNoB1 = wdAppliedB1.withdrawal.withdrawalNo

    const adminWdB1 = await harness.mountAdmin('/b2b2c/withdrawals')
    await harness.waitUntil(
      () => adminWdB1.wrapper.find(`[data-testid="inspect-withdrawal-${withdrawalNoB1}"]`).exists(),
      'withdrawal B1 row in admin',
    )
    await adminWdB1.wrapper.get(`[data-testid="inspect-withdrawal-${withdrawalNoB1}"]`).trigger('click')
    await harness.waitUntil(
      () => adminWdB1.wrapper.find('[data-testid="withdrawal-approve-btn"]').exists(),
      'withdrawal B1 approve btn',
    )
    await adminWdB1.wrapper.get('[data-testid="withdrawal-approve-btn"]').trigger('click')
    await harness.waitUntil(
      () => adminWdB1.wrapper.find('[data-testid="confirm-dialog-submit"]').exists(),
      'payout B1 confirm dialog',
    )
    await adminWdB1.wrapper.get('[data-testid="confirm-dialog-submit"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.findLastResponse<{ withdrawal: { status: string } }>(
          'admin',
          'POST',
          `/api/v1/mall/admin/withdrawals/${withdrawalNoB1}/approve-payout`,
        )?.withdrawal.status === 'PAID',
      'withdrawal B1 PAID',
    )

    const merchantBetaWdRefresh1 = await harness.mountMerchant('/withdrawals')
    await harness.waitUntil(
      () =>
        merchantBetaWdRefresh1.wrapper.find(`[data-testid="withdrawal-status-${withdrawalNoB1}"]`).exists() &&
        merchantBetaWdRefresh1.wrapper
          .get(`[data-testid="withdrawal-status-${withdrawalNoB1}"]`)
          .text()
          .includes('已打款'),
      'withdrawal B1 PAID in merchant B UI',
    )
    expect(merchantBetaWdRefresh1.wrapper.get('[data-testid="wd-available-balance"]').text()).toBe('¥42.50')
    expect(merchantBetaWdRefresh1.wrapper.get('[data-testid="wd-frozen-balance"]').text()).toBe('¥0.00')
    expect(merchantBetaWdRefresh1.wrapper.get('[data-testid="wd-debt-balance"]').text()).toBe('¥0.00')

    // =========================================================================
    // Step 9 (v0.4.0 #2): Buyer full refund apply (15000) -> Merchant B approve blocked 409 MALL_INSUFFICIENT_BALANCE
    // =========================================================================
    const sfOrderBAs1 = await harness.mountStorefront(`/orders/${subOrderB.order.orderNo}`)
    await harness.waitUntil(
      () => sfOrderBAs1.wrapper.find('[data-testid="open-after-sale-btn"]').exists(),
      'open after-sale btn on subOrderB',
    )
    await sfOrderBAs1.wrapper.get('[data-testid="open-after-sale-btn"]').trigger('click')
    await harness.waitUntil(
      () => sfOrderBAs1.wrapper.find('[data-testid="after-sale-submit-btn"]').exists(),
      'after-sale modal for subOrderB',
    )
    const asApplyCallsBefore = auditor.countCalls('storefront', '/api/v1/mall/after-sales')
    await sfOrderBAs1.wrapper.get('[data-testid="after-sale-submit-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.countCalls('storefront', '/api/v1/mall/after-sales') > asApplyCallsBefore &&
        sfOrderBAs1.wrapper.find('[data-testid^="after-sale-status-"]').exists(),
      'after-sale card created for subOrderB',
    )
    const asAppliedB = auditor.findLastResponse<{
      afterSale: { afterSaleNo: string; status: string; refundBuyerCents: number }
    }>('storefront', 'POST', '/api/v1/mall/after-sales')!
    expect(asAppliedB.afterSale.status).toBe('MERCHANT_REVIEWING')
    expect(asAppliedB.afterSale.refundBuyerCents).toBe(15_000)
    const asNoB = asAppliedB.afterSale.afterSaleNo

    const merchantBetaAs1 = await harness.mountMerchant('/after-sales')
    await harness.waitUntil(
      () => merchantBetaAs1.wrapper.find(`[data-testid="merchant-as-row-${asNoB}"]`).exists(),
      'merchant B after-sale row visible in paginated console',
    )
    expect(merchantBetaAs1.wrapper.get(`[data-testid="merchant-as-row-${asNoB}"]`).text()).toContain('待商户审核')
    await merchantBetaAs1.wrapper.get(`[data-testid="merchant-as-inspect-${asNoB}"]`).trigger('click')
    await harness.waitUntil(
      () => merchantBetaAs1.wrapper.find('[data-testid="after-sale-approve-btn"]').exists(),
      'merchant B after-sale approve btn',
    )
    await merchantBetaAs1.wrapper.get('[data-testid="after-sale-approve-btn"]').trigger('click')
    await harness.waitUntil(
      () => merchantBetaAs1.wrapper.find('[data-testid="confirm-dialog-submit"]').exists(),
      'merchant B after-sale approve confirm dialog',
    )
    const reviewApproveCallsBefore = auditor.countCalls(
      'merchant',
      `/api/v1/mall/merchant/after-sales/${asNoB}/review`,
    )
    await merchantBetaAs1.wrapper.get('[data-testid="confirm-dialog-submit"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.countCalls('merchant', `/api/v1/mall/merchant/after-sales/${asNoB}/review`) >
          reviewApproveCallsBefore &&
        merchantBetaAs1.wrapper.find('[data-testid="merchant-after-sale-action-error"]').exists(),
      'merchant B inline 409 MALL_INSUFFICIENT_BALANCE error',
    )
    expect(
      auditor.findLastStatus('merchant', 'POST', `/api/v1/mall/merchant/after-sales/${asNoB}/review`),
    ).toBe(409)
    const insufficientErrText = merchantBetaAs1.wrapper
      .get('[data-testid="merchant-after-sale-action-error"]')
      .text()
    expect(insufficientErrText).toContain('MALL_INSUFFICIENT_BALANCE')
    expect(insufficientErrText).toContain('4250')
    expect(insufficientErrText).toContain('14250')

    // Refresh /after-sales and verify status safely stays MERCHANT_REVIEWING (never stuck in REFUNDING)
    const merchantBetaAsRefreshed = await harness.mountMerchant('/after-sales')
    await harness.waitUntil(
      () => merchantBetaAsRefreshed.wrapper.find(`[data-testid="merchant-as-row-${asNoB}"]`).exists(),
      'merchant B after-sale row after refresh',
    )
    expect(merchantBetaAsRefreshed.wrapper.get(`[data-testid="merchant-as-row-${asNoB}"]`).text()).toContain(
      '待商户审核',
    )
    const asListAfterFail = auditor.findLastResponse<{
      items: Array<{ afterSaleNo: string; status: string }>
    }>('merchant', 'GET', '/api/v1/mall/merchant/after-sales')!
    expect(asListAfterFail.items.find((item) => item.afterSaleNo === asNoB)?.status).toBe('MERCHANT_REVIEWING')

    await merchantBetaAsRefreshed.navigate('/withdrawals')
    await harness.waitUntil(
      () => merchantBetaAsRefreshed.wrapper.find('[data-testid="wd-available-balance"]').text() === '¥42.50',
      'merchant B available balance preserved at ¥42.50',
    )
    expect(merchantBetaAsRefreshed.wrapper.get('[data-testid="wd-frozen-balance"]').text()).toBe('¥0.00')

    // =========================================================================
    // Step 10 (v0.4.0 #3): Merchant B rejects -> Buyer escalates -> Admin arbitrates APPROVE (ARBITRATION_ADVANCE ¥100.00)
    // =========================================================================
    await merchantBetaAsRefreshed.navigate('/after-sales')
    await harness.waitUntil(
      () => merchantBetaAsRefreshed.wrapper.find(`[data-testid="merchant-as-inspect-${asNoB}"]`).exists(),
      'inspect asNoB for reject',
    )
    await merchantBetaAsRefreshed.wrapper.get(`[data-testid="merchant-as-inspect-${asNoB}"]`).trigger('click')
    await harness.waitUntil(
      () => merchantBetaAsRefreshed.wrapper.find('[data-testid="after-sale-reject-btn"]').exists(),
      'merchant B after-sale reject btn',
    )
    await merchantBetaAsRefreshed.wrapper.get('[data-testid="after-sale-reject-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        merchantBetaAsRefreshed.wrapper.find('[data-testid="confirm-dialog-reason"]').exists() &&
        merchantBetaAsRefreshed.wrapper.find('[data-testid="confirm-dialog-submit"]').exists(),
      'reject reason confirm dialog',
    )
    await merchantBetaAsRefreshed.wrapper
      .get('[data-testid="confirm-dialog-reason"]')
      .setValue('余额不足以全额扣回，驳回交由平台仲裁')
    const rejectCallsBefore = auditor.countCalls(
      'merchant',
      `/api/v1/mall/merchant/after-sales/${asNoB}/review`,
    )
    await merchantBetaAsRefreshed.wrapper.get('[data-testid="confirm-dialog-submit"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.countCalls('merchant', `/api/v1/mall/merchant/after-sales/${asNoB}/review`) >
          rejectCallsBefore &&
        auditor.findLastResponse<{ afterSale: { status: string } }>(
          'merchant',
          'POST',
          `/api/v1/mall/merchant/after-sales/${asNoB}/review`,
        )?.afterSale.status === 'MERCHANT_REJECTED',
      'asNoB MERCHANT_REJECTED',
    )

    const sfOrderBAs2 = await harness.mountStorefront(`/orders/${subOrderB.order.orderNo}`)
    await harness.waitUntil(
      () => sfOrderBAs2.wrapper.findAll('button').some((b) => b.text().includes('申请平台仲裁')),
      'escalate arbitration button visible',
    )
    const escalateOpenBtn = sfOrderBAs2.wrapper.findAll('button').find((b) => b.text().includes('申请平台仲裁'))!
    await escalateOpenBtn.trigger('click')
    await harness.waitUntil(
      () => sfOrderBAs2.wrapper.find('textarea[placeholder="请说明申诉理由"]').exists(),
      'escalate arbitration modal',
    )
    await sfOrderBAs2.wrapper
      .get('textarea[placeholder="请说明申诉理由"]')
      .setValue('商户已提现导致余额不足，申请平台仲裁先行垫付退款')
    const escalateSubmitBtn = sfOrderBAs2.wrapper.findAll('button').find((b) => b.text().includes('提交仲裁申请'))!
    await escalateSubmitBtn.trigger('click')
    await harness.waitUntil(
      () =>
        sfOrderBAs2.wrapper
          .find(`[data-testid="after-sale-status-${asNoB}"]`)
          .text()
          .includes('平台仲裁中') &&
        auditor.findLastResponse<{ afterSale: { status: string } }>(
          'storefront',
          'POST',
          `/api/v1/mall/after-sales/${asNoB}/escalate`,
        )?.afterSale.status === 'PLATFORM_ARBITRATING',
      'asNoB PLATFORM_ARBITRATING',
    )

    const adminAsB = await harness.mountAdmin('/trade/after-sales')
    await harness.waitUntil(() => adminAsB.wrapper.text().includes(asNoB), 'asNoB in admin after-sales')
    const asRowB = adminAsB.wrapper.findAll('tr').find((r) => r.text().includes(asNoB))
    expect(asRowB).toBeDefined()
    const inspectAsBtnB = asRowB!.findAll('button').find((b) => b.text().includes('查看与处理'))!
    await inspectAsBtnB.trigger('click')
    await harness.waitUntil(
      () => adminAsB.wrapper.findAll('button').some((b) => b.text().includes('同意退款（仲裁）')),
      'admin arbitrate approve btn for asNoB',
    )
    const arbitrateApproveBtnB = adminAsB.wrapper
      .findAll('button')
      .find((b) => b.text().includes('同意退款（仲裁）'))!
    await arbitrateApproveBtnB.trigger('click')
    await harness.waitUntil(
      () => adminAsB.wrapper.find('[data-testid="confirm-dialog-submit"]').exists(),
      'admin arbitrate confirm dialog for asNoB',
    )
    const arbitrateCallsBefore = auditor.countCalls(
      'admin',
      `/api/v1/mall/admin/after-sales/${asNoB}/arbitrate`,
    )
    await adminAsB.wrapper.get('[data-testid="confirm-dialog-submit"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.countCalls('admin', `/api/v1/mall/admin/after-sales/${asNoB}/arbitrate`) >
          arbitrateCallsBefore &&
        auditor.findLastResponse<{ afterSale: { status: string } }>(
          'admin',
          'POST',
          `/api/v1/mall/admin/after-sales/${asNoB}/arbitrate`,
        )?.afterSale.status === 'REFUNDED',
      'asNoB arbitrated REFUNDED',
    )
    const arbitrateRespB = auditor.findLastResponse<{
      afterSale: {
        status: string
        payableDeductCents?: number
        receivableAdvanceCents?: number
        receivableAdvanceFlag?: boolean
      }
    }>('admin', 'POST', `/api/v1/mall/admin/after-sales/${asNoB}/arbitrate`)!
    expect(arbitrateRespB.afterSale.payableDeductCents).toBe(4250)
    expect(arbitrateRespB.afterSale.receivableAdvanceCents).toBe(10_000)
    expect(arbitrateRespB.afterSale.receivableAdvanceFlag).toBe(true)

    const merchantBetaDebt1 = await harness.mountMerchant('/withdrawals')
    await harness.waitUntil(
      () => merchantBetaDebt1.wrapper.find('[data-testid="wd-debt-balance"]').text() === '¥100.00',
      'merchant B debt ¥100.00 visible',
    )
    expect(merchantBetaDebt1.wrapper.get('[data-testid="wd-available-balance"]').text()).toBe('¥0.00')
    expect(merchantBetaDebt1.wrapper.get('[data-testid="wd-frozen-balance"]').text()).toBe('¥0.00')
    expect(merchantBetaDebt1.wrapper.get('[data-testid="wd-total-balance"]').text()).toBe('¥0.00')
    expect(merchantBetaDebt1.wrapper.find('[data-testid="merchant-debt-warning-banner"]').exists()).toBe(true)
    expect(merchantBetaDebt1.wrapper.get('[data-testid="merchant-debt-warning-banner"]').text()).toContain('¥100.00')
    expect(merchantBetaDebt1.wrapper.find('[data-testid="merchant-debt-logs-card"]').exists()).toBe(true)
    expect(merchantBetaDebt1.wrapper.get('[data-testid="merchant-debt-logs-card"]').text()).toContain('仲裁垫付欠款')
    expect(merchantBetaDebt1.wrapper.get('[data-testid="merchant-debt-logs-card"]').text()).toContain('+¥100.00')
    const debtSummary1 = auditor.findLastResponse<{
      debtBalanceCents: number
      logs: { items: Array<{ changeType: string; deltaCents: number }> }
    }>('merchant', 'GET', '/api/v1/mall/merchant/debt')!
    expect(debtSummary1.debtBalanceCents).toBe(10_000)
    expect(
      debtSummary1.logs.items.some((l) => l.changeType === 'ARBITRATION_ADVANCE' && l.deltaCents === 10_000),
    ).toBe(true)

    const adminMerchantsDebt = await harness.mountAdmin('/b2b2c/merchants')
    await harness.waitUntil(
      () => adminMerchantsDebt.wrapper.find('[data-testid="tab-merchants"]').exists(),
      'merchants tab for debt check',
    )
    await adminMerchantsDebt.wrapper.get('[data-testid="tab-merchants"]').trigger('click')
    await harness.waitUntil(
      () => adminMerchantsDebt.wrapper.find(`[data-testid="manage-merchant-${merchantIdB}"]`).exists(),
      'manage merchantB btn',
    )
    await adminMerchantsDebt.wrapper.get(`[data-testid="manage-merchant-${merchantIdB}"]`).trigger('click')
    await harness.waitUntil(
      () => adminMerchantsDebt.wrapper.find('[data-testid="admin-merchant-debt-balance"]').exists(),
      'admin merchantB debt section',
    )
    expect(adminMerchantsDebt.wrapper.get('[data-testid="admin-merchant-debt-balance"]').text()).toBe('¥100.00')
    expect(adminMerchantsDebt.wrapper.get('[data-testid="admin-merchant-debt-logs"]').text()).toContain('仲裁垫付欠款')
    expect(adminMerchantsDebt.wrapper.get('[data-testid="admin-merchant-debt-logs"]').text()).toContain('+¥100.00')

    // =========================================================================
    // Step 11 (v0.4.0 #4): Merchant B withdrawal blocked with 409 MALL_MERCHANT_DEBT_OUTSTANDING
    // =========================================================================
    const merchantBetaDebtBlock = await harness.mountMerchant('/withdrawals')
    await harness.waitUntil(
      () => merchantBetaDebtBlock.wrapper.find('[data-testid="open-apply-withdrawal-btn"]').exists(),
      'open withdrawal btn while in debt',
    )
    await merchantBetaDebtBlock.wrapper.get('[data-testid="open-apply-withdrawal-btn"]').trigger('click')
    await harness.waitUntil(
      () => merchantBetaDebtBlock.wrapper.find('[data-testid="wd-amount-input"] input').exists(),
      'wd amount input while in debt',
    )
    await setMoneyInput(merchantBetaDebtBlock.wrapper, 'wd-amount-input', '10.00')
    const wdBlockCallsBefore = auditor.countCalls('merchant', '/api/v1/mall/merchant/withdrawals')
    await merchantBetaDebtBlock.wrapper.get('[data-testid="wd-submit-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.countCalls('merchant', '/api/v1/mall/merchant/withdrawals') > wdBlockCallsBefore &&
        merchantBetaDebtBlock.wrapper.find('[data-testid="wd-error-alert"]').exists(),
      '409 MALL_MERCHANT_DEBT_OUTSTANDING inline error',
    )
    expect(auditor.findLastStatus('merchant', 'POST', '/api/v1/mall/merchant/withdrawals')).toBe(409)
    expect(merchantBetaDebtBlock.wrapper.get('[data-testid="wd-error-alert"]').text()).toContain(
      '409 MALL_MERCHANT_DEBT_OUTSTANDING',
    )

    // =========================================================================
    // Step 12 (v0.4.0 #5): Repeat Merchant B order (15000 -> 14250 net) -> auto-offset 10000 -> withdraw 4250 -> PAID -> Reconcile
    // =========================================================================
    const sfRepeatHome = await harness.mountStorefront('/')
    await harness.waitUntil(
      () =>
        sfRepeatHome.wrapper
          .findAll('[data-testid^="product-card-"]')
          .some((el) => el.text().includes('贝塔香薰加湿器')),
      'Merchant B SPU card on storefront home',
    )
    const spuBCard = sfRepeatHome.wrapper
      .findAll('[data-testid^="product-card-"]')
      .find((el) => el.text().includes('贝塔香薰加湿器'))!
    const spuBId = spuBCard.attributes('data-testid')!.replace('product-card-', '')
    await sfRepeatHome.navigate(`/products/${spuBId}`)
    await harness.waitUntil(
      () => sfRepeatHome.wrapper.find('[data-testid="add-to-cart-btn"]').exists(),
      'Merchant B SPU detail',
    )
    await sfRepeatHome.wrapper.get('[data-testid="add-to-cart-btn"]').trigger('click')
    await harness.waitUntil(
      () => sfRepeatHome.wrapper.find('[data-testid="cart-badge"]').text() === '1',
      'cart badge 1 for repeat order',
    )
    await sfRepeatHome.navigate('/checkout')
    await harness.waitUntil(
      () => sfRepeatHome.wrapper.find('[data-testid="checkout-pay-amount"]').text() === '¥150.00',
      'repeat checkout amount ¥150.00',
    )
    const repeatOrderCallsBefore = auditor.countCalls('storefront', '/api/v1/mall/orders')
    await sfRepeatHome.wrapper.get('[data-testid="place-order-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.countCalls('storefront', '/api/v1/mall/orders') > repeatOrderCallsBefore &&
        sfRepeatHome.router.currentRoute.value.name === 'pay',
      'repeat order pay route',
    )
    const placedB2 = auditor.findLastResponse<{
      payOrder: { payOrderNo: string; payAmountCents: number }
      orders: Array<{
        order: { orderNo: string; merchantId: string; payableAmountCents: number }
        items: Array<{ id: string; skuId: string; quantity: number }>
      }>
    }>('storefront', 'POST', '/api/v1/mall/orders')!
    expect(placedB2.payOrder.payAmountCents).toBe(15_000)
    expect(placedB2.orders).toHaveLength(1)
    const subOrderB2 = placedB2.orders[0]!
    expect(subOrderB2.order.merchantId).toBe(merchantIdB)

    await harness.waitUntil(
      () => sfRepeatHome.wrapper.find('[data-testid="pay-total-amount"]').exists(),
      'repeat order pay total',
    )
    expect(sfRepeatHome.wrapper.get('[data-testid="pay-total-amount"]').text()).toBe('¥150.00')
    await sfRepeatHome.wrapper.get('[data-testid="mock-pay-secret-input"]').setValue(env.mockPaySecret)
    await sfRepeatHome.wrapper.get('[data-testid="mock-pay-callback-btn"]').trigger('click')
    await harness.waitUntil(
      () => sfRepeatHome.wrapper.find('[data-testid="pay-success-banner"]').exists(),
      'repeat order pay success',
    )

    const merchantBetaShip2 = await harness.mountMerchant('/orders')
    await harness.waitUntil(
      () => merchantBetaShip2.wrapper.find(`[data-testid="ship-order-${subOrderB2.order.orderNo}"]`).exists(),
      'ship btn for subOrderB2',
    )
    await merchantBetaShip2.wrapper.get(`[data-testid="ship-order-${subOrderB2.order.orderNo}"]`).trigger('click')
    await harness.waitUntil(
      () =>
        merchantBetaShip2.wrapper.find('[data-testid="ship-tracking-no"]').exists() &&
        merchantBetaShip2.wrapper.find('[data-testid="ship-item-check-0"]').exists(),
      'ship modal for subOrderB2',
    )
    await merchantBetaShip2.wrapper.get('[data-testid="ship-tracking-no"]').setValue('SF-B2B-B002')
    await merchantBetaShip2.wrapper.get('[data-testid="ship-item-qty-0"]').setValue('1')
    await merchantBetaShip2.wrapper.get('[data-testid="ship-submit-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        merchantBetaShip2.wrapper
          .find(`[data-testid="order-status-${subOrderB2.order.orderNo}"]`)
          .text()
          .includes('已发货'),
      'subOrderB2 SHIPPED',
    )

    const sfOrderB2 = await harness.mountStorefront(`/orders/${subOrderB2.order.orderNo}`)
    await harness.waitUntil(
      () => sfOrderB2.wrapper.find('[data-testid="confirm-receipt-btn"]').exists(),
      'confirm receipt btn on subOrderB2',
    )
    expect(sfOrderB2.wrapper.get('[data-testid="shipment-tracking-no"]').text()).toContain('SF-B2B-B002')
    await sfOrderB2.wrapper.get('[data-testid="confirm-receipt-btn"]').trigger('click')
    await harness.waitUntil(
      () => sfOrderB2.wrapper.find('[data-testid="confirm-dialog-submit"]').exists(),
      'confirm receipt dialog for subOrderB2',
    )
    await sfOrderB2.wrapper.get('[data-testid="confirm-dialog-submit"]').trigger('click')
    await harness.waitUntil(
      () => sfOrderB2.wrapper.find('[data-testid="detail-order-status"]').text().includes('已完成'),
      'subOrderB2 COMPLETED',
    )

    const merchantBetaOffset = await harness.mountMerchant('/withdrawals')
    await harness.waitUntil(
      () =>
        merchantBetaOffset.wrapper.find('[data-testid="wd-debt-balance"]').text() === '¥0.00' &&
        merchantBetaOffset.wrapper.find('[data-testid="wd-available-balance"]').text() === '¥42.50' &&
        merchantBetaOffset.wrapper.find('[data-testid="merchant-debt-logs-card"]').exists() &&
        merchantBetaOffset.wrapper.get('[data-testid="merchant-debt-logs-card"]').text().includes('结算自动抵扣'),
      'debt zeroed & available ¥42.50 after auto-offset',
    )
    expect(merchantBetaOffset.wrapper.get('[data-testid="wd-frozen-balance"]').text()).toBe('¥0.00')
    expect(merchantBetaOffset.wrapper.find('[data-testid="merchant-debt-warning-banner"]').exists()).toBe(false)
    expect(merchantBetaOffset.wrapper.get('[data-testid="merchant-debt-logs-card"]').text()).toContain('结算自动抵扣')
    expect(merchantBetaOffset.wrapper.get('[data-testid="merchant-debt-logs-card"]').text()).toContain('-¥100.00')
    const debtSummary2 = auditor.findLastResponse<{
      debtBalanceCents: number
      logs: { items: Array<{ changeType: string; deltaCents: number }> }
    }>('merchant', 'GET', '/api/v1/mall/merchant/debt')!
    expect(debtSummary2.debtBalanceCents).toBe(0)
    expect(
      debtSummary2.logs.items.some((l) => l.changeType === 'SETTLEMENT_AUTO_OFFSET' && l.deltaCents === -10_000),
    ).toBe(true)

    const wdApplyCallsBeforeB2 = auditor.countCalls('merchant', '/api/v1/mall/merchant/withdrawals')
    await merchantBetaOffset.wrapper.get('[data-testid="open-apply-withdrawal-btn"]').trigger('click')
    await harness.waitUntil(
      () => merchantBetaOffset.wrapper.find('[data-testid="wd-amount-input"] input').exists(),
      'wd amount input unlocked after offset',
    )
    await setMoneyInput(merchantBetaOffset.wrapper, 'wd-amount-input', '42.50')
    await merchantBetaOffset.wrapper.get('[data-testid="wd-submit-btn"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.countCalls('merchant', '/api/v1/mall/merchant/withdrawals') > wdApplyCallsBeforeB2 &&
        merchantBetaOffset.wrapper.find('[data-testid="wd-available-balance"]').text() === '¥0.00' &&
        merchantBetaOffset.wrapper.find('[data-testid="wd-frozen-balance"]').text() === '¥42.50',
      'merchant B unlocked ¥42.50 withdrawal PENDING_APPROVAL',
    )
    const wdAppliedB2 = auditor.findLastResponse<{
      withdrawal: { withdrawalNo: string; amountCents: number; status: string }
    }>('merchant', 'POST', '/api/v1/mall/merchant/withdrawals')!
    expect(wdAppliedB2.withdrawal.status).toBe('PENDING_APPROVAL')
    expect(wdAppliedB2.withdrawal.amountCents).toBe(4250)
    const withdrawalNoB2 = wdAppliedB2.withdrawal.withdrawalNo

    const adminWdB2 = await harness.mountAdmin('/b2b2c/withdrawals')
    await harness.waitUntil(
      () => adminWdB2.wrapper.find(`[data-testid="inspect-withdrawal-${withdrawalNoB2}"]`).exists(),
      'withdrawal B2 row in admin',
    )
    await adminWdB2.wrapper.get(`[data-testid="inspect-withdrawal-${withdrawalNoB2}"]`).trigger('click')
    await harness.waitUntil(
      () => adminWdB2.wrapper.find('[data-testid="withdrawal-approve-btn"]').exists(),
      'withdrawal B2 approve btn',
    )
    await adminWdB2.wrapper.get('[data-testid="withdrawal-approve-btn"]').trigger('click')
    await harness.waitUntil(
      () => adminWdB2.wrapper.find('[data-testid="confirm-dialog-submit"]').exists(),
      'payout B2 confirm dialog',
    )
    await adminWdB2.wrapper.get('[data-testid="confirm-dialog-submit"]').trigger('click')
    await harness.waitUntil(
      () =>
        auditor.findLastResponse<{ withdrawal: { status: string } }>(
          'admin',
          'POST',
          `/api/v1/mall/admin/withdrawals/${withdrawalNoB2}/approve-payout`,
        )?.withdrawal.status === 'PAID',
      'withdrawal B2 PAID',
    )

    const merchantBetaFinal = await harness.mountMerchant('/withdrawals')
    await harness.waitUntil(
      () =>
        merchantBetaFinal.wrapper.find(`[data-testid="withdrawal-status-${withdrawalNoB2}"]`).exists() &&
        merchantBetaFinal.wrapper
          .get(`[data-testid="withdrawal-status-${withdrawalNoB2}"]`)
          .text()
          .includes('已打款') &&
        !merchantBetaFinal.wrapper.find('.animate-pulse').exists(),
      'withdrawal B2 PAID in merchant B UI',
    )
    expect(merchantBetaFinal.wrapper.get('[data-testid="wd-available-balance"]').text()).toBe('¥0.00')
    expect(merchantBetaFinal.wrapper.get('[data-testid="wd-frozen-balance"]').text()).toBe('¥0.00')
    expect(merchantBetaFinal.wrapper.get('[data-testid="wd-total-balance"]').text()).toBe('¥0.00')
    expect(merchantBetaFinal.wrapper.get('[data-testid="wd-debt-balance"]').text()).toBe('¥0.00')

    const adminReconcile2 = await harness.mountAdmin('/ops/reconcile')
    await harness.waitUntil(
      () => adminReconcile2.wrapper.find('[data-testid="trigger-reconcile-btn"]').exists(),
      'reconcile btn after clawback flow',
    )
    const reconcileCallsBefore2 = auditor.countCalls('admin', '/api/v1/mall/admin/ops/reconcile-now')
    await adminReconcile2.wrapper.get('[data-testid="trigger-reconcile-btn"]').trigger('click')
    await harness.waitUntil(
      () => auditor.countCalls('admin', '/api/v1/mall/admin/ops/reconcile-now') > reconcileCallsBefore2,
      'reconcile response after clawback flow',
    )
    const recResult2 = auditor.findLastResponse<{ balanced: boolean; discrepancyCount: number }>(
      'admin',
      'POST',
      '/api/v1/mall/admin/ops/reconcile-now',
    )!
    expect(recResult2.balanced).toBe(true)
    expect(recResult2.discrepancyCount).toBe(0)
    await harness.waitUntil(() => adminReconcile2.wrapper.text().includes('账目平衡'), 'reconcile table balanced #2')

    // Restore Merchant A FINANCE session before Merchant A freeze eviction assertion
    const merchantFinBeforeFreeze = await harness.mountMerchant('/')
    await logoutMerchantUi(merchantFinBeforeFreeze)
    await loginMerchantUi(merchantFinBeforeFreeze, 'alpha_fin', 'FinPass123!')

    // =========================================================================
    // Step 13 (Original Step 8): Same-origin merchant freeze -> instant 401 eviction preserving admin & member tokens
    // =========================================================================
    expect(harness.listStorageKeys('lm_admin_').length).toBeGreaterThan(0)
    expect(harness.listStorageKeys('lm_merchant_').length).toBeGreaterThan(0)
    expect(harness.listStorageKeys('lm_member_').length).toBeGreaterThan(0)
    const adminTokenBefore = harness.storage.getItem('lm_admin_access_token')
    const memberTokenBefore = harness.storage.getItem('lm_member_access_token')

    const adminFreeze = await harness.mountAdmin('/b2b2c/merchants')
    await harness.waitUntil(() => adminFreeze.wrapper.find('[data-testid="tab-merchants"]').exists(), 'merchants tab')
    await adminFreeze.wrapper.get('[data-testid="tab-merchants"]').trigger('click')
    await harness.waitUntil(
      () => adminFreeze.wrapper.find(`[data-testid="manage-merchant-${merchantIdA}"]`).exists(),
      'manage merchantA btn',
    )
    await adminFreeze.wrapper.get(`[data-testid="manage-merchant-${merchantIdA}"]`).trigger('click')
    await harness.waitUntil(
      () => adminFreeze.wrapper.find('[data-testid="freeze-merchant-btn"]').exists(),
      'freeze merchant btn',
    )
    await adminFreeze.wrapper.get('[data-testid="freeze-merchant-btn"]').trigger('click')
    await harness.waitUntil(
      () => adminFreeze.wrapper.find('[data-testid="confirm-dialog-submit"]').exists(),
      'freeze confirm dialog',
    )
    await adminFreeze.wrapper.get('[data-testid="confirm-dialog-submit"]').trigger('click')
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
  }, 180_000)
})
