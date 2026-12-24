import { afterEach, describe, expect, it, vi } from 'vitest'
import { getAdminApi } from '@admin/stores/auth'
import { createB2b2cAdminApi } from '@admin/api/b2b2cApi'
import { getMerchantApi } from '@merchant/stores/auth'
import { uploadAndPick } from './media'
import { getStorefrontApi } from '@storefront/stores/auth'
import {
  clickEnabled,
  E2eHarness,
  loginAdminUi,
  loginMerchantUi,
  logoutMerchantUi,
  nodeHttpFetch,
  setBpsInput,
  setMoneyInput,
  type MountedAppContext,
} from './harness'
import { smokeDiscovery, smokeMemberCheckout, smokeShopLayout } from './miniapp'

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
  const cover = opts.spuCode === 'SPU-A-CAT1' ? await uploadAndPick(harness, ctx) : undefined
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
  if (cover) {
    const product = harness.auditor.findLastResponse<{ spu: { mainImageUrl: string } }>('merchant', 'POST', '/api/v1/mall/merchant/spus')
    expect(product?.spu.mainImageUrl).toBe(cover)
  }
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
    const spuAId = auditor.findLastResponse<{ spu: { id: string } }>(
      'merchant',
      'POST',
      '/api/v1/mall/merchant/spus',
    )?.spu?.id
    expect(spuAId).toBeTruthy()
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
    // Step 3b (G5): Merchant shop layout -> save, publish, verify shop page, rollback
    // =========================================================================
    // Create a shop category for the layout's category jump (B2B2C only)
    const merchantApi = getMerchantApi()
    const shopCategory = await merchantApi.createShopCategory({ name: '本店精选' })

    const merchantLayout = await harness.mountMerchant('/shop-layout')
    await harness.waitUntil(
      () => merchantLayout.wrapper.findAll('[data-testid="layout-component"]').length === 2,
      'shop layout editor default draft',
    )
    // Point the default NAV's first entry at the new shop category
    await merchantLayout.wrapper.get('[aria-label="组件 1 项 1 跳转"]').setValue('CATEGORY')
    await merchantLayout.wrapper.get('[aria-label="组件 1 项 1 名称"]').setValue('本店精选')
    await merchantLayout.wrapper.get('[aria-label="组件 1 项 1 目标ID"]').setValue(shopCategory.id)
    await merchantLayout.wrapper.get('[data-testid="layout-add-select"]').setValue('PRODUCT')
    await merchantLayout.wrapper.get('[aria-label="组件 3 项 1 目标ID"]').setValue(spuAId)
    await merchantLayout.wrapper.get('[data-testid="layout-save"]').trigger('click')
    await harness.waitUntil(() => merchantLayout.wrapper.text().includes('草稿版本 1'), 'shop layout draft v1 saved')
    await merchantLayout.wrapper.get('[data-testid="layout-publish"]').trigger('click')
    await harness.waitUntil(
      () => merchantLayout.wrapper.find('[data-testid="layout-notice"]').text().includes('已发布'),
      'shop layout v1 published',
    )

    // Shop page renders the decorated layout with the live product (real-time stock)
    const shopA = await harness.mountStorefront(`/shops/${merchantIdA}`)
    await new Promise((r) => setTimeout(r, 2000))
    // eslint-disable-next-line no-console
    console.log('SHOPTEXT0 ' + JSON.stringify(shopA.wrapper.text()) + ' SHOPBLOCKS ' + shopA.wrapper.findAll('[data-testid="shop-layout-blocks"]').length + ' HEADER ' + shopA.wrapper.findAll('[data-testid="shop-header-card"]').length + ' LAYOUTRESP ' + JSON.stringify(auditor.findLastResponse('storefront', 'GET', '/api/v1/mall/shops/2/home-layout')).slice(0, 400))
    await harness.waitUntil(
      () => shopA.wrapper.find('[data-testid="shop-layout-product"]').exists(),
      'shop layout product block',
    )
    expect(shopA.wrapper.text()).toContain('库存')
    await smokeShopLayout(harness, String(merchantIdA), shopCategory.id)
    shopA.unmount()

    // Merchant publishes a v2 then rolls back to v1 (independent of the platform home)
    const merchantLayout2 = await harness.mountMerchant('/shop-layout')
    await harness.waitUntil(
      () => merchantLayout2.wrapper.findAll('[data-testid="layout-component"]').length === 3,
      'shop layout editor reloaded',
    )
    await merchantLayout2.wrapper.get('[aria-label="组件 3 标题"]').setValue('本店热卖2')
    await merchantLayout2.wrapper.get('[data-testid="layout-save"]').trigger('click')
    await harness.waitUntil(() => merchantLayout2.wrapper.text().includes('草稿版本 2'), 'shop layout draft v2 saved')
    await merchantLayout2.wrapper.get('[data-testid="layout-publish"]').trigger('click')
    await harness.waitUntil(
      () => merchantLayout2.wrapper.find('[data-testid="layout-notice"]').text().includes('已发布'),
      'shop layout v2 published',
    )
    const shopA2 = await harness.mountStorefront(`/shops/${merchantIdA}`)
    await harness.waitUntil(() => shopA2.wrapper.text().includes('本店热卖2'), 'shop shows v2 layout title')
    shopA2.unmount()
    const merchantLayout3 = await harness.mountMerchant('/shop-layout')
    await harness.waitUntil(
      () => merchantLayout3.wrapper.find('[data-testid="layout-rollback-1"]').exists(),
      'shop layout history loaded',
    )
    await merchantLayout3.wrapper.get('[data-testid="layout-rollback-1"]').trigger('click')
    await harness.waitUntil(
      () => merchantLayout3.wrapper.find('[data-testid="layout-notice"]').text().includes('回滚'),
      'shop layout rolled back to v1',
    )
    const shopA3 = await harness.mountStorefront(`/shops/${merchantIdA}`)
    await harness.waitUntil(
      () => shopA3.wrapper.text().includes('商品推荐') && !shopA3.wrapper.text().includes('本店热卖2'),
      'shop restored v1 layout after rollback',
    )
    shopA3.unmount()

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
    await smokeDiscovery(harness)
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

  it('executes S1-S3 full-stack flows in Path B (channels, bills, address, media, tracks, reviews, guarantees, deposit/governance, overview/csv, multi-coupon stacking+return, seckill, distribution)', async () => {
    vi.stubEnv('VITE_ENABLE_MOCK_PAY', 'true')
    harness = new E2eHarness()
    const { auditor, env } = harness
    expect(env.path).toBe('b2b2c')

    // =========================================================================
    // S1-A: Admin payment channels, compensate & T+1 channel bill reconcile
    // =========================================================================
    const admin = await harness.mountAdmin('/login')
    await loginAdminUi(admin, env.adminUsername, env.adminPassword)
    await admin.navigate('/ops/payment-channels')
    await harness.waitUntil(
      () => admin.wrapper.find('[data-testid="trigger-payment-compensate-btn"]').exists(),
      'admin payment channels loaded',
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
    // S1-B & S2: Media presign/confirm, Guarantee, Merchant B Deposit/Governance
    // =========================================================================
    const presign = await adminApi.presignMedia({
      fileName: 's1b-b2b2c.png',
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
      fileName: 's1b-b2b2c.png',
    })
    expect(confirmedMedia.url).toBeTruthy()

    const guarantee = await adminApi.createGuarantee({
      serviceCode: 'B2B2C_GENUINE',
      name: '正品保障',
      description: '平台入驻商户正品保障',
    })

    // Merchant B login (ACTIVE merchant from Step 2)
    const merchant = await harness.mountMerchant('/login')
    await loginMerchantUi(merchant, 'beta_owner', 'BetaPass123!')
    const merchantApi = getMerchantApi()
    const me = await merchantApi.me()
    const merchantIdB = me.merchant.merchantId

    // S2: Admin governance & deposit on Merchant B, verified in Merchant Portal
    const b2b2cAdminApi = createB2b2cAdminApi()
    await b2b2cAdminApi.updateMerchantGovernance(merchantIdB, {
      productAuditExempt: false,
      settlementDelayDays: 7,
      version: me.merchant.version,
    })
    await b2b2cAdminApi.operateMerchantDeposit(merchantIdB, {
      idempotencyKey: `s2-deposit-${Date.now()}`,
      action: 'PAY',
      amountCents: 100000,
      remark: 'S2 E2E deposit recharge',
    })
    const mDeposit = await merchantApi.getDeposit()
    expect(mDeposit.depositBalanceCents).toBeGreaterThanOrEqual(100000)

    // Create category, shipping, SPU (via Merchant B -> Admin approve & bind guarantee)
    const cat = await adminApi.createCategory({ categoryCode: 'B2B2C_S3_CAT', name: 'S3联营专区', sortOrder: 3 })
    const ship = await merchantApi.createShippingTemplate({
      templateCode: 'SHIP_B2B2C_S3_FREE',
      name: 'S3商户包邮',
      chargeType: 'FREE',
      freeThresholdCents: 0,
      rules: [{ regionCode: 'DEFAULT', firstUnit: 1, firstFeeCents: 0, extraUnit: 1, extraFeeCents: 0 }],
    })
    const createdSpu = await merchantApi.createSpu({
      spuCode: 'SPU-B2B2C-S3',
      title: 'S3联营机械键盘',
      categoryId: cat.id,
      shippingTemplateId: ship.id,
      skus: [
        {
          skuCode: 'SKU-B2B2C-S3-87',
          skuName: '87键茶轴',
          spec: { 配列: '87键', 轴体: '茶轴' },
          salePriceCents: 20000,
          initialStock: 20,
        },
      ],
    })
    await merchantApi.publishSpu(createdSpu.spu.id)
    await adminApi.auditSpu(createdSpu.spu.id, { decision: 'APPROVED' })
    await adminApi.bindSpuGuarantees(createdSpu.spu.id, [guarantee.id])
    const s3SpuId = createdSpu.spu.id
    const s3SkuId = createdSpu.skus[0]!.id

    // =========================================================================
    // S3 Setup: Platform Coupon + Store Coupon + Seckill + 2-tier Distribution
    // =========================================================================
    const nowMs = Date.now()
    const platCoupon = await adminApi.createCouponTemplate({
      templateCode: 'CPN_PLAT_S3',
      name: 'S3平台满100减15券',
      discountType: 'FIXED_AMOUNT',
      fundingParty: 'PLATFORM',
      platformShareBps: 10000,
      thresholdCents: 10000,
      discountValue: 1500,
      totalQuota: 50,
      perMemberLimit: 5,
      validFrom: new Date(nowMs - 60_000).toISOString(),
      validTo: new Date(nowMs + 86_400_000).toISOString(),
    })
    const storeCoupon = await merchantApi.createCouponTemplate({
      templateCode: 'CPN_STORE_S3',
      name: 'S3店铺满100减10券',
      discountType: 'FIXED_AMOUNT',
      fundingParty: 'MERCHANT',
      platformShareBps: 0,
      thresholdCents: 10000,
      discountValue: 1000,
      totalQuota: 50,
      perMemberLimit: 5,
      validFrom: new Date(nowMs - 60_000).toISOString(),
      validTo: new Date(nowMs + 86_400_000).toISOString(),
    })

    const seckillCreated = await adminApi.createSeckillActivity({
      merchantId: merchantIdB,
      title: 'PathB 商户秒杀',
      startAt: new Date(nowMs - 60_000).toISOString(),
      endAt: new Date(nowMs + 3_600_000).toISOString(),
      status: 'ACTIVE',
    })
    const seckillActivity = seckillCreated.activity
    await adminApi.upsertSeckillItem(seckillActivity.id, {
      skuId: s3SkuId,
      seckillPriceCents: 9900,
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
    // S1-B & S3: Storefront Member A (Addresses CRUD, Multi-coupon stacking + Full Refund Safe Return, Invite Code)
    // =========================================================================
    const sfA = await harness.mountStorefront('/register')
    await harness.waitUntil(() => sfA.wrapper.find('[data-testid="reg-mobile"]').exists(), 'sfA register form')
    await sfA.wrapper.get('[data-testid="reg-mobile"]').setValue('13900002012')
    await sfA.wrapper.get('[data-testid="reg-nickname"]').setValue('PathB_S3买家A')
    await sfA.wrapper.get('[data-testid="reg-password"]').setValue('BuyerPass123!')
    await sfA.wrapper.get('[data-testid="reg-confirm"]').setValue('BuyerPass123!')
    await sfA.wrapper.get('[data-testid="reg-submit"]').trigger('click')
    await harness.waitUntil(() => sfA.router.currentRoute.value.name === 'home', 'sfA home')

    const sfAApi = getStorefrontApi()
    await sfA.navigate('/addresses')
    await harness.waitUntil(
      () => sfA.wrapper.find('[data-testid="open-create-address-btn"]').exists(),
      'open create address btn',
    )
    await sfA.wrapper.get('[data-testid="open-create-address-btn"]').trigger('click')
    await harness.waitUntil(() => sfA.wrapper.find('[data-testid="addr-book-name"]').exists(), 'address form')
    await sfA.wrapper.get('[data-testid="addr-book-name"]').setValue('王五')
    await sfA.wrapper.get('[data-testid="addr-book-mobile"]').setValue('13900002012')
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
    await sfA.wrapper.get('[data-testid="addr-book-detail"]').setValue('天目山路 200 号')
    await sfA.wrapper.get('[data-testid="addr-book-default"]').setValue(true)
    await clickEnabled(harness, sfA.wrapper, '[data-testid="addr-book-submit"]', 'save address')
    await harness.waitUntil(() => sfA.wrapper.text().includes('天目山路 200 号'), 'saved address rendered')

    // Guarantee check & add to cart
    await sfA.navigate(`/products/${s3SpuId}`)
    await harness.waitUntil(() => sfA.wrapper.find('[data-testid="detail-guarantees"]').exists(), 'detail guarantees')
    expect(sfA.wrapper.get('[data-testid="detail-guarantees"]').text()).toContain('正品保障')
    await sfA.wrapper.get('[data-testid="add-to-cart-btn"]').trigger('click')
    await harness.waitUntil(() => sfA.wrapper.find('[data-testid="cart-badge"]').text() === '1', 'cart 1')

    // Claim 1 platform coupon + 1 store coupon -> stack in CheckoutView (200.00 - 15.00 - 10.00 = ¥175.00)
    await smokeMemberCheckout(harness, s3SkuId, platCoupon.id, 1500)
    const claimedPlat = await sfAApi.claimCoupon(platCoupon.id)
    const claimedStore = await sfAApi.claimCoupon(storeCoupon.id)
    const channelsResp = await sfAApi.listPaymentChannels()
    expect(channelsResp.some((c) => c.channelCode === 'MOCK_GATEWAY')).toBe(true)

    await sfA.navigate('/checkout')
    await harness.waitUntil(
      () => sfA.wrapper.find('[data-testid="checkout-address-book"]').exists(),
      'checkout address book',
    )
    await harness.waitUntil(
      () =>
        sfA.wrapper
          .find(`[data-testid="checkout-platform-coupon-select"] option[value="${claimedPlat.couponNo}"]`)
          .exists() &&
        sfA.wrapper
          .find(`[data-testid="checkout-store-coupon-select-${merchantIdB}"] option[value="${claimedStore.couponNo}"]`)
          .exists(),
      'both platform & store coupon options in checkout',
    )
    await sfA.wrapper.get('[data-testid="checkout-platform-coupon-select"]').setValue(claimedPlat.couponNo)
    await sfA.wrapper
      .get(`[data-testid="checkout-store-coupon-select-${merchantIdB}"]`)
      .setValue(claimedStore.couponNo)
    await harness.waitUntil(
      () => sfA.wrapper.find('[data-testid="checkout-pay-amount"]').text() === '¥175.00',
      'stacked checkout pay amount ¥175.00',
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

    // Full-order refund -> both platform & store coupons safely returned to AVAILABLE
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
    await merchantApi.reviewAfterSale(asA.afterSale.afterSaleNo, {
      decision: 'APPROVE',
      remark: 'S3 multi-coupon full refund',
    })
    const availableAfterRefund = await sfAApi.listMyCoupons('AVAILABLE')
    expect(availableAfterRefund.some((c) => c.couponNo === claimedPlat.couponNo)).toBe(true)
    expect(availableAfterRefund.some((c) => c.couponNo === claimedStore.couponNo)).toBe(true)

    // Member A invite code
    await sfA.navigate('/distribution')
    await harness.waitUntil(() => sfA.wrapper.find('[data-testid="my-invite-code"]').exists(), 'invite code')
    const distProfileA = await sfAApi.getMyDistributionProfile()
    expect(distProfileA.inviteCode).toBeTruthy()

    // Logout Member A before registering Member B
    await sfA.wrapper.get('[data-testid="logout-btn"]').trigger('click')
    await harness.waitUntil(() => !harness.storage.getItem('lm_member_access_token'), 'sfA logged out')

    // =========================================================================
    // S1-B, S2, S3: Storefront Member B (Bind Invite, Order -> Tracks -> Review + Merchant Reply, Seckill, Commission Freeze)
    // =========================================================================
    const sfB = await harness.mountStorefront('/register')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid="reg-mobile"]').exists(), 'sfB register form')
    await sfB.wrapper.get('[data-testid="reg-mobile"]').setValue('13900002013')
    await sfB.wrapper.get('[data-testid="reg-nickname"]').setValue('PathB_S3下线B')
    await sfB.wrapper.get('[data-testid="reg-password"]').setValue('BuyerPass123!')
    await sfB.wrapper.get('[data-testid="reg-confirm"]').setValue('BuyerPass123!')
    await sfB.wrapper.get('[data-testid="reg-submit"]').trigger('click')
    await harness.waitUntil(() => sfB.router.currentRoute.value.name === 'home', 'sfB home')

    const sfBApi = getStorefrontApi()
    await sfBApi.bindDistributorReferrer({ inviteCode: distProfileA.inviteCode })

    await sfB.navigate(`/products/${s3SpuId}`)
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid="add-to-cart-btn"]').exists(), 'sfB add to cart')
    await sfB.wrapper.get('[data-testid="add-to-cart-btn"]').trigger('click')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid="cart-badge"]').text() === '1', 'sfB cart 1')
    await sfB.navigate('/checkout')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid="addr-name"]').exists(), 'sfB addr')
    await sfB.wrapper.get('[data-testid="addr-province"]').setValue('浙江省')
    await sfB.wrapper.get('[data-testid="addr-city"]').setValue('杭州市')
    await sfB.wrapper.get('[data-testid="addr-district"]').setValue('西湖区')
    await sfB.wrapper.get('[data-testid="addr-detail"]').setValue('古墩路 99 号')
    await sfB.wrapper.get('[data-testid="addr-name"]').setValue('赵六')
    await sfB.wrapper.get('[data-testid="addr-mobile"]').setValue('13900002013')
    await sfB.wrapper.get('[data-testid="place-order-btn"]').trigger('click')
    await harness.waitUntil(() => sfB.router.currentRoute.value.name === 'pay', 'sfB pay')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid^="pay-suborder-"]').exists(), 'sfB pay suborder')
    const subOrderB = sfB.wrapper.find('[data-testid^="pay-suborder-"]').attributes('data-testid')!.replace('pay-suborder-', '')
    await sfB.wrapper.get('[data-testid="mock-pay-secret-input"]').setValue(env.mockPaySecret)
    await sfB.wrapper.get('[data-testid="mock-pay-callback-btn"]').trigger('click')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid="pay-success-banner"]').exists(), 'sfB pay success')

    const orderDetailB = await merchantApi.getOrder(subOrderB)
    await merchantApi.createShipment(subOrderB, {
      carrierCode: 'SF',
      carrierName: '顺丰速运',
      trackingNo: 'SF-S1B-B2B2C-1',
      items: orderDetailB.items.map((i) => ({ orderItemId: i.id, quantity: i.quantity })),
    })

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

    // S2: Review + Merchant reply
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid^="open-review-"]').exists(), 'open review btn')
    await sfB.wrapper.get('[data-testid^="open-review-"]').trigger('click')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid="review-content-input"]').exists(), 'review input')
    await sfB.wrapper.get('[data-testid="review-content-input"]').setValue('茶轴手感非常舒适！')
    await clickEnabled(harness, sfB.wrapper, '[data-testid="submit-review-btn"]', 'submit review')
    await harness.waitUntil(() => sfB.wrapper.find('[data-testid^="item-reviewed-"]').exists(), 'item reviewed')
    const reviewResp = auditor.findLastResponse<{ reviewNo: string }>(
      'storefront',
      'POST',
      `/api/v1/mall/orders/${subOrderB}/reviews`,
    )!
    await merchantApi.replyReview(reviewResp.reviewNo, '感谢认可，祝您使用愉快！')

    await sfB.navigate(`/products/${s3SpuId}`)
    await harness.waitUntil(
      () =>
        sfB.wrapper.find('[data-testid="detail-reviews-section"]').exists() &&
        sfB.wrapper.text().includes('茶轴手感非常舒适！') &&
        sfB.wrapper.text().includes('感谢认可，祝您使用愉快！'),
      'product detail shows review and merchant reply',
    )

    // S3: Seckill order & limitPerUser interception
    await sfB.navigate(`/seckill/${seckillActivity.id}`)
    await harness.waitUntil(() => sfB.wrapper.find(`[data-testid="seckill-buy-btn-${s3SkuId}"]`).exists(), 'seckill buy btn')
    await sfB.wrapper.get(`[data-testid="seckill-buy-btn-${s3SkuId}"]`).trigger('click')
    await harness.waitUntil(() => sfB.router.currentRoute.value.name === 'pay', 'seckill pay')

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

    // S2: Admin & Merchant Financial Overview + CSV Exports
    const adminOverview = await harness.mountAdmin('/')
    await harness.waitUntil(
      () => adminOverview.wrapper.find('[data-testid="admin-overview-paid-gmv"]').exists(),
      'admin overview paid gmv',
    )
    expect((await adminApi.exportOrdersCsv()).text).toContain('order_no')
    expect((await b2b2cAdminApi.exportSettlementsCsv()).text).toContain('settlement_no')

    const merchantOverview = await harness.mountMerchant('/')
    await harness.waitUntil(
      () => merchantOverview.wrapper.find('[data-testid="merchant-overview-paid-gmv"]').exists(),
      'merchant overview paid gmv',
    )
    expect((await merchantApi.exportOrdersCsv()).text).toContain('order_no')
    expect((await merchantApi.exportSettlementsCsv()).text).toContain('settlement_no')

    // Final hard assertions for Path B isolation
    expect(auditor.countCalls('admin', /^\/api\/v1\/mall\/admin\/b2c\//)).toBe(0)
    expect(auditor.countCalls('storefront', /^\/api\/v1\/mall\/b2c\//)).toBe(0)
  }, 180_000)
})
