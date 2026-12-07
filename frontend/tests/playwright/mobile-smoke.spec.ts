import { expect, test, type Page } from '@playwright/test'

interface SmokeEnv {
  path: 'b2c' | 'b2b2c'
  apiUrl: string
  storefrontUrl: string
  adminUsername: string
  adminPassword: string
}

function getSmokeEnv(): SmokeEnv {
  const path = (process.env.E2E_PATH || 'b2c') as 'b2c' | 'b2b2c'
  const apiUrl = process.env.E2E_API_URL
  const storefrontUrl = process.env.E2E_STOREFRONT_URL
  const adminUsername = process.env.E2E_ADMIN_USERNAME || 'admin'
  const adminPassword = process.env.E2E_ADMIN_PASSWORD

  if (!apiUrl || !storefrontUrl || !adminPassword) {
    throw new Error('Missing required E2E_* environment variables. Run via scripts/e2e-full-stack.sh.')
  }

  return { path, apiUrl, storefrontUrl, adminUsername, adminPassword }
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
  const parsed = text ? JSON.parse(text) : {}
  if (!res.ok) {
    throw new Error(`API ${opts.method ?? 'GET'} ${path} failed (${res.status}): ${text}`)
  }
  const envelope = parsed as { data?: T }
  return (envelope.data !== undefined ? envelope.data : parsed) as T
}

test.describe('Storefront Mobile H5 Viewport (390x844) Smoke Suite', () => {
  test.use({ viewport: { width: 390, height: 844 } })

  test('browse -> SKU drawer add to cart -> mobile checkout -> inviteCode pass-through & auto-bind', async ({ page }) => {
    const env = getSmokeEnv()
    const guard = attachBrowserErrorGuards(page)
    const suffix = Date.now().toString().slice(-6)

    // 1) Seed Referrer member and obtain their inviteCode
    const refMobile = `137${suffix.padStart(8, '0').slice(-8)}`
    await apiJson(env.apiUrl, '/api/v1/mall/auth/register', {
      method: 'POST',
      body: { mobile: refMobile, password: 'RefPass123!', nickname: `MobileRef_${suffix}`, channel: 'H5' },
    })
    const refLogin = await apiJson<{ accessToken: string }>(env.apiUrl, '/api/v1/mall/auth/login', {
      method: 'POST',
      body: { mobile: refMobile, password: 'RefPass123!', channel: 'H5' },
    })
    const refProfile = await apiJson<{ inviteCode: string }>(env.apiUrl, '/api/v1/mall/distribution/me', {
      token: refLogin.accessToken,
    })
    expect(refProfile.inviteCode).toBeTruthy()

    // 2) Seed Category & Multi-spec SPU via Admin / Merchant API
    const adminLogin = await apiJson<{ accessToken: string }>(env.apiUrl, '/api/v1/auth/login', {
      method: 'POST',
      body: { username: env.adminUsername, password: env.adminPassword },
    })
    const adminToken = adminLogin.accessToken

    const cat = await apiJson<{ id: string }>(env.apiUrl, '/api/v1/mall/admin/categories', {
      method: 'POST',
      token: adminToken,
      body: { categoryCode: `M5_CAT_${suffix}`, name: `H5分类${suffix}`, sortOrder: 11 },
    })

    let spuId = ''
    if (env.path === 'b2b2c') {
      const mLogin = await apiJson<{ accessToken: string }>(env.apiUrl, '/api/v1/mall/merchant/auth/login', {
        method: 'POST',
        body: { username: 'beta_owner', password: 'BetaPass123!' },
      })
      const mShip = await apiJson<{ id: string }>(env.apiUrl, '/api/v1/mall/merchant/shipping-templates', {
        method: 'POST',
        token: mLogin.accessToken,
        body: {
          templateCode: `M5_MSHIP_${suffix}`,
          name: 'H5商户包邮',
          chargeType: 'FREE',
          freeThresholdCents: 0,
          rules: [{ regionCode: 'DEFAULT', firstUnit: 1, firstFeeCents: 0, extraUnit: 1, extraFeeCents: 0 }],
        },
      })
      const mSpu = await apiJson<{ spu: { id: string } }>(env.apiUrl, '/api/v1/mall/merchant/spus', {
        method: 'POST',
        token: mLogin.accessToken,
        body: {
          spuCode: `M5-SPU-${suffix}`,
          title: `H5 移动端旗舰耳机 ${suffix}`,
          categoryId: cat.id,
          shippingTemplateId: mShip.id,
          skus: [
            {
              skuCode: `M5-SKU-A-${suffix}`,
              skuName: '曜石黑 标准版',
              spec: { 颜色: '曜石黑', 版本: '标准版' },
              salePriceCents: 19900,
              initialStock: 10,
            },
            {
              skuCode: `M5-SKU-B-${suffix}`,
              skuName: '极光白 降噪版',
              spec: { 颜色: '极光白', 版本: '降噪版' },
              salePriceCents: 29900,
              initialStock: 10,
            },
          ],
        },
      })
      spuId = mSpu.spu.id
      await apiJson(env.apiUrl, `/api/v1/mall/merchant/spus/${spuId}/publish`, {
        method: 'POST',
        token: mLogin.accessToken,
      })
      await apiJson(env.apiUrl, `/api/v1/mall/admin/spus/${spuId}/audit`, {
        method: 'POST',
        token: adminToken,
        body: { decision: 'APPROVED', autoOnSale: true },
      })
    } else {
      const b2cShip = await apiJson<{ id: string }>(env.apiUrl, '/api/v1/mall/admin/shipping-templates', {
        method: 'POST',
        token: adminToken,
        body: {
          templateCode: `M5_ASHIP_${suffix}`,
          name: 'H5自营包邮',
          chargeType: 'FREE',
          freeThresholdCents: 0,
          rules: [{ regionCode: 'DEFAULT', firstUnit: 1, firstFeeCents: 0, extraUnit: 1, extraFeeCents: 0 }],
        },
      })
      const b2cSpu = await apiJson<{ spu: { id: string } }>(env.apiUrl, '/api/v1/mall/admin/spus', {
        method: 'POST',
        token: adminToken,
        body: {
          spuCode: `M5-SPU-${suffix}`,
          title: `H5 移动端旗舰耳机 ${suffix}`,
          categoryId: cat.id,
          shippingTemplateId: b2cShip.id,
          skus: [
            {
              skuCode: `M5-SKU-A-${suffix}`,
              skuName: '曜石黑 标准版',
              spec: { 颜色: '曜石黑', 版本: '标准版' },
              salePriceCents: 19900,
              initialStock: 10,
            },
            {
              skuCode: `M5-SKU-B-${suffix}`,
              skuName: '极光白 降噪版',
              spec: { 颜色: '极光白', 版本: '降噪版' },
              salePriceCents: 29900,
              initialStock: 10,
            },
          ],
        },
      })
      spuId = b2cSpu.spu.id
      await apiJson(env.apiUrl, `/api/v1/mall/admin/spus/${spuId}/publish`, {
        method: 'POST',
        token: adminToken,
      })
    }

    // 3) Land on Storefront with ?inviteCode=... on 390x844 mobile viewport
    await page.goto(`${env.storefrontUrl}/?inviteCode=${encodeURIComponent(refProfile.inviteCode)}`)
    await expect(page.getByTestId('mobile-bottom-tabbar')).toBeVisible()
    await expect(page.getByTestId('mobile-tab-home')).toBeVisible()
    await expect(page.getByTestId('mobile-tab-category')).toBeVisible()
    await expect(page.getByTestId('mobile-tab-seckill')).toBeVisible()
    await expect(page.getByTestId('mobile-tab-cart')).toBeVisible()
    await expect(page.getByTestId('mobile-tab-mine')).toBeVisible()

    // Verify inviteCode captured in localStorage
    const captured = await page.evaluate(() => window.localStorage.getItem('lm_pending_invite_code'))
    expect(captured).toBe(refProfile.inviteCode)

    // 4) Register new Buyer via UI -> auto-binds referrer inviteCode
    const buyerMobile = `136${suffix.padStart(8, '0').slice(-8)}`
    await page.getByTestId('mobile-tab-mine').click()
    await expect(page.getByTestId('mine-view')).toBeVisible()
    await page.getByTestId('mine-register-btn').click()
    await page.getByTestId('reg-mobile').fill(buyerMobile)
    await page.getByTestId('reg-nickname').fill(`H5Buyer_${suffix}`)
    await page.getByTestId('reg-password').fill('BuyerPass123!')
    await page.getByTestId('reg-confirm').fill('BuyerPass123!')
    await page.getByTestId('reg-submit').click()
    await page.waitForURL(`${env.storefrontUrl}/`)

    // 5) Browse product detail -> open bottom SKU drawer -> select SKU -> add to cart
    await page.goto(`${env.storefrontUrl}/products/${spuId}`)
    await expect(page.getByTestId('mobile-bottom-tabbar')).toBeHidden()
    await expect(page.getByTestId('mobile-product-action-bar')).toBeVisible()

    await page.getByTestId('mobile-bar-add-cart').click()
    await expect(page.getByTestId('mobile-sku-drawer')).toBeVisible()
    await page.getByTestId('mobile-sku-drawer').getByTestId('spec-option-版本-标准版').click()
    await page.getByTestId('mobile-sku-drawer').getByTestId('spec-option-颜色-极光白').click()
    await page.getByTestId('mobile-sku-drawer').getByTestId('spec-option-版本-降噪版').click()
    await page.getByTestId('mobile-drawer-add-cart').click()
    await expect(page.getByTestId('mobile-sku-drawer')).toBeHidden()

    // 6) Navigate to cart -> checkout -> mobile sticky submit order
    await page.getByTestId('mobile-bar-cart').click()
    await page.waitForURL('**/cart')
    await page.getByTestId('cart-checkout-btn').click()
    await page.waitForURL('**/checkout')

    await expect(page.getByTestId('mobile-checkout-bar')).toBeVisible()
    await page.getByTestId('mobile-open-coupon-drawer').click()
    await expect(page.getByTestId('mobile-coupon-drawer')).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(page.getByTestId('mobile-coupon-drawer')).toBeHidden()

    await page.getByTestId('mobile-place-order-btn').click()
    await page.waitForURL('**/pay/**')

    // 7) Verify distribution referrer was auto-bound from inviteCode
    await page.goto(`${env.storefrontUrl}/distribution`)
    await expect(page.getByTestId('distribution-share-card')).toBeVisible()
    await expect(page.getByText('已绑定一级推荐人')).toBeVisible()

    guard.assertClean()
  })
})
