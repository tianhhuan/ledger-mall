import { expect, test, type Page } from '@playwright/test'

interface SmokeEnv {
  path: 'b2c' | 'b2b2c'
  apiUrl: string
  adminUrl: string
  merchantUrl: string
  storefrontUrl: string
  adminUsername: string
  adminPassword: string
  mockPaySecret: string
}

function getSmokeEnv(): SmokeEnv {
  const path = (process.env.E2E_PATH || 'b2c') as 'b2c' | 'b2b2c'
  const apiUrl = process.env.E2E_API_URL
  const adminUrl = process.env.E2E_ADMIN_URL
  const merchantUrl = process.env.E2E_MERCHANT_URL
  const storefrontUrl = process.env.E2E_STOREFRONT_URL
  const adminUsername = process.env.E2E_ADMIN_USERNAME || 'admin'
  const adminPassword = process.env.E2E_ADMIN_PASSWORD
  const mockPaySecret = process.env.E2E_MOCK_PAY_SECRET

  if (!apiUrl || !adminUrl || !merchantUrl || !storefrontUrl || !adminPassword || !mockPaySecret) {
    throw new Error('Missing required E2E_* environment variables. Run via scripts/e2e-full-stack.sh.')
  }

  return {
    path,
    apiUrl,
    adminUrl,
    merchantUrl,
    storefrontUrl,
    adminUsername,
    adminPassword,
    mockPaySecret,
  }
}

const EXPECTED_PROBE_RE = /\/favicon\.ico$|\/api\/v1\/mall\/admin\/merchants(\?|$)|\/api\/v1\/mall\/b2c\/|\/api\/v1\/system\/modules(\?|$)/

function attachBrowserErrorGuards(page: Page): { assertClean: () => void } {
  const consoleErrors: string[] = []
  const pageErrors: string[] = []
  const unexpectedHttpErrors: string[] = []

  page.on('response', (res) => {
    if (res.status() >= 400) {
      if ((res.status() === 404 || res.status() === 401) && EXPECTED_PROBE_RE.test(res.url())) {
        return
      }
      unexpectedHttpErrors.push(`${res.status()} ${res.url()}`)
    }
  })

  page.on('console', (msg) => {
    if (msg.type() === 'error') {
      const text = msg.text()
      if (
        text.includes('Failed to load resource: the server responded with a status of 404') ||
        text.includes('Failed to load resource: the server responded with a status of 401')
      ) {
        return
      }
      consoleErrors.push(text)
    }
  })
  page.on('pageerror', (err) => {
    pageErrors.push(err.message)
  })

  return {
    assertClean: () => {
      expect(unexpectedHttpErrors, `Unexpected HTTP >=400: ${unexpectedHttpErrors.join('\n')}`).toEqual([])
      expect(consoleErrors, `Unexpected console.error: ${consoleErrors.join('\n')}`).toEqual([])
      expect(pageErrors, `Unexpected pageerror: ${pageErrors.join('\n')}`).toEqual([])
    },
  }
}

async function apiJson<T>(
  baseUrl: string,
  path: string,
  opts: { method?: string; token?: string; body?: unknown } = {},
): Promise<T> {
  const res = await fetch(`${baseUrl}${path}`, {
    method: opts.method ?? 'GET',
    headers: {
      'Content-Type': 'application/json',
      ...(opts.token ? { Authorization: `Bearer ${opts.token}` } : {}),
    },
    body: opts.body !== undefined ? JSON.stringify(opts.body) : undefined,
  })
  const text = await res.text()
  let parsed: unknown
  try {
    parsed = text ? JSON.parse(text) : {}
  } catch {
    throw new Error(`Non-JSON response (${res.status}) from ${path}: ${text}`)
  }
  if (!res.ok) {
    throw new Error(`API ${opts.method ?? 'GET'} ${path} failed (${res.status}): ${text}`)
  }
  const envelope = parsed as { data?: T }
  return (envelope.data !== undefined ? envelope.data : parsed) as T
}

test.describe.serial('Core Tri-Portal Browser Smoke Suite', () => {
  test('Admin + Merchant + Storefront end-to-end browser smoke with 0 console/page errors', async ({ page }) => {
    test.setTimeout(300_000)
    const env = getSmokeEnv()
    const guard = attachBrowserErrorGuards(page)

    // =========================================================================
    // 1. Admin Login in Browser -> Setup multi-spec SPU & Coupons -> Orders & Reconcile views
    // =========================================================================
    await page.goto(`${env.adminUrl}/login`)
    await page.locator('input#username').fill(env.adminUsername)
    await page.locator('input#password').fill(env.adminPassword)
    await expect(page.locator('button[type="submit"]')).toBeEnabled()
    await page.locator('button[type="submit"]').click()
    await page.waitForURL('**/')
    await expect(page.getByTestId('deployment-badge')).toBeVisible()

    // Obtain admin token via API for deterministic fixture setup (multi-spec SPU + coupons)
    const adminLoginData = await apiJson<{ accessToken: string }>(env.apiUrl, '/api/v1/auth/login', {
      method: 'POST',
      body: { username: env.adminUsername, password: env.adminPassword },
    })
    const adminToken = adminLoginData.accessToken

    const suffix = Date.now().toString().slice(-6)
    const nowMs = Date.now()
    const validFrom = new Date(nowMs - 60_000).toISOString()
    const validTo = new Date(nowMs + 86_400_000).toISOString()
    const cat = await apiJson<{ id: string }>(env.apiUrl, '/api/v1/mall/admin/categories', {
      method: 'POST',
      token: adminToken,
      body: { categoryCode: `PW_CAT_${suffix}`, name: `浏览器冒烟分类${suffix}`, sortOrder: 10 },
    })

    let spuId = ''
    let merchantId = ''
    let storeCouponCode = ''
    let mToken = ''

    if (env.path === 'b2b2c') {
      // Login as active Merchant B (beta_owner) via API to create multi-spec SPU + store coupon
      const mLogin = await apiJson<{ accessToken: string }>(
        env.apiUrl,
        '/api/v1/mall/merchant/auth/login',
        {
          method: 'POST',
          body: { username: 'beta_owner', password: 'BetaPass123!' },
        },
      )
      mToken = mLogin.accessToken
      const mMe = await apiJson<{ merchant: { merchantId: string } }>(
        env.apiUrl,
        '/api/v1/mall/merchant/me',
        { token: mToken },
      )
      merchantId = mMe.merchant.merchantId

      const mShip = await apiJson<{ id: string }>(env.apiUrl, '/api/v1/mall/merchant/shipping-templates', {
        method: 'POST',
        token: mToken,
        body: {
          templateCode: `PW_MSHIP_${suffix}`,
          name: '冒烟商户包邮',
          chargeType: 'FREE',
          freeThresholdCents: 0,
          rules: [{ regionCode: 'DEFAULT', firstUnit: 1, firstFeeCents: 0, extraUnit: 1, extraFeeCents: 0 }],
        },
      })

      const mSpu = await apiJson<{ spu: { id: string } }>(env.apiUrl, '/api/v1/mall/merchant/spus', {
        method: 'POST',
        token: mToken,
        body: {
          spuCode: `PW-SPU-${suffix}`,
          title: `浏览器多规格旗舰手机 ${suffix}`,
          categoryId: cat.id,
          shippingTemplateId: mShip.id,
          skus: [
            {
              skuCode: `PW-SKU-BLK-128-${suffix}`,
              skuName: '黑色 128G',
              spec: { 颜色: '黑色', 容量: '128G' },
              salePriceCents: 20000,
              initialStock: 20,
            },
            {
              skuCode: `PW-SKU-WHT-256-${suffix}`,
              skuName: '白色 256G',
              spec: { 颜色: '白色', 容量: '256G' },
              salePriceCents: 25000,
              initialStock: 20,
            },
          ],
        },
      })
      spuId = mSpu.spu.id
      await apiJson(env.apiUrl, `/api/v1/mall/merchant/spus/${spuId}/publish`, {
        method: 'POST',
        token: mToken,
      })

      // Admin UI: Navigate to /catalog/products and approve the submitted SPU!
      await page.goto(`${env.adminUrl}/catalog/products`)
      await expect(page.getByTestId(`audit-spu-${spuId}`)).toBeVisible()
      await page.getByTestId(`audit-spu-${spuId}`).click()
      await expect(page.getByTestId('audit-submit-btn')).toBeVisible()
      await page.getByTestId('audit-submit-btn').click()
      await expect(page.getByTestId(`audit-spu-${spuId}`)).toBeHidden()

      // Store coupon
      const sCpn = await apiJson<{ id: string }>(env.apiUrl, '/api/v1/mall/merchant/coupon-templates', {
        method: 'POST',
        token: mToken,
        body: {
          templateCode: `PW_STORE_${suffix}`,
          name: '冒烟店铺满100减10',
          discountType: 'FIXED_AMOUNT',
          fundingParty: 'MERCHANT',
          platformShareBps: 0,
          thresholdCents: 10000,
          discountValue: 1000,
          totalQuota: 50,
          perMemberLimit: 5,
          validFrom,
          validTo,
        },
      })
      storeCouponCode = sCpn.id
    } else {
      const aShip = await apiJson<{ id: string }>(env.apiUrl, '/api/v1/mall/admin/shipping-templates', {
        method: 'POST',
        token: adminToken,
        body: {
          templateCode: `PW_ASHIP_${suffix}`,
          name: '冒烟自营包邮',
          chargeType: 'FREE',
          freeThresholdCents: 0,
          rules: [{ regionCode: 'DEFAULT', firstUnit: 1, firstFeeCents: 0, extraUnit: 1, extraFeeCents: 0 }],
        },
      })
      const aSpu = await apiJson<{ spu: { id: string } }>(env.apiUrl, '/api/v1/mall/admin/spus', {
        method: 'POST',
        token: adminToken,
        body: {
          spuCode: `PW-SPU-${suffix}`,
          title: `浏览器多规格自营手机 ${suffix}`,
          categoryId: cat.id,
          shippingTemplateId: aShip.id,
          skus: [
            {
              skuCode: `PW-SKU-BLK-128-${suffix}`,
              skuName: '黑色 128G',
              spec: { 颜色: '黑色', 容量: '128G' },
              salePriceCents: 20000,
              initialStock: 20,
            },
            {
              skuCode: `PW-SKU-WHT-256-${suffix}`,
              skuName: '白色 256G',
              spec: { 颜色: '白色', 容量: '256G' },
              salePriceCents: 25000,
              initialStock: 20,
            },
          ],
        },
      })
      spuId = aSpu.spu.id
      await apiJson(env.apiUrl, `/api/v1/mall/admin/spus/${spuId}/publish`, {
        method: 'POST',
        token: adminToken,
      })

      // Admin UI: Navigate to /catalog/products and verify SPU is visible
      await page.goto(`${env.adminUrl}/catalog/products`)
      await expect(page.getByText(`PW-SPU-${suffix}`)).toBeVisible()
    }

    // Platform coupon
    const pCpn = await apiJson<{ id: string }>(env.apiUrl, '/api/v1/mall/admin/coupon-templates', {
      method: 'POST',
      token: adminToken,
      body: {
        templateCode: `PW_PLAT_${suffix}`,
        name: '冒烟平台满100减20',
        discountType: 'FIXED_AMOUNT',
        fundingParty: 'PLATFORM',
        platformShareBps: 10000,
        thresholdCents: 10000,
        discountValue: 2000,
        totalQuota: 50,
        perMemberLimit: 5,
        validFrom,
        validTo,
      },
    })

    // Admin UI: Orders & Reconcile views load cleanly
    await page.goto(`${env.adminUrl}/trade/orders`)
    await expect(page.getByTestId('admin-export-orders-csv-btn')).toBeVisible()
    await page.goto(`${env.adminUrl}/ops/reconcile`)
    await expect(page.getByTestId('trigger-reconcile-btn')).toBeVisible()

    // =========================================================================
    // 2. Storefront Browser Journey:
    //    Browse -> SKU Spec Matrix -> Add to Cart -> Multi-Coupon Checkout -> PayView -> OrderDetail
    // =========================================================================
    const buyerMobile = `138${suffix}99`
    await page.goto(`${env.storefrontUrl}/register`)
    await page.getByTestId('reg-mobile').fill(buyerMobile)
    await page.getByTestId('reg-nickname').fill(`PW买家${suffix}`)
    await page.getByTestId('reg-password').fill('BuyerPass123!')
    await page.getByTestId('reg-confirm').fill('BuyerPass123!')
    await page.getByTestId('reg-submit').click()
    await page.waitForURL(`${env.storefrontUrl}/`)

    // Claim coupons in /coupons
    await page.goto(`${env.storefrontUrl}/coupons`)
    await expect(page.getByTestId(`claim-template-btn-${pCpn.id}`)).toBeVisible()
    await page.getByTestId(`claim-template-btn-${pCpn.id}`).click()
    await expect(page.getByTestId('recently-claimed-card')).toBeVisible()

    if (storeCouponCode) {
      await page.getByTestId(`claim-template-btn-${storeCouponCode}`).click()
      await expect(page.getByTestId('recently-claimed-card')).toBeVisible()
    }

    // Browse Home -> click product card
    await page.goto(`${env.storefrontUrl}/`)
    await expect(page.getByTestId(`product-card-${spuId}`)).toBeVisible()
    await page.getByTestId(`product-card-${spuId}`).click()
    await page.waitForURL(`**/products/${spuId}`)

    // SKU Spec Matrix selection: deselect default 黑色/128G, then select 白色 + 256G (¥250.00)
    await expect(page.getByTestId('sku-spec-matrix')).toBeVisible()
    await page.getByTestId('spec-option-容量-128G').click()
    await page.getByTestId('spec-option-颜色-白色').click()
    await page.getByTestId('spec-option-容量-256G').click()
    await expect(page.getByTestId('detail-sku-price')).toContainText('250.00')

    await page.getByTestId('add-to-cart-btn').click()
    await expect(page.getByTestId('cart-badge')).toHaveText('1')

    // Checkout with multi-coupon stacking
    await page.goto(`${env.storefrontUrl}/checkout`)
    await page.getByTestId('addr-province').fill('浙江省')
    await page.getByTestId('addr-city').fill('杭州市')
    await page.getByTestId('addr-district').fill('西湖区')
    await page.getByTestId('addr-detail').fill('文一西路 100 号')
    await page.getByTestId('addr-name').fill('浏览器买家')
    await page.getByTestId('addr-mobile').fill(buyerMobile)

    const platSelect = page.getByTestId('checkout-platform-coupon-select')
    if (await platSelect.isVisible()) {
      const platVal = await platSelect.locator('option:not([value=""])').first().getAttribute('value')
      if (platVal) await platSelect.selectOption(platVal)
    } else {
      const singleSelect = page.getByTestId('checkout-coupon-select')
      const singleVal = await singleSelect.locator('option:not([value=""])').first().getAttribute('value')
      if (singleVal) await singleSelect.selectOption(singleVal)
    }

    if (env.path === 'b2b2c' && merchantId) {
      const storeSelect = page.getByTestId(`checkout-store-coupon-select-${merchantId}`)
      const storeVal = await storeSelect.locator('option:not([value=""])').first().getAttribute('value')
      if (storeVal) await storeSelect.selectOption(storeVal)
      await expect(page.getByTestId('checkout-pay-amount')).toHaveText('¥220.00')
    } else {
      await expect(page.getByTestId('checkout-pay-amount')).toHaveText('¥230.00')
    }

    await page.getByTestId('place-order-btn').click()
    await page.waitForURL('**/pay/**')
    await expect(page.getByTestId('pay-total-amount')).toBeVisible()
    const subOrderEl = page.locator('[data-testid^="pay-suborder-"]').first()
    const subOrderTestId = await subOrderEl.getAttribute('data-testid')
    const orderNo = subOrderTestId!.replace('pay-suborder-', '')

    // Mock Pay Callback in Browser
    await page.getByTestId('mock-pay-secret-input').fill(env.mockPaySecret)
    await page.getByTestId('mock-pay-callback-btn').click()
    await expect(page.getByTestId('pay-success-banner')).toBeVisible()

    // Order Detail View
    await page.goto(`${env.storefrontUrl}/orders/${orderNo}`)
    await expect(page.getByTestId('detail-order-status')).toContainText('已支付/已打款')

    // =========================================================================
    // 3. Merchant Browser Smoke (Path B): Login -> Products -> Ship Order -> Settlements & Withdrawals
    // =========================================================================
    if (env.path === 'b2b2c') {
      await page.goto(`${env.merchantUrl}/login`)
      await page.getByTestId('merchant-login-username').fill('beta_owner')
      await page.getByTestId('merchant-login-password').fill('BetaPass123!')
      await expect(page.getByTestId('merchant-login-submit')).toBeEnabled()
      await page.getByTestId('merchant-login-submit').click()
      await page.waitForURL(`${env.merchantUrl}/`)
      await expect(page.getByTestId('merchant-role-badge')).toBeVisible()

      // Merchant Products View
      await page.goto(`${env.merchantUrl}/products`)
      await expect(page.getByText(`PW-SPU-${suffix}`)).toBeVisible()

      // Merchant Orders View -> Ship the order
      await page.goto(`${env.merchantUrl}/orders`)
      await expect(page.getByText(orderNo)).toBeVisible()
      const orderRow = page.locator('tr', { hasText: orderNo })
      await orderRow.getByRole('button', { name: /拆单发货/ }).click()
      await expect(page.getByTestId('ship-tracking-no')).toBeVisible()
      await page.getByTestId('ship-carrier-code').fill('SF')
      await page.getByTestId('ship-carrier-name').fill('顺丰速运')
      await page.getByTestId('ship-tracking-no').fill(`PW-SF-${suffix}`)
      await page.getByTestId('ship-submit-btn').click()
      await expect(page.getByTestId('ship-submit-btn')).toBeHidden()
      await expect(orderRow).toContainText('已发货')

      // Merchant Settlements & Withdrawals Views load cleanly
      await page.goto(`${env.merchantUrl}/settlements`)
      await expect(page.getByTestId('merchant-export-settlements-csv-btn')).toBeVisible()
      await page.goto(`${env.merchantUrl}/withdrawals`)
      await expect(page.getByRole('heading', { name: /提现/ })).toBeVisible()
    }

    // =========================================================================
    // 4. Pickup Verification Browser Leg (both paths):
    //    enable pickup + store/products/staff via API -> buyer checks out with
    //    store pickup in the browser -> credential card with short code ->
    //    verifier confirms by short code -> buyer order completed.
    // =========================================================================
    const pickupSetting = await apiJson<{ enabled: boolean; version: number }>(
      env.apiUrl, '/api/v1/mall/admin/pickup/settings', { token: adminToken })
    await apiJson(env.apiUrl, '/api/v1/mall/admin/pickup/settings', {
      method: 'PUT',
      token: adminToken,
      body: { enabled: true, version: pickupSetting.version },
    })
    const pickupHours = Array.from({ length: 7 }, (_, i) => ({
      dayOfWeek: i + 1, openTime: '09:00', closeTime: '18:00', closed: false,
    }))
    const pickupStoreBody = {
      storeNo: `PW_STORE_${suffix}`,
      name: `浏览器自提点 ${suffix}`,
      contactName: '店长',
      contactMobile: '13800000000',
      provinceName: '浙江省',
      cityName: '杭州市',
      districtName: '西湖区',
      detailAddress: '文一西路 100 号',
      regionCode: '330106',
      businessHours: pickupHours,
      status: 'ACTIVE',
    }
    let verifyBase: string
    if (env.path === 'b2b2c') {
      const store = await apiJson<{ id: string }>(env.apiUrl, '/api/v1/mall/merchant/pickup/stores', {
        method: 'POST',
        token: mToken,
        body: pickupStoreBody,
      })
      await apiJson(env.apiUrl, `/api/v1/mall/merchant/pickup/stores/${store.id}/products`, {
        method: 'PUT',
        token: mToken,
        body: { spuIds: [spuId] },
      })
      const mMeOp = await apiJson<{ operator: { id: string } }>(env.apiUrl, '/api/v1/mall/merchant/me', {
        token: mToken,
      })
      await apiJson(env.apiUrl, `/api/v1/mall/merchant/pickup/stores/${store.id}/staff`, {
        method: 'POST',
        token: mToken,
        body: {
          staffNo: `PW_STAFF_${suffix}`,
          name: '浏览器核销员',
          mobile: '13800000001',
          roleCode: 'VERIFIER',
          operatorId: mMeOp.operator.id,
        },
      })
      verifyBase = env.merchantUrl
    } else {
      const store = await apiJson<{ id: string }>(env.apiUrl, '/api/v1/mall/admin/pickup/stores', {
        method: 'POST',
        token: adminToken,
        body: pickupStoreBody,
      })
      await apiJson(env.apiUrl, `/api/v1/mall/admin/pickup/stores/${store.id}/products`, {
        method: 'PUT',
        token: adminToken,
        body: { spuIds: [spuId] },
      })
      await apiJson(env.apiUrl, `/api/v1/mall/admin/pickup/stores/${store.id}/staff`, {
        method: 'POST',
        token: adminToken,
        body: {
          staffNo: `PW_STAFF_${suffix}`,
          name: '浏览器核销员',
          mobile: '13800000001',
          roleCode: 'VERIFIER',
          operatorId: '1',
        },
      })
      verifyBase = env.adminUrl
    }

    // Buyer adds another SKU to cart and switches checkout to store pickup.
    // Fresh navigation leaves the default spec selection (黑色/128G) in place;
    // do not click a single spec option or the matrix may select a non-existent combination.
    await page.goto(`${env.storefrontUrl}/products/${spuId}`)
    await page.getByTestId('add-to-cart-btn').click()
    await expect(page.getByTestId('cart-badge')).toHaveText('1')
    await page.goto(`${env.storefrontUrl}/checkout`)
    await page.getByTestId('checkout-fulfillment-pickup').click()
    await expect(page.getByTestId('checkout-pickup-stores-card')).toBeVisible()
    await page.getByTestId('place-order-btn').click()
    await page.waitForURL('**/pay/**')
    const pickupSubOrder = page.locator('[data-testid^="pay-suborder-"]').first()
    const pickupOrderNo = (await pickupSubOrder.getAttribute('data-testid'))!.replace('pay-suborder-', '')
    await page.getByTestId('mock-pay-secret-input').fill(env.mockPaySecret)
    await page.getByTestId('mock-pay-callback-btn').click()
    await expect(page.getByTestId('pay-success-banner')).toBeVisible()

    // Buyer order detail shows the pickup credential card with a 6-digit short code.
    await page.goto(`${env.storefrontUrl}/orders/${pickupOrderNo}`)
    await expect(page.getByTestId('pickup-credential-card')).toBeVisible()
    const shortCode = (await page.getByTestId('pickup-short-code').textContent())!.trim()
    expect(shortCode).toMatch(/^\d{6}$/)

    // Verifier confirms by short code on the admin (b2c) / merchant (b2b2c) verify page.
    const realm = env.path === 'b2b2c' ? 'merchant' : 'admin'
    await page.goto(`${verifyBase}/pickup/verify`)
    await page.getByTestId(`${realm}-verify-code`).fill(shortCode)
    await page.getByTestId(`${realm}-verify-lookup-btn`).click()
    await expect(page.getByTestId(`${realm}-verify-preview`)).toContainText(pickupOrderNo)
    await page.getByTestId(`${realm}-verify-confirm-btn`).click()
    await expect(page.getByTestId(`${realm}-verify-success`)).toContainText(pickupOrderNo)

    // Buyer order is completed and no longer exposes a credential.
    await page.goto(`${env.storefrontUrl}/orders/${pickupOrderNo}`)
    await expect(page.getByTestId('detail-order-status')).toContainText('已完成')
    await expect(page.getByTestId('pickup-credential-card')).toHaveCount(0)

    guard.assertClean()
  })
})
