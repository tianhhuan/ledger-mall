import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createRealmTokenStore, type StorageLike } from '@ledgermall/api'
import {
  createMerchantApi,
  type MerchantMeResponse,
  type MerchantRole,
  type SystemModule,
} from '@merchant/api/merchantClient'
import { createMerchantRouter, createTestRouterHistory } from '@merchant/router'
import { filterMerchantNavigation, MERCHANT_NAVIGATION } from '@merchant/router/navigation'
import { configureMerchantApi, useMerchantAuthStore } from '@merchant/stores/auth'
import OnboardingView from '@merchant/views/onboarding/OnboardingView.vue'
import OverviewView from '@merchant/views/overview/OverviewView.vue'
import WithdrawalsView from '@merchant/views/withdrawals/WithdrawalsView.vue'
import MerchantAfterSalesView from '@merchant/views/after-sales/AfterSalesView.vue'
import MerchantProductsView from '@merchant/views/products/ProductsView.vue'
import MerchantOrdersView from '@merchant/views/orders/OrdersView.vue'
import MerchantCouponsView from '@merchant/views/coupons/CouponsView.vue'
import MerchantShippingTemplatesView from '@merchant/views/shipping/ShippingTemplatesView.vue'

function createMemoryStorage(): StorageLike {
  const store = new Map<string, string>()
  return {
    get length() {
      return store.size
    },
    key(index: number) {
      return Array.from(store.keys())[index] ?? null
    },
    getItem(key: string) {
      return store.get(key) ?? null
    },
    setItem(key: string, value: string) {
      store.set(key, value)
    },
    removeItem(key: string) {
      store.delete(key)
    },
  }
}

const b2cModules: SystemModule[] = [
  { key: 'core', name: 'Core', version: '1.8.0', description: '', enabled: true, builtin: true, enableFlag: null, dependencies: [] },
  { key: 'mall', name: 'Mall Core', version: '0.1.0', description: '', enabled: true, builtin: false, enableFlag: null, dependencies: ['core'] },
  { key: 'mall-b2c', name: 'Mall B2C', version: '0.1.0', description: '', enabled: true, builtin: false, enableFlag: null, dependencies: ['mall'] },
]

const b2b2cModules: SystemModule[] = [
  { key: 'core', name: 'Core', version: '1.8.0', description: '', enabled: true, builtin: true, enableFlag: null, dependencies: [] },
  { key: 'mall', name: 'Mall Core', version: '0.1.0', description: '', enabled: true, builtin: false, enableFlag: null, dependencies: ['core'] },
  { key: 'mall-b2b2c', name: 'Mall B2B2C', version: '0.1.0', description: '', enabled: true, builtin: false, enableFlag: null, dependencies: ['mall'] },
]

function makeMe(roleCode: MerchantRole): MerchantMeResponse {
  return {
    operator: {
      id: '3001',
      tenantId: 'default',
      operatorNo: 'MOP-3001',
      merchantId: '2001',
      username: `user_${roleCode.toLowerCase()}`,
      displayName: `${roleCode} User`,
      mobile: '13800138000',
      roleCode,
      status: 'ACTIVE',
      tokenVersion: 1,
      version: 1,
      createdAt: '2026-01-01T00:00:00.000Z',
      updatedAt: '2026-01-01T00:00:00.000Z',
    },
    merchant: {
      merchantId: '2001',
      tenantId: 'default',
      merchantCode: 'MCH_ALPHA',
      merchantName: '阿尔法严选店',
      merchantType: 'THIRD_PARTY',
      status: 'ACTIVE',
      operateStatus: 'ACTIVE',
      contactName: '张老板',
      contactMobile: '13811112222',
      settlementBankName: '招商银行杭州分行',
      settlementBankAccountHolder: '阿尔法清算户',
      settlementBankAccountMasked: '6222 **** **** 0123',
      defaultCommissionBps: 800,
      minWithdrawCents: 100,
      version: 1,
      createdAt: '2026-01-01T00:00:00.000Z',
      updatedAt: '2026-01-01T00:00:00.000Z',
      settlementBalance: {
        totalBalanceCents: 18032,
        frozenBalanceCents: 6000,
        availableBalanceCents: 12032,
      },
    },
  }
}

describe('Merchant Portal role guards, B2C isolation, 401 eviction, onboarding & withdrawals', () => {
  it('filters navigation and enforces three-role route guard matrix with zero unauthorized API calls', async () => {
    expect(
      filterMerchantNavigation(MERCHANT_NAVIGATION, 'OWNER').flatMap((g) => g.items.map((i) => i.path)),
    ).toEqual([
      '/',
      '/analytics',
      '/operators',
      '/products',
      '/shipping-templates',
      '/coupons',
      '/group-buy',
      '/pickup',
      '/pickup/verify',
      '/orders',
      '/after-sales',
      '/invoices',
      '/shop-layout',
      '/reviews',
      '/settlements',
      '/payout-accounts',
      '/withdrawals',
    ])

    expect(
      filterMerchantNavigation(MERCHANT_NAVIGATION, 'OPERATOR').flatMap((g) => g.items.map((i) => i.path)),
    ).toEqual(['/', '/analytics', '/products', '/shipping-templates', '/coupons', '/group-buy', '/pickup', '/pickup/verify', '/orders', '/after-sales', '/invoices', '/shop-layout', '/reviews'])

    expect(
      filterMerchantNavigation(MERCHANT_NAVIGATION, 'FINANCE').flatMap((g) => g.items.map((i) => i.path)),
    ).toEqual(['/', '/analytics', '/settlements', '/payout-accounts', '/withdrawals'])

    const roleMatrix: Array<{
      role: MerchantRole
      allowed: string[]
      forbidden: string[]
    }> = [
      {
        role: 'OWNER',
        allowed: [
          '/',
          '/analytics',
          '/operators',
          '/products',
          '/shipping-templates',
          '/coupons',
          '/group-buy',
          '/pickup',
          '/pickup/verify',
          '/orders',
          '/after-sales',
          '/invoices',
          '/reviews',
          '/settlements',
          '/payout-accounts',
          '/withdrawals',
        ],
        forbidden: [],
      },
      {
        role: 'OPERATOR',
        allowed: ['/', '/analytics', '/products', '/shipping-templates', '/coupons', '/group-buy', '/pickup', '/pickup/verify', '/orders', '/after-sales', '/invoices', '/shop-layout', '/reviews'],
        forbidden: ['/operators', '/settlements', '/payout-accounts', '/withdrawals'],
      },
      {
        role: 'FINANCE',
        allowed: ['/', '/analytics', '/settlements', '/payout-accounts', '/withdrawals'],
        forbidden: ['/operators', '/products', '/shipping-templates', '/coupons', '/group-buy', '/pickup', '/pickup/verify', '/orders', '/after-sales', '/invoices'],
      },
    ]

    for (const entry of roleMatrix) {
      const fetchSpy = vi.fn<typeof fetch>(async (input) => {
        const url = typeof input === 'string' ? input : (input as Request).url
        if (url.endsWith('/api/v1/system/modules')) {
          return new Response(JSON.stringify({ items: b2b2cModules }), {
            status: 200,
            headers: { 'Content-Type': 'application/json' },
          })
        }
        if (url.endsWith('/api/v1/mall/merchant/me')) {
          return new Response(JSON.stringify(makeMe(entry.role)), {
            status: 200,
            headers: { 'Content-Type': 'application/json' },
          })
        }
        throw new Error(`Unexpected API call for ${entry.role}: ${url}`)
      })

      const pinia = createPinia()
      setActivePinia(pinia)
      const api = createMerchantApi({
        baseUrl: 'http://localhost',
        storage: createMemoryStorage(),
        fetch: fetchSpy,
      })
      api.tokenStore.setSession({ accessToken: `tok-${entry.role}` })
      configureMerchantApi(api)

      const router = createMerchantRouter(pinia, { history: createTestRouterHistory() })
      for (const target of entry.forbidden) {
        await router.push(target)
        await router.isReady()
        expect(router.currentRoute.value.path).toBe('/403-role-forbidden')
      }
      for (const target of entry.allowed) {
        await router.push(target)
        await router.isReady()
        expect(router.currentRoute.value.path).toBe(target)
      }

      const calledUrls = fetchSpy.mock.calls.map(([input]) =>
        typeof input === 'string' ? input : (input as Request).url,
      )
      expect(
        calledUrls.some(
          (u) =>
            u.includes('/operators') ||
            u.includes('/spus') ||
            u.includes('/orders') ||
            u.includes('/settlements') ||
            u.includes('/withdrawals'),
        ),
      ).toBe(false)
    }
  })

  it('redirects all routes to /service-unavailable in B2C mode with 0 merchant/onboarding requests', async () => {
    const fetchSpy = vi.fn<typeof fetch>(async (input) => {
      const url = typeof input === 'string' ? input : (input as Request).url
      if (url.endsWith('/api/v1/system/modules')) {
        return new Response(JSON.stringify({ items: b2cModules }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }
      throw new Error(`Unexpected request in B2C mode: ${url}`)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createMerchantApi({
      baseUrl: 'http://localhost',
      storage: createMemoryStorage(),
      fetch: fetchSpy,
    })
    configureMerchantApi(api)

    const router = createMerchantRouter(pinia, { history: createTestRouterHistory() })
    for (const target of ['/', '/login', '/onboarding', '/products', '/withdrawals']) {
      await router.push(target)
      await router.isReady()
      expect(router.currentRoute.value.path).toBe('/service-unavailable')
    }

    const calledUrls = fetchSpy.mock.calls.map(([input]) =>
      typeof input === 'string' ? input : (input as Request).url,
    )
    expect(calledUrls).toEqual(['http://localhost/api/v1/system/modules'])
    expect(
      calledUrls.some(
        (u) => u.includes('/api/v1/mall/merchant/') || u.includes('/api/v1/mall/b2b2c/onboarding'),
      ),
    ).toBe(false)
  })

  it('evicts ONLY lm_merchant_ on 401 kickout without touching lm_admin_ or lm_member_', async () => {
    const sharedStorage = createMemoryStorage()
    const adminStore = createRealmTokenStore('admin', sharedStorage)
    const memberStore = createRealmTokenStore('member', sharedStorage)
    adminStore.setSession({ accessToken: 'admin-alive-jwt', sessionId: 'a1' })
    memberStore.setSession({ accessToken: 'member-alive-jwt', sessionId: 'm1' })

    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const url = typeof input === 'string' ? input : (input as Request).url
      if (url.endsWith('/api/v1/system/modules')) {
        return new Response(JSON.stringify({ items: b2b2cModules }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }
      if (url.endsWith('/api/v1/mall/merchant/me')) {
        return new Response(
          JSON.stringify({
            status: 401,
            errorCode: 'MALL_MERCHANT_TOKEN_INVALID',
            message: 'Operator session revoked',
          }),
          { status: 401, headers: { 'Content-Type': 'application/json' } },
        )
      }
      throw new Error(`Unexpected URL: ${url}`)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    let authStore!: ReturnType<typeof useMerchantAuthStore>
    const api = createMerchantApi({
      baseUrl: 'http://localhost',
      storage: sharedStorage,
      fetch: fetchMock,
      onUnauthorized: () => authStore.handleUnauthorized(),
    })
    api.tokenStore.setSession({ accessToken: 'revoked-merchant-jwt' })
    configureMerchantApi(api)
    authStore = useMerchantAuthStore(pinia)

    const router = createMerchantRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/products')
    await router.isReady()

    expect(router.currentRoute.value.path).toBe('/login')
    expect(api.tokenStore.getAccessToken()).toBeNull()
    expect(authStore.isAuthenticated).toBe(false)
    expect(authStore.kickedMessage).toContain('会话已失效')
    expect(adminStore.getAccessToken()).toBe('admin-alive-jwt')
    expect(memberStore.getAccessToken()).toBe('member-alive-jwt')
  })

  it('hides ledger balance card for OPERATOR on OverviewView and shows it for FINANCE', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createMerchantApi({
      baseUrl: 'http://localhost',
      storage: createMemoryStorage(),
    })
    configureMerchantApi(api)
    const auth = useMerchantAuthStore(pinia)

    const opMe = makeMe('OPERATOR')
    auth.operator = opMe.operator
    auth.merchant = opMe.merchant
    auth.bootstrapped = true

    const opWrapper = mount(OverviewView, {
      global: {
        plugins: [pinia],
        stubs: { RouterLink: { template: '<a><slot /></a>' } },
      },
    })
    expect(opWrapper.find('[data-testid="overview-ledger-card"]').exists()).toBe(false)
    expect(opWrapper.find('[data-testid="quick-card-products"]').exists()).toBe(true)

    const finMe = makeMe('FINANCE')
    auth.operator = finMe.operator
    auth.merchant = finMe.merchant
    const finWrapper = mount(OverviewView, {
      global: {
        plugins: [pinia],
        stubs: { RouterLink: { template: '<a><slot /></a>' } },
      },
    })
    expect(finWrapper.find('[data-testid="overview-ledger-card"]').exists()).toBe(true)
    expect(finWrapper.find('[data-testid="overview-available-balance"]').text()).toContain('120.32')
    expect(finWrapper.find('[data-testid="overview-frozen-balance"]').text()).toContain('60.00')
  })

  it('renders PAYOUT_FAILED lock banner and 409 INSUFFICIENT_BALANCE error in WithdrawalsView', async () => {
    const meFin = makeMe('FINANCE')
    const wdFailed = {
      withdrawal: {
        id: '88',
        tenantId: 'default',
        withdrawalNo: 'MWD-FAIL-1',
        idempotencyKey: 'wd-k-1',
        merchantId: '2001',
        settlementNo: 'STL-1',
        amountCents: 6000,
        currency: 'CNY',
        bankName: '招商银行杭州分行',
        bankAccountHolder: '阿尔法清算户',
        bankAccountMasked: '6222 **** **** 0123',
        status: 'PAYOUT_FAILED',
        ledgerHoldId: 'HOLD-88',
        failedReason: 'BANK_CHANNEL_TIMEOUT',
        appliedBy: '3001',
        version: 2,
        createdAt: '2026-01-01T00:00:00.000Z',
        updatedAt: '2026-01-01T00:00:00.000Z',
      },
      logs: [],
      idempotentReplay: false,
    }

    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const req = input as Request
      const url = req.url
      if (url.endsWith('/api/v1/mall/merchant/me')) {
        return new Response(JSON.stringify(meFin), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }
      if (url.includes('/api/v1/mall/merchant/withdrawals') && req.method === 'GET') {
        return new Response(
          JSON.stringify({ items: [wdFailed], total: 1, page: 1, pageSize: 20 }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/merchant/settlements')) {
        return new Response(
          JSON.stringify({ items: [], total: 0, page: 1, pageSize: 50 }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/merchant/debt')) {
        return new Response(
          JSON.stringify({
            merchantId: '2001',
            debtBalanceCents: 0,
            payableAvailableCents: 12032,
            logs: { items: [], total: 0, page: 1, pageSize: 10 },
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.endsWith('/api/v1/mall/merchant/withdrawals') && req.method === 'POST') {
        return new Response(
          JSON.stringify({
            status: 409,
            errorCode: 'MALL_INSUFFICIENT_BALANCE',
            message: 'Insufficient available settlement balance',
          }),
          { status: 409, headers: { 'Content-Type': 'application/json' } },
        )
      }
      throw new Error(`Unexpected URL: ${url}`)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createMerchantApi({
      baseUrl: 'http://localhost',
      storage: createMemoryStorage(),
      fetch: fetchMock,
    })
    api.tokenStore.setSession({ accessToken: 'fin-jwt' })
    configureMerchantApi(api)
    const auth = useMerchantAuthStore(pinia)
    auth.operator = meFin.operator
    auth.merchant = meFin.merchant
    auth.bootstrapped = true

    const wrapper = mount(WithdrawalsView, {
      global: {
        plugins: [pinia],
        stubs: { DialogPortal: { template: '<div><slot /></div>' } },
      },
    })
    await flushPromises()

    expect(wrapper.find('[data-testid="payout-failed-global-banner"]').text()).toContain(
      '打款通道异常，对应资金仍安全锁定在账本 Hold 中以防重复扣款',
    )
    expect(wrapper.find('[data-testid="wd-available-balance"]').text()).toContain('120.32')
    expect(wrapper.find('[data-testid="wd-frozen-balance"]').text()).toContain('60.00')

    await wrapper.find('[data-testid="open-apply-withdrawal-btn"]').trigger('click')
    await wrapper.find('#wd-amount-input').setValue('999.00')
    await wrapper.find('[data-testid="wd-submit-btn"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-testid="wd-error-alert"]').text()).toContain('409')
    expect(wrapper.find('[data-testid="wd-error-alert"]').text()).toContain('MALL_INSUFFICIENT_BALANCE')
  })

  it('renders merchant debt card, warning banner, debt logs, and 409 MALL_MERCHANT_DEBT_OUTSTANDING block', async () => {
    const meFin = makeMe('FINANCE')
    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const req = input as Request
      const url = req.url
      if (url.endsWith('/api/v1/mall/merchant/me')) {
        return new Response(JSON.stringify(meFin), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }
      if (url.includes('/api/v1/mall/merchant/withdrawals') && req.method === 'GET') {
        return new Response(
          JSON.stringify({ items: [], total: 0, page: 1, pageSize: 20 }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/merchant/settlements')) {
        return new Response(
          JSON.stringify({ items: [], total: 0, page: 1, pageSize: 50 }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/merchant/debt')) {
        return new Response(
          JSON.stringify({
            merchantId: '2001',
            debtBalanceCents: 4300,
            payableAvailableCents: 0,
            logs: {
              items: [
                {
                  id: '2',
                  tenantId: 'default',
                  merchantId: '2001',
                  changeType: 'SETTLEMENT_AUTO_OFFSET',
                  deltaCents: -5700,
                  balanceAfterCents: 4300,
                  refType: 'ORDER',
                  refNo: 'ORD-2',
                  idempotencyKey: 'DEBT_OFFSET:ORD-2',
                  remark: 'Auto offset',
                  createdAt: '2026-01-02T00:00:00.000Z',
                },
                {
                  id: '1',
                  tenantId: 'default',
                  merchantId: '2001',
                  changeType: 'ARBITRATION_ADVANCE',
                  deltaCents: 10000,
                  balanceAfterCents: 10000,
                  refType: 'AFTER_SALE',
                  refNo: 'AS-1',
                  idempotencyKey: 'DEBT_ADVANCE:AS-1',
                  remark: 'Arbitration advance',
                  createdAt: '2026-01-01T00:00:00.000Z',
                },
              ],
              total: 2,
              page: 1,
              pageSize: 10,
            },
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.endsWith('/api/v1/mall/merchant/withdrawals') && req.method === 'POST') {
        return new Response(
          JSON.stringify({
            status: 409,
            errorCode: 'MALL_MERCHANT_DEBT_OUTSTANDING',
            message: 'Merchant 2001 has outstanding clawback debt of 4300 cents',
          }),
          { status: 409, headers: { 'Content-Type': 'application/json' } },
        )
      }
      throw new Error(`Unexpected URL: ${url}`)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createMerchantApi({
      baseUrl: 'http://localhost',
      storage: createMemoryStorage(),
      fetch: fetchMock,
    })
    api.tokenStore.setSession({ accessToken: 'fin-jwt' })
    configureMerchantApi(api)
    const auth = useMerchantAuthStore(pinia)
    auth.operator = meFin.operator
    auth.merchant = meFin.merchant
    auth.bootstrapped = true

    const wrapper = mount(WithdrawalsView, {
      global: {
        plugins: [pinia],
        stubs: { DialogPortal: { template: '<div><slot /></div>' } },
      },
    })
    await flushPromises()

    expect(wrapper.find('[data-testid="wd-debt-balance"]').text()).toContain('43.00')
    expect(wrapper.find('[data-testid="merchant-debt-warning-banner"]').text()).toContain(
      '当前存在平台仲裁垫付欠款',
    )
    expect(wrapper.find('[data-testid="merchant-debt-logs-card"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="merchant-debt-log-2"]').text()).toContain('ORD-2')

    await wrapper.find('[data-testid="open-apply-withdrawal-btn"]').trigger('click')
    await wrapper.find('#wd-amount-input').setValue('100.00')
    await wrapper.find('[data-testid="wd-submit-btn"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-testid="wd-error-alert"]').text()).toContain('MALL_MERCHANT_DEBT_OUTSTANDING')
    expect(wrapper.find('[data-testid="wd-error-alert"]').text()).toContain('清零前暂停提现')
  })

  it('displays only masked bank account and idempotentReplay badge on OnboardingView', async () => {
    let submitCount = 0
    const plainCard = '6222021234567890123'
    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const req = input as Request
      if (req.url.endsWith('/api/v1/mall/b2b2c/onboarding/applications')) {
        submitCount += 1
        const body = JSON.parse(await req.text()) as { idempotencyKey: string }
        return new Response(
          JSON.stringify({
            application: {
              id: '501',
              tenantId: 'default',
              applicationNo: 'MAP-2026-001',
              idempotencyKey: body.idempotencyKey,
              merchantCode: 'MCH_ALPHA',
              merchantName: '阿尔法严选店',
              businessLicenseNo: 'LIC-001',
              contactName: '张老板',
              contactMobile: '13811112222',
              settlementBankName: '招商银行杭州分行',
              settlementBankAccountHolder: '阿尔法清算户',
              settlementBankAccountMasked: '6222 **** **** 0123',
              ownerUsername: 'alpha_owner',
              requestedCommissionBps: 600,
              status: 'SUBMITTED',
              version: 1,
              createdAt: '2026-01-01T00:00:00.000Z',
              updatedAt: '2026-01-01T00:00:00.000Z',
            },
            idempotentReplay: submitCount > 1,
          }),
          { status: 201, headers: { 'Content-Type': 'application/json' } },
        )
      }
      throw new Error(`Unexpected URL: ${req.url}`)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createMerchantApi({
      baseUrl: 'http://localhost',
      storage: createMemoryStorage(),
      fetch: fetchMock,
    })
    configureMerchantApi(api)

    const wrapper = mount(OnboardingView, {
      global: {
        plugins: [pinia],
        stubs: { RouterLink: { template: '<a><slot /></a>' } },
      },
    })

    await wrapper.find('[data-testid="ob-merchant-code"]').setValue('MCH_ALPHA')
    await wrapper.find('[data-testid="ob-merchant-name"]').setValue('阿尔法严选店')
    await wrapper.find('[data-testid="ob-license-no"]').setValue('LIC-001')
    await wrapper.find('[data-testid="ob-contact-name"]').setValue('张老板')
    await wrapper.find('[data-testid="ob-contact-mobile"]').setValue('13811112222')
    await wrapper.find('[data-testid="ob-bank-name"]').setValue('招商银行杭州分行')
    await wrapper.find('[data-testid="ob-bank-holder"]').setValue('阿尔法清算户')
    await wrapper.find('[data-testid="ob-bank-no"]').setValue(plainCard)
    await wrapper.find('[data-testid="ob-owner-username"]').setValue('alpha_owner')
    await wrapper.find('[data-testid="ob-owner-password"]').setValue('AlphaPass123!')

    await wrapper.find('[data-testid="ob-submit-btn"]').trigger('click')
    await flushPromises()

    const receipt = wrapper.find('[data-testid="onboarding-receipt-card"]')
    expect(receipt.exists()).toBe(true)
    expect(receipt.find('[data-testid="onboarding-receipt-masked-bank"]').text()).toBe('6222 **** **** 0123')
    expect(receipt.text()).not.toContain(plainCard)
    expect(receipt.text()).not.toContain('v1:')
    expect(receipt.find('[data-testid="onboarding-replay-badge"]').exists()).toBe(false)

    // Replay with same idempotencyKey
    await wrapper.find('[data-testid="ob-submit-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="onboarding-replay-badge"]').exists()).toBe(true)
  })

  it('lists merchant after-sales, handles 409 insufficient balance on approve, and retries REFUNDING', async () => {
    const meOp = makeMe('OPERATOR')
    const baseAsReviewing = {
      id: '101',
      tenantId: 'default',
      afterSaleNo: 'AS-MCH-101',
      idempotencyKey: 'idem-101',
      orderId: '501',
      orderNo: 'ORD-501',
      payOrderNo: 'PAY-501',
      memberId: '88',
      merchantId: '2001',
      afterSaleType: 'REFUND_ONLY',
      status: 'MERCHANT_REVIEWING',
      reasonCode: 'DONT_WANT',
      orderSettledSnapshot: true,
      refundGoodsCents: 15000,
      refundShippingCents: 0,
      refundBuyerCents: 15000,
      refundPlatformPromoCents: 0,
      refundMerchantPromoCents: 0,
      refundCommissionCents: 0,
      restockOnRefund: true,
      version: 1,
      createdAt: '2026-01-01T00:00:00.000Z',
      updatedAt: '2026-01-01T00:00:00.000Z',
    }
    const baseAsRefunding = {
      ...baseAsReviewing,
      id: '102',
      afterSaleNo: 'AS-MCH-102',
      orderNo: 'ORD-502',
      status: 'REFUNDING',
    }

    let retried = false
    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const req = input as Request
      const url = req.url
      if (url.includes('/api/v1/mall/merchant/after-sales/AS-MCH-101/review') && req.method === 'POST') {
        return new Response(
          JSON.stringify({
            status: 409,
            errorCode: 'MALL_INSUFFICIENT_BALANCE',
            message: 'Merchant 2001 has insufficient available settlement balance for refund clawback: available=4250 cents, required=14250 cents',
          }),
          { status: 409, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/merchant/after-sales/AS-MCH-102/retry-refund') && req.method === 'POST') {
        retried = true
        return new Response(
          JSON.stringify({
            afterSale: { ...baseAsRefunding, status: 'REFUNDED', refundCommissionCents: 750 },
            items: [],
            logs: [],
            idempotentReplay: false,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.endsWith('/api/v1/mall/merchant/after-sales/AS-MCH-101') && req.method === 'GET') {
        return new Response(
          JSON.stringify({ afterSale: baseAsReviewing, items: [], logs: [], idempotentReplay: false }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.endsWith('/api/v1/mall/merchant/after-sales/AS-MCH-102') && req.method === 'GET') {
        return new Response(
          JSON.stringify({
            afterSale: retried ? { ...baseAsRefunding, status: 'REFUNDED' } : baseAsRefunding,
            items: [],
            logs: [],
            idempotentReplay: false,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/merchant/after-sales') && req.method === 'GET') {
        const parsed = new URL(url)
        const statusParam = parsed.searchParams.get('status')
        const currentItems = [
          baseAsReviewing,
          retried ? { ...baseAsRefunding, status: 'REFUNDED' } : baseAsRefunding,
        ].filter((item) => !statusParam || item.status === statusParam)
        return new Response(
          JSON.stringify({ items: currentItems, total: currentItems.length, page: 1, pageSize: 20 }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      throw new Error(`Unexpected URL: ${url}`)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createMerchantApi({
      baseUrl: 'http://localhost',
      storage: createMemoryStorage(),
      fetch: fetchMock,
    })
    api.tokenStore.setSession({ accessToken: 'op-jwt' })
    configureMerchantApi(api)
    const auth = useMerchantAuthStore(pinia)
    auth.operator = meOp.operator
    auth.merchant = meOp.merchant
    auth.bootstrapped = true

    const wrapper = mount(MerchantAfterSalesView, {
      global: {
        plugins: [pinia],
        stubs: { DialogPortal: { template: '<div><slot /></div>' } },
      },
    })
    await flushPromises()

    expect(wrapper.find('[data-testid="merchant-as-row-AS-MCH-101"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="merchant-as-row-AS-MCH-102"]').exists()).toBe(true)

    // Inspect MERCHANT_REVIEWING -> click Approve -> 409 insufficient balance
    await wrapper.find('[data-testid="merchant-as-inspect-AS-MCH-101"]').trigger('click')
    await flushPromises()
    await wrapper.find('[data-testid="after-sale-approve-btn"]').trigger('click')
    await wrapper.find('[data-testid="confirm-dialog-submit"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-testid="merchant-after-sale-action-error"]').text()).toContain('MALL_INSUFFICIENT_BALANCE')
    expect(wrapper.find('[data-testid="merchant-after-sale-action-error"]').text()).toContain('4250')
    expect(wrapper.find('[data-testid="merchant-as-row-AS-MCH-101"]').text()).toContain('待商户审核')

    // Switch to REFUNDING tab -> inspect AS-MCH-102 -> retry refund -> REFUNDED
    await wrapper.find('[data-testid="merchant-as-tab-REFUNDING"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="merchant-as-row-AS-MCH-101"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="merchant-as-row-AS-MCH-102"]').exists()).toBe(true)

    await wrapper.find('[data-testid="merchant-as-inspect-AS-MCH-102"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="merchant-after-sale-refunding-banner"]').exists()).toBe(true)
    await wrapper.find('[data-testid="merchant-after-sale-retry-btn"]').trigger('click')
    await flushPromises()

    expect(retried).toBe(true)
    expect(wrapper.text()).toContain('已退款')
  })

  it('supports merchant self-service shipping templates, coupons (MERCHANT/0), FORCE_OFF_SHELF rectify, inventory adjust, order shipments and return confirm-receipt', async () => {
    const meOp = makeMe('OPERATOR')
    let couponCreatePayload: Record<string, unknown> | null = null
    let spuUpdated = false
    let adjusted = false
    let receiptConfirmed = false

    const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
      const req = input as Request
      const url = req.url
      const method = (init?.method ?? req.method ?? 'GET').toUpperCase()
      const jsonOk = (data: unknown, status = 200) =>
        new Response(JSON.stringify(data), {
          status,
          headers: { 'Content-Type': 'application/json' },
        })

      if (url.includes('/api/v1/mall/categories')) {
        return jsonOk({ items: [] })
      }
      if (url.includes('/api/v1/mall/merchant/shipping-templates') && method === 'GET') {
        return jsonOk({
          items: [
            {
              template: {
                id: '88',
                tenantId: 'default',
                merchantId: '2001',
                templateCode: 'TPL_MCH',
                name: '商户自定义运费',
                chargeType: 'FLAT',
                freeThresholdCents: 9900,
                status: 'ACTIVE',
                version: 1,
                createdAt: '2026-01-01T00:00:00Z',
                updatedAt: '2026-01-01T00:00:00Z',
              },
              rules: [
                {
                  id: '1',
                  templateId: '88',
                  regionCode: 'DEFAULT',
                  firstUnit: 1,
                  firstFeeCents: 800,
                  extraUnit: 1,
                  extraFeeCents: 200,
                },
              ],
            },
          ],
          total: 1,
          page: 1,
          pageSize: 20,
        })
      }
      if (url.includes('/api/v1/mall/merchant/coupon-templates') && method === 'GET') {
        return jsonOk({ items: [], total: 0, page: 1, pageSize: 20 })
      }
      if (url.endsWith('/api/v1/mall/merchant/coupon-templates') && method === 'POST') {
        couponCreatePayload = JSON.parse(String(await req.clone().text()))
        return jsonOk(
          {
            id: '701',
            tenantId: 'default',
            merchantId: '2001',
            templateCode: couponCreatePayload?.templateCode,
            name: couponCreatePayload?.name,
            discountType: couponCreatePayload?.discountType,
            fundingParty: 'MERCHANT',
            platformShareBps: 0,
            thresholdCents: 5000,
            discountValue: 1000,
            maxDiscountCents: 0,
            totalQuota: 100,
            issuedQty: 0,
            perMemberLimit: 1,
            validFrom: '2026-01-01T00:00:00Z',
            validTo: '2026-02-01T00:00:00Z',
            status: 'ACTIVE',
            version: 1,
            createdAt: '2026-01-01T00:00:00Z',
            updatedAt: '2026-01-01T00:00:00Z',
          },
          201,
        )
      }
      if (url.includes('/api/v1/mall/merchant/spus/301') && method === 'GET') {
        return jsonOk({
          spu: {
            id: '301',
            tenantId: 'default',
            merchantId: '2001',
            categoryId: '10',
            spuCode: 'SPU-FORCE-1',
            title: '合规待整改商品',
            itemType: 'PHYSICAL',
            saleStatus: spuUpdated ? 'OFF_SALE' : 'FORCE_OFF_SHELF',
            auditStatus: spuUpdated ? 'NOT_SUBMITTED' : 'APPROVED',
            auditRemark: spuUpdated ? null : '违规标题整改',
            minPriceCents: 1990,
            maxPriceCents: 1990,
            version: spuUpdated ? 2 : 1,
            createdAt: '2026-01-01T00:00:00Z',
            updatedAt: '2026-01-01T00:00:00Z',
          },
          skus: [
            {
              id: '3001',
              tenantId: 'default',
              merchantId: '2001',
              spuId: '301',
              skuCode: 'SKU-3001',
              skuName: '默认款',
              spec: { label: '默认' },
              specHash: 'h',
              salePriceCents: 1990,
              marketPriceCents: 2490,
              costPriceCents: 0,
              weightGrams: 500,
              warehouseCode: 'DEFAULT',
              status: 'ACTIVE',
              availableQty: adjusted ? 20 : 10,
              reservedQty: 0,
              soldQty: 0,
              version: 1,
              createdAt: '2026-01-01T00:00:00Z',
              updatedAt: '2026-01-01T00:00:00Z',
            },
          ],
        })
      }
      if (url.endsWith('/api/v1/mall/merchant/spus/301') && method === 'PUT') {
        spuUpdated = true
        return jsonOk({
          spu: {
            id: '301',
            tenantId: 'default',
            merchantId: '2001',
            categoryId: '10',
            spuCode: 'SPU-FORCE-1',
            title: '合规整改后标题',
            itemType: 'PHYSICAL',
            saleStatus: 'OFF_SALE',
            auditStatus: 'NOT_SUBMITTED',
            auditRemark: null,
            minPriceCents: 1990,
            maxPriceCents: 1990,
            version: 2,
            createdAt: '2026-01-01T00:00:00Z',
            updatedAt: '2026-01-01T00:00:00Z',
          },
          skus: [],
        })
      }
      if (url.includes('/api/v1/mall/merchant/spus') && method === 'GET') {
        return jsonOk({
          items: [
            {
              id: '301',
              tenantId: 'default',
              merchantId: '2001',
              categoryId: '10',
              spuCode: 'SPU-FORCE-1',
              title: spuUpdated ? '合规整改后标题' : '合规待整改商品',
              itemType: 'PHYSICAL',
              saleStatus: spuUpdated ? 'OFF_SALE' : 'FORCE_OFF_SHELF',
              auditStatus: spuUpdated ? 'NOT_SUBMITTED' : 'APPROVED',
              auditRemark: spuUpdated ? null : '违规标题整改',
              minPriceCents: 1990,
              maxPriceCents: 1990,
              version: spuUpdated ? 2 : 1,
              createdAt: '2026-01-01T00:00:00Z',
              updatedAt: '2026-01-01T00:00:00Z',
            },
          ],
          total: 1,
          page: 1,
          pageSize: 20,
        })
      }
      if (url.endsWith('/api/v1/mall/merchant/inventory/3001')) {
        return jsonOk({
          skuId: '3001',
          tenantId: 'default',
          merchantId: '2001',
          warehouseCode: 'DEFAULT',
          availableQty: adjusted ? 20 : 10,
          reservedQty: 0,
          soldQty: 0,
          version: adjusted ? 2 : 1,
          updatedAt: '2026-01-01T00:00:00Z',
        })
      }
      if (url.includes('/api/v1/mall/merchant/inventory/3001/logs')) {
        return jsonOk({ items: [], total: 0, page: 1, pageSize: 10 })
      }
      if (url.endsWith('/api/v1/mall/merchant/inventory/3001/adjust') && method === 'POST') {
        adjusted = true
        return jsonOk({
          inventory: {
            skuId: '3001',
            tenantId: 'default',
            merchantId: '2001',
            warehouseCode: 'DEFAULT',
            availableQty: 20,
            reservedQty: 0,
            soldQty: 0,
            version: 2,
            updatedAt: '2026-01-01T00:00:00Z',
          },
          idempotentReplay: false,
        })
      }
      if (url.endsWith('/api/v1/mall/merchant/orders/ORD-MCH-1/shipments')) {
        return jsonOk({ items: [] })
      }
      if (url.endsWith('/api/v1/mall/merchant/orders/ORD-MCH-1')) {
        return jsonOk({
          order: {
            id: '501',
            tenantId: 'default',
            orderNo: 'ORD-MCH-1',
            payOrderId: '601',
            payOrderNo: 'PAY-601',
            memberId: '1001',
            merchantId: '2001',
            goodsAmountCents: 1990,
            shippingAmountCents: 0,
            totalDiscountCents: 0,
            platformDiscountCents: 0,
            merchantDiscountCents: 0,
            payableAmountCents: 1990,
            refundedAmountCents: 0,
            shippingRefundedCents: 0,
            settledPlatformPromoCents: 0,
            settledCommissionCents: 0,
            refundedPlatformPromoCents: 0,
            refundedCommissionCents: 0,
            status: 'PAID',
            receiverName: '李买家',
            receiverMobile: '13900000001',
            receiverAddress: '杭州市西湖区',
            version: 1,
            createdAt: '2026-01-01T00:00:00Z',
            updatedAt: '2026-01-01T00:00:00Z',
          },
          items: [
            {
              id: '5001',
              orderId: '501',
              orderNo: 'ORD-MCH-1',
              payOrderNo: 'PAY-601',
              merchantId: '2001',
              spuId: '301',
              skuId: '3001',
              spuTitle: '测试商品',
              skuName: '默认款',
              specSnapshot: {},
              itemType: 'PHYSICAL',
              warehouseCode: 'DEFAULT',
              unitPriceCents: 1990,
              quantity: 2,
              lineSubtotalCents: 3980,
              totalDiscountCents: 0,
              platformDiscountCents: 0,
              merchantDiscountCents: 0,
              payableAmountCents: 3980,
              refundedQty: 0,
              refundedAmountCents: 0,
              shippedQty: 0,
              refundedPlatformDiscountCents: 0,
              refundedMerchantDiscountCents: 0,
              createdAt: '2026-01-01T00:00:00Z',
            },
          ],
          promoAllocations: [],
        })
      }
      if (url.includes('/api/v1/mall/merchant/orders') && method === 'GET') {
        return jsonOk({
          items: [
            {
              id: '501',
              tenantId: 'default',
              orderNo: 'ORD-MCH-1',
              payOrderId: '601',
              payOrderNo: 'PAY-601',
              memberId: '1001',
              merchantId: '2001',
              goodsAmountCents: 1990,
              shippingAmountCents: 0,
              totalDiscountCents: 0,
              platformDiscountCents: 0,
              merchantDiscountCents: 0,
              payableAmountCents: 1990,
              refundedAmountCents: 0,
              shippingRefundedCents: 0,
              settledPlatformPromoCents: 0,
              settledCommissionCents: 0,
              refundedPlatformPromoCents: 0,
              refundedCommissionCents: 0,
              status: 'PAID',
              receiverName: '李买家',
              receiverMobile: '13900000001',
              receiverAddress: '杭州市西湖区',
              version: 1,
              createdAt: '2026-01-01T00:00:00Z',
              updatedAt: '2026-01-01T00:00:00Z',
            },
          ],
          total: 1,
          page: 1,
          pageSize: 20,
        })
      }
      if (url.endsWith('/api/v1/mall/merchant/after-sales/AS-RET-1/confirm-receipt') && method === 'POST') {
        receiptConfirmed = true
        return jsonOk({
          afterSale: {
            id: '901',
            tenantId: 'default',
            afterSaleNo: 'AS-RET-1',
            idempotencyKey: 'k1',
            orderId: '501',
            orderNo: 'ORD-MCH-1',
            payOrderNo: 'PAY-601',
            memberId: '1001',
            merchantId: '2001',
            afterSaleType: 'RETURN_REFUND',
            status: 'REFUNDED',
            reasonCode: 'SIZE_ISSUE',
            orderSettledSnapshot: false,
            refundGoodsCents: 1990,
            refundShippingCents: 0,
            refundBuyerCents: 1990,
            refundPlatformPromoCents: 0,
            refundMerchantPromoCents: 0,
            refundCommissionCents: 0,
            restockOnRefund: true,
            version: 3,
            createdAt: '2026-01-01T00:00:00Z',
            updatedAt: '2026-01-01T00:00:00Z',
          },
          items: [],
          logs: [],
        })
      }
      if (url.endsWith('/api/v1/mall/merchant/after-sales/AS-RET-1')) {
        return jsonOk({
          afterSale: {
            id: '901',
            tenantId: 'default',
            afterSaleNo: 'AS-RET-1',
            idempotencyKey: 'k1',
            orderId: '501',
            orderNo: 'ORD-MCH-1',
            payOrderNo: 'PAY-601',
            memberId: '1001',
            merchantId: '2001',
            afterSaleType: 'RETURN_REFUND',
            status: receiptConfirmed ? 'REFUNDED' : 'BUYER_RETURNED',
            reasonCode: 'SIZE_ISSUE',
            orderSettledSnapshot: false,
            refundGoodsCents: 1990,
            refundShippingCents: 0,
            refundBuyerCents: 1990,
            refundPlatformPromoCents: 0,
            refundMerchantPromoCents: 0,
            refundCommissionCents: 0,
            restockOnRefund: true,
            returnCarrierCode: 'SF',
            returnTrackingNo: 'SF-RET-99',
            version: 2,
            createdAt: '2026-01-01T00:00:00Z',
            updatedAt: '2026-01-01T00:00:00Z',
          },
          items: [],
          logs: [],
        })
      }
      if (url.includes('/api/v1/mall/merchant/reviews') && method === 'GET') {
        return jsonOk({ items: [], total: 0, page: 1, pageSize: 20 })
      }
      if (url.includes('/api/v1/mall/merchant/after-sales') && method === 'GET') {
        return jsonOk({
          items: [
            {
              id: '901',
              tenantId: 'default',
              afterSaleNo: 'AS-RET-1',
              idempotencyKey: 'k1',
              orderId: '501',
              orderNo: 'ORD-MCH-1',
              payOrderNo: 'PAY-601',
              memberId: '1001',
              merchantId: '2001',
              afterSaleType: 'RETURN_REFUND',
              status: receiptConfirmed ? 'REFUNDED' : 'BUYER_RETURNED',
              reasonCode: 'SIZE_ISSUE',
              orderSettledSnapshot: false,
              refundGoodsCents: 1990,
              refundShippingCents: 0,
              refundBuyerCents: 1990,
              refundPlatformPromoCents: 0,
              refundMerchantPromoCents: 0,
              refundCommissionCents: 0,
              restockOnRefund: true,
              version: 2,
              createdAt: '2026-01-01T00:00:00Z',
              updatedAt: '2026-01-01T00:00:00Z',
            },
          ],
          total: 1,
          page: 1,
          pageSize: 20,
        })
      }
      throw new Error(`Unexpected URL: ${method} ${url}`)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createMerchantApi({
      baseUrl: 'http://localhost',
      storage: createMemoryStorage(),
      fetch: fetchMock,
    })
    api.tokenStore.setSession({ accessToken: 'op-jwt' })
    configureMerchantApi(api)
    const auth = useMerchantAuthStore(pinia)
    auth.operator = meOp.operator
    auth.merchant = meOp.merchant
    auth.bootstrapped = true

    const stubs = { DialogPortal: { template: '<div><slot /></div>' } }

    // 1. Shipping Templates
    const shipW = mount(MerchantShippingTemplatesView, { global: { plugins: [pinia], stubs } })
    await flushPromises()
    expect(shipW.text()).toContain('商户自定义运费')
    shipW.unmount()

    // 2. Coupons (MERCHANT + platformShareBps = 0 enforced)
    const cpnW = mount(MerchantCouponsView, { global: { plugins: [pinia], stubs } })
    await flushPromises()
    await cpnW.find('[data-testid="create-coupon-template-btn"]').trigger('click')
    await cpnW.find('[data-testid="coupon-code-input"]').setValue('MCH_SAVE_10')
    await cpnW.find('[data-testid="coupon-name-input"]').setValue('店铺满50减10')
    await cpnW.find('[data-testid="submit-coupon-template-btn"]').trigger('click')
    await flushPromises()
    expect(couponCreatePayload?.fundingParty).toBe('MERCHANT')
    expect(couponCreatePayload?.platformShareBps).toBe(0)
    cpnW.unmount()

    // 3. Products (FORCE_OFF_SHELF rectify + inventory adjust via real API)
    const prodW = mount(MerchantProductsView, { global: { plugins: [pinia], stubs } })
    await flushPromises()
    expect(prodW.find('[data-testid="rectify-spu-SPU-FORCE-1"]').exists()).toBe(true)
    await prodW.find('[data-testid="detail-spu-SPU-FORCE-1"]').trigger('click')
    await flushPromises()
    expect(prodW.find('[data-testid="force-off-shelf-banner"]').exists()).toBe(true)
    await prodW.find('[data-testid="sku-inventory-btn-SKU-3001"]').trigger('click')
    await flushPromises()
    await prodW.find('[data-testid="inventory-adjust-submit"]').trigger('click')
    await flushPromises()
    expect(adjusted).toBe(true)
    await prodW.find('[data-testid="drawer-rectify-spu-btn"]').trigger('click')
    await prodW.find('[data-testid="edit-spu-title"]').setValue('合规整改后标题')
    await prodW.find('[data-testid="edit-spu-submit"]').trigger('click')
    await flushPromises()
    expect(spuUpdated).toBe(true)
    prodW.unmount()

    // 4. Orders (select order item checkboxes loaded from getOrder, no manual orderItemId input)
    const ordW = mount(MerchantOrdersView, { global: { plugins: [pinia], stubs } })
    await flushPromises()
    await ordW.find('[data-testid="ship-order-ORD-MCH-1"]').trigger('click')
    await flushPromises()
    expect(ordW.find('[data-testid="ship-item-check-0"]').exists()).toBe(true)
    expect(ordW.find('[data-testid="ship-item-id-0"]').exists()).toBe(false)
    ordW.unmount()

    // 5. After-sales BUYER_RETURNED confirm return receipt
    const asW = mount(MerchantAfterSalesView, { global: { plugins: [pinia], stubs } })
    await flushPromises()
    await asW.find('[data-testid="merchant-as-inspect-AS-RET-1"]').trigger('click')
    await flushPromises()
    expect(asW.find('[data-testid="merchant-after-sale-confirm-receipt-btn"]').exists()).toBe(true)
    await asW.find('[data-testid="merchant-after-sale-confirm-receipt-btn"]').trigger('click')
    await asW.find('[data-testid="merchant-after-sale-confirm-receipt-submit"]').trigger('click')
    await flushPromises()
    expect(receiptConfirmed).toBe(true)
    asW.unmount()
  })
})
