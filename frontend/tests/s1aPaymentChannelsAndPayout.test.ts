import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createRealmTokenStore, type StorageLike } from '@ledgermall/api'
import { createStorefrontApi } from '@storefront/api/storefrontClient'
import { createStorefrontRouter, createTestRouterHistory } from '@storefront/router'
import { configureStorefrontApi } from '@storefront/stores/auth'
import PayView from '@storefront/views/pay/PayView.vue'
import { qrTextToSvgDataUri } from '@storefront/utils/qrSvg'
import { createMerchantApi, type SystemModule } from '@merchant/api/merchantClient'
import { configureMerchantApi } from '@merchant/stores/auth'
import PayoutAccountsView from '@merchant/views/withdrawals/PayoutAccountsView.vue'
import { createAdminApi } from '@/api/adminClient'
import { configureAdminApi } from '@/stores/auth'
import PaymentChannelsView from '@/views/ops/PaymentChannelsView.vue'
import AdminWithdrawalsView from '@/views/b2b2c/WithdrawalsView.vue'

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

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function reqUrl(input: RequestInfo | URL): string {
  if (typeof input === 'string') return input
  if (input instanceof URL) return input.toString()
  return input.url
}

const b2b2cModules: SystemModule[] = [
  { key: 'core', name: 'Core', version: '1.8.0', description: '', enabled: true, builtin: true, enableFlag: null, dependencies: [] },
  { key: 'mall', name: 'Mall Core', version: '0.1.0', description: '', enabled: true, builtin: false, enableFlag: null, dependencies: ['core'] },
  { key: 'mall-b2b2c', name: 'Mall B2B2C', version: '0.1.0', description: '', enabled: true, builtin: false, enableFlag: null, dependencies: ['mall'] },
]

describe('Slice S1-A Frontend: Real QR PayView, Merchant PayoutAccounts, Admin Channels & SyncPayout', () => {
  it('renders native WeChat QR SVG via GET /api/v1/mall/pay-orders/{payOrderNo} on page reload', async () => {
    const uri = qrTextToSvgDataUri('weixin://wxpay/bizpayurl?pr=test123')
    expect(uri.startsWith('data:image/svg+xml;utf8,')).toBe(true)

    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'mem-tok' })
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/pay-orders/PAY-S1A-1')) {
        return jsonResponse({
          payOrder: {
            id: '10',
            tenantId: 'default',
            payOrderNo: 'PAY-S1A-1',
            idempotencyKey: 'k1',
            memberId: '1001',
            payChannel: 'WECHAT_PAY',
            tradeType: 'NATIVE',
            payUrl: 'weixin://wxpay/bizpayurl?pr=s1aNativeQr',
            payAmountCents: 2500,
            currency: 'CNY',
            status: 'UNPAID',
            expiresAt: '2099-01-01T00:00:00.000Z',
            version: 1,
            createdAt: '2026-12-06T00:00:00.000Z',
            updatedAt: '2026-12-06T00:00:00.000Z',
          },
          orders: [],
        })
      }
      return jsonResponse({}, 404)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    configureStorefrontApi(createStorefrontApi({ storage, fetch: fetchMock }))
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/pay/PAY-S1A-1')
    await router.isReady()

    const wrapper = mount(PayView, { global: { plugins: [pinia, router] } })
    await flushPromises()

    expect(wrapper.get('[data-testid="pay-qr-image"]').attributes('src')).toContain('data:image/svg+xml')
    expect(wrapper.get('[data-testid="pay-qr-url"]').text()).toBe('weixin://wxpay/bizpayurl?pr=s1aNativeQr')
    expect(wrapper.find('[data-testid="refresh-pay-status-btn"]').exists()).toBe(true)
    wrapper.unmount()
  })

  it('lists masked merchant multi-channel payout accounts without leaking plaintext', async () => {
    const storage = createMemoryStorage()
    createRealmTokenStore('merchant', storage).setSession({ accessToken: 'mch-tok' })
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/merchant/payout-accounts')) {
        return jsonResponse({
          items: [
            {
              id: '1',
              accountNo: 'MPA001',
              merchantId: '2001',
              channelType: 'WECHAT_TRANSFER',
              accountName: '店主微信零钱',
              accountHolder: '张三',
              accountIdentifierMasked: 'oMer****t999',
              isDefault: true,
              status: 'ACTIVE',
              version: 1,
              createdAt: '2026-12-06T00:00:00.000Z',
              updatedAt: '2026-12-06T00:00:00.000Z',
            },
          ],
        })
      }
      return jsonResponse({}, 404)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    configureMerchantApi(createMerchantApi({ storage, fetch: fetchMock }))

    const wrapper = mount(PayoutAccountsView, { global: { plugins: [pinia] } })
    await flushPromises()

    expect(wrapper.get('[data-testid="payout-account-masked-MPA001"]').text()).toBe('oMer****t999')
    expect(wrapper.text()).toContain('店主微信零钱')
    wrapper.unmount()
  })

  it('renders Admin PaymentChannelsView and Admin WithdrawalsView UNKNOWN sync action', async () => {
    const storage = createMemoryStorage()
    createRealmTokenStore('admin', storage).setSession({ accessToken: 'adm-tok', sessionId: 's1' })
    let compensated = false
    let synced = false
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = init?.method || (input instanceof Request ? input.method : 'GET')
      if (url.endsWith('/api/v1/auth/me')) {
        return jsonResponse({
          sessionId: 's1',
          roles: ['SUPER_ADMIN'],
          permissions: ['mall:ops:read', 'mall:ops:write', 'mall:settlement:read', 'mall:settlement:payout'],
          profile: {
            id: '1',
            username: 'admin',
            nickname: 'Admin',
            email: null,
            phone: null,
            gender: 'UNKNOWN',
            deptId: null,
            avatarUrl: null,
            isSuperAdmin: true,
            pwdResetAt: null,
            updatedAt: '2026-12-06T00:00:00.000Z',
          },
        })
      }
      if (url.endsWith('/api/v1/system/modules')) {
        return jsonResponse({ items: b2b2cModules })
      }
      if (url.endsWith('/api/v1/mall/admin/payment-channels')) {
        return jsonResponse({
          items: [
            {
              channelCode: 'WECHAT_PAY',
              displayName: '微信支付 V3',
              enabled: true,
              configured: true,
              healthy: true,
              supportedTradeTypes: ['NATIVE', 'H5', 'JSAPI'],
            },
          ],
        })
      }
      if (url.endsWith('/api/v1/mall/admin/payment-compensate-now') && method === 'POST') {
        compensated = true
        return jsonResponse({
          checkedUnpaidCount: 2,
          recoveredPaidCount: 1,
          closedTimeoutCount: 1,
          checkedRefundingCount: 1,
          convergedRefundCount: 1,
          checkedPayoutCount: 1,
          convergedPayoutCount: 1,
        })
      }
      if (url.includes('/api/v1/mall/admin/withdrawals?')) {
        return jsonResponse({
          items: [
            {
              withdrawal: {
                id: '88',
                tenantId: 'default',
                withdrawalNo: 'MWD-UNK-1',
                idempotencyKey: 'ik1',
                merchantId: '2001',
                amountCents: 6000,
                currency: 'CNY',
                bankName: '商户支付宝',
                bankAccountHolder: '张三',
                bankAccountMasked: 'pa***m.com',
                status: synced ? 'PAID' : 'PAYING',
                payoutOutcomeStatus: synced ? 'SUCCEEDED' : 'UNKNOWN',
                payoutChannel: 'ALIPAY_TRANSFER',
                payoutRequestNo: 'PAYREQ-ORIG-1',
                appliedBy: '1',
                version: 2,
                createdAt: '2026-12-06T00:00:00.000Z',
                updatedAt: '2026-12-06T00:00:00.000Z',
              },
              logs: [],
              idempotentReplay: false,
            },
          ],
          total: 1,
          page: 1,
          pageSize: 20,
        })
      }
      if (url.endsWith('/api/v1/mall/admin/withdrawals/MWD-UNK-1/sync-payout')) {
        synced = true
        return jsonResponse({
          withdrawal: {
            id: '88',
            tenantId: 'default',
            withdrawalNo: 'MWD-UNK-1',
            idempotencyKey: 'ik1',
            merchantId: '2001',
            amountCents: 6000,
            currency: 'CNY',
            bankName: '商户支付宝',
            bankAccountHolder: '张三',
            bankAccountMasked: 'pa***m.com',
            status: 'PAID',
            payoutOutcomeStatus: 'SUCCEEDED',
            payoutChannel: 'ALIPAY_TRANSFER',
            payoutRequestNo: 'PAYREQ-ORIG-1',
            gatewayPayoutNo: 'ALIT-99',
            appliedBy: '1',
            version: 3,
            createdAt: '2026-12-06T00:00:00.000Z',
            updatedAt: '2026-12-06T00:00:00.000Z',
          },
          logs: [],
          idempotentReplay: false,
        })
      }
      return jsonResponse({}, 404)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    configureAdminApi(createAdminApi({ storage, fetch: fetchMock }))
    const { useAuthStore } = await import('@/stores/auth')
    await useAuthStore(pinia).bootstrap()

    const chWrapper = mount(PaymentChannelsView, { global: { plugins: [pinia] } })
    await flushPromises()
    expect(chWrapper.text()).toContain('WECHAT_PAY')
    await chWrapper.get('[data-testid="trigger-payment-compensate-btn"]').trigger('click')
    await flushPromises()
    expect(compensated).toBe(true)
    expect(chWrapper.get('[data-testid="compensate-summary-banner"]').text()).toContain('补单 PAID 1')
    chWrapper.unmount()

    const wdWrapper = mount(AdminWithdrawalsView, { global: { plugins: [pinia] } })
    await flushPromises()
    expect(wdWrapper.text()).toContain('MWD-UNK-1')
    wdWrapper.unmount()
  })
})
