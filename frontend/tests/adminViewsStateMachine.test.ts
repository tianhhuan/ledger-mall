import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import type { StorageLike } from '@ledgermall/api'
import { createAdminApi, type CurrentUserResponse } from '@/api/adminClient'
import { configureAdminApi, useAuthStore } from '@/stores/auth'
import LoyaltyView from '@/views/b2c/LoyaltyView.vue'
import WithdrawalsView from '@/views/b2b2c/WithdrawalsView.vue'
import SettlementsView from '@/views/b2b2c/SettlementsView.vue'
import MerchantsView from '@/views/b2b2c/MerchantsView.vue'
import AdminAfterSalesView from '@/views/trade/AfterSalesView.vue'
import MembersView from '@/views/members/MembersView.vue'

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

const superUser: CurrentUserResponse = {
  sessionId: 'sess-1',
  roles: [],
  permissions: [
    'mall:member:read',
    'mall:b2c-loyalty:read',
    'mall:b2c-loyalty:write',
    'mall:merchant:read',
    'mall:merchant:write',
    'mall:merchant:audit',
    'mall:settlement:read',
    'mall:settlement:write',
    'mall:settlement:payout',
    'mall:after-sale:read',
    'mall:after-sale:write',
    'mall:after-sale:arbitrate',
  ],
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
    updatedAt: '2026-01-01T00:00:00.000Z',
  },
}

function setupAuth(fetchImpl: typeof fetch) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const api = createAdminApi({
    baseUrl: 'http://localhost',
    storage: createMemoryStorage(),
    fetch: fetchImpl,
  })
  api.tokenStore.setSession({ accessToken: 'test-jwt', sessionId: 'sess-1' })
  configureAdminApi(api)
  const auth = useAuthStore(pinia)
  auth.user = superUser
  auth.bootstrapped = true
  return { pinia, auth }
}

describe('B2C & B2B2C workspace state machines & conflict error handling', () => {
  it('handles B2C loyalty query, 409 MALL_B2C_INSUFFICIENT_POINTS, and idempotentReplay notice', async () => {
    const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
      const req = input as Request
      const url = req.url
      if (url.includes('/api/v1/mall/admin/members')) {
        return new Response(
          JSON.stringify({
            items: [
              {
                id: '101',
                tenantId: 'default',
                memberNo: 'MBR101',
                mobile: '13800138000',
                nickname: 'Alice',
                status: 'ACTIVE',
                registerChannel: 'H5',
                tokenVersion: 1,
                version: 1,
                createdAt: '2026-01-01T00:00:00.000Z',
                updatedAt: '2026-01-01T00:00:00.000Z',
              },
            ],
            total: 1,
            page: 1,
            pageSize: 20,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.endsWith('/api/v1/mall/admin/b2c/members/101/loyalty')) {
        return new Response(
          JSON.stringify({
            account: {
              memberId: '101',
              tierCode: 'BRONZE',
              growthValue: 100,
              pointsBalance: 500,
              lifetimePointsEarned: 500,
              lifetimePointsSpent: 0,
              version: 1,
              createdAt: '2026-01-01T00:00:00.000Z',
              updatedAt: '2026-01-01T00:00:00.000Z',
            },
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.endsWith('/api/v1/mall/admin/b2c/members/101/points/adjust')) {
        const body = JSON.parse(await req.text()) as { deltaPoints: number; idempotencyKey: string }
        if (body.deltaPoints < -500) {
          return new Response(
            JSON.stringify({
              status: 409,
              errorCode: 'MALL_B2C_INSUFFICIENT_POINTS',
              message: 'Insufficient points balance',
            }),
            { status: 409, headers: { 'Content-Type': 'application/json' } },
          )
        }
        return new Response(
          JSON.stringify({
            account: {
              memberId: '101',
              tierCode: 'BRONZE',
              growthValue: 100,
              pointsBalance: 500,
              lifetimePointsEarned: 500,
              lifetimePointsSpent: 0,
              version: 2,
              createdAt: '2026-01-01T00:00:00.000Z',
              updatedAt: '2026-01-01T00:00:00.000Z',
            },
            ledgerEntry: {
              id: '9001',
              memberId: '101',
              changeType: 'ADMIN_ADJUST',
              deltaPoints: body.deltaPoints,
              balanceAfter: 500,
              growthDelta: 0,
              idempotencyKey: body.idempotencyKey,
              createdAt: '2026-01-01T00:00:00.000Z',
            },
            idempotentReplay: true,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      throw new Error(`Unexpected URL: ${url} (${init?.method})`)
    })

    const { pinia } = setupAuth(fetchMock)
    const wrapper = mount(LoyaltyView, {
      global: { plugins: [pinia], stubs: { DialogPortal: { template: '<div><slot /></div>' } } },
    })

    await flushPromises()
    expect(wrapper.find('[data-testid="loyalty-points-balance"]').text()).toBe('500')

    await wrapper.find('[data-testid="open-adjust-points-btn"]').trigger('click')
    await wrapper.find('[data-testid="adjust-delta-points-input"]').setValue('-999')
    await wrapper.find('[data-testid="adjust-points-submit"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-testid="adjust-error-alert"]').text()).toContain('MALL_B2C_INSUFFICIENT_POINTS')

    await wrapper.find('[data-testid="adjust-delta-points-input"]').setValue('500')
    await wrapper.find('[data-testid="adjust-points-submit"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-testid="adjust-replay-notice"]').text()).toContain('幂等重放命中')
  })

  it('enforces state-driven action matrix and PAYOUT_FAILED warning banner in WithdrawalsView', async () => {
    const withdrawalItems = [
      {
        withdrawal: {
          id: '1',
          tenantId: 'default',
          withdrawalNo: 'WD-PENDING',
          idempotencyKey: 'k1',
          merchantId: '2001',
          settlementNo: 'STL-1',
          amountCents: 15000,
          currency: 'CNY',
          bankName: '招商银行',
          bankAccountHolder: '测试商户',
          bankAccountMasked: '6225 **** **** 8888',
          status: 'PENDING_APPROVAL',
          appliedBy: '3001',
          version: 1,
          createdAt: '2026-01-01T00:00:00.000Z',
          updatedAt: '2026-01-01T00:00:00.000Z',
        },
        logs: [],
        idempotentReplay: false,
      },
      {
        withdrawal: {
          id: '2',
          tenantId: 'default',
          withdrawalNo: 'WD-FAILED',
          idempotencyKey: 'k2',
          merchantId: '2001',
          settlementNo: 'STL-2',
          amountCents: 25000,
          currency: 'CNY',
          bankName: '招商银行',
          bankAccountHolder: '测试商户',
          bankAccountMasked: '6225 **** **** 8888',
          status: 'PAYOUT_FAILED',
          failedReason: 'CHANNEL_TIMEOUT',
          ledgerHoldId: 'HOLD-999',
          appliedBy: '3001',
          version: 2,
          createdAt: '2026-01-01T00:00:00.000Z',
          updatedAt: '2026-01-01T00:00:00.000Z',
        },
        logs: [],
        idempotentReplay: false,
      },
    ]

    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const url = (input as Request).url
      if (url.includes('/api/v1/mall/admin/withdrawals')) {
        return new Response(
          JSON.stringify({ items: withdrawalItems, total: 2, page: 1, pageSize: 20 }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      throw new Error(`Unexpected URL: ${url}`)
    })

    const { pinia } = setupAuth(fetchMock)
    const wrapper = mount(WithdrawalsView, {
      global: { plugins: [pinia], stubs: { DialogPortal: { template: '<div><slot /></div>' } } },
    })
    await flushPromises()

    // Inspect PENDING_APPROVAL row
    await wrapper.find('[data-testid="inspect-withdrawal-WD-PENDING"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="payout-failed-banner"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="withdrawal-approve-btn"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="withdrawal-reject-btn"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="withdrawal-retry-btn"]').exists()).toBe(false)

    // Inspect PAYOUT_FAILED row
    await wrapper.find('[data-testid="inspect-withdrawal-WD-FAILED"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="payout-failed-banner"]').text()).toContain('账本 Hold 仍保持锁定以防双提')
    expect(wrapper.find('[data-testid="withdrawal-retry-btn"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="withdrawal-close-failed-btn"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="withdrawal-approve-btn"]').exists()).toBe(false)
  })

  it('displays 409 MALL_SETTLEMENT_EMPTY_PERIOD and 409 MALL_SETTLEMENT_JOB_RUNNING in SettlementsView', async () => {
    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const url = (input as Request).url
      if (url.includes('/api/v1/mall/admin/merchants')) {
        return new Response(
          JSON.stringify({
            items: [
              {
                merchantId: '2001',
                tenantId: 'default',
                merchantCode: 'M2001',
                merchantName: '测试商户',
                merchantType: 'THIRD_PARTY',
                status: 'ACTIVE',
                version: 1,
                createdAt: '2026-01-01T00:00:00.000Z',
                updatedAt: '2026-01-01T00:00:00.000Z',
              },
            ],
            total: 1,
            page: 1,
            pageSize: 100,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/admin/settlements/jobs/run')) {
        return new Response(
          JSON.stringify({ status: 409, errorCode: 'MALL_SETTLEMENT_JOB_RUNNING', message: 'Job running' }),
          { status: 409, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/admin/settlements/jobs')) {
        return new Response(
          JSON.stringify({ items: [], total: 0, page: 1, pageSize: 20 }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/admin/settlements/generate')) {
        return new Response(
          JSON.stringify({ status: 409, errorCode: 'MALL_SETTLEMENT_EMPTY_PERIOD', message: 'Empty period' }),
          { status: 409, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/admin/settlements')) {
        return new Response(
          JSON.stringify({ items: [], total: 0, page: 1, pageSize: 20 }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      throw new Error(`Unexpected URL: ${url}`)
    })

    const { pinia } = setupAuth(fetchMock)
    const wrapper = mount(SettlementsView, {
      global: { plugins: [pinia], stubs: { DialogPortal: { template: '<div><slot /></div>' } } },
    })
    await flushPromises()

    await wrapper.find('[data-testid="open-generate-settlement-btn"]').trigger('click')
    await wrapper.find('[data-testid="generate-settlement-submit"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="generate-settlement-error"]').text()).toContain('MALL_SETTLEMENT_EMPTY_PERIOD')

    await wrapper.find('[data-testid="tab-settlement-jobs"]').trigger('click')
    await wrapper.find('[data-testid="run-batch-settlement-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('MALL_SETTLEMENT_JOB_RUNNING')
  })

  it('renders only masked bank accounts in MerchantsView and warns before freezing merchant', async () => {
    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const url = (input as Request).url
      if (url.includes('/api/v1/mall/admin/merchants/applications')) {
        return new Response(
          JSON.stringify({
            items: [
              {
                id: '1',
                tenantId: 'default',
                applicationNo: 'APP-001',
                idempotencyKey: 'k-app-1',
                merchantCode: 'M-DEMO',
                merchantName: '示例精选店',
                businessLicenseNo: '91310000123456789X',
                contactName: '张三',
                contactMobile: '13800138000',
                settlementBankName: '工商银行',
                settlementBankAccountHolder: '示例精选店',
                settlementBankAccountMasked: '6222 **** **** 0123',
                ownerUsername: 'demo_owner',
                requestedCommissionBps: 500,
                status: 'SUBMITTED',
                version: 1,
                createdAt: '2026-01-01T00:00:00.000Z',
                updatedAt: '2026-01-01T00:00:00.000Z',
              },
            ],
            total: 1,
            page: 1,
            pageSize: 20,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/admin/merchants/2001/debt')) {
        return new Response(
          JSON.stringify({
            merchantId: '2001',
            debtBalanceCents: 0,
            payableAvailableCents: 0,
            logs: { items: [], total: 0, page: 1, pageSize: 10 },
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.endsWith('/api/v1/mall/admin/merchants/2001')) {
        return new Response(
          JSON.stringify({
            merchantId: '2001',
            tenantId: 'default',
            merchantCode: 'M-DEMO',
            merchantName: '示例精选店',
            merchantType: 'THIRD_PARTY',
            status: 'ACTIVE',
            settlementBankAccountMasked: '6222 **** **** 0123',
            defaultCommissionBps: 800,
            minWithdrawCents: 10000,
            profileVersion: 1,
            version: 1,
            createdAt: '2026-01-01T00:00:00.000Z',
            updatedAt: '2026-01-01T00:00:00.000Z',
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/admin/merchants')) {
        return new Response(
          JSON.stringify({
            items: [
              {
                merchantId: '2001',
                tenantId: 'default',
                merchantCode: 'M-DEMO',
                merchantName: '示例精选店',
                merchantType: 'THIRD_PARTY',
                status: 'ACTIVE',
                settlementBankAccountMasked: '6222 **** **** 0123',
                defaultCommissionBps: 800,
                minWithdrawCents: 10000,
                version: 1,
                createdAt: '2026-01-01T00:00:00.000Z',
                updatedAt: '2026-01-01T00:00:00.000Z',
              },
            ],
            total: 1,
            page: 1,
            pageSize: 20,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      throw new Error(`Unexpected URL: ${url}`)
    })

    const { pinia } = setupAuth(fetchMock)
    const wrapper = mount(MerchantsView, {
      global: { plugins: [pinia], stubs: { DialogPortal: { template: '<div><slot /></div>' } } },
    })
    await flushPromises()

    expect(wrapper.find('[data-testid="masked-bank-cell"]').text()).toBe('6222 **** **** 0123')
    expect(wrapper.html()).not.toContain('v1:')

    await wrapper.find('[data-testid="tab-merchants"]').trigger('click')
    await wrapper.find('[data-testid="manage-merchant-2001"]').trigger('click')
    await flushPromises()

    await wrapper.find('[data-testid="freeze-merchant-btn"]').trigger('click')
    expect(wrapper.text()).toContain('冻结商户将立即踢出该商户全部在线操作员')
  })

  it('renders REFUNDING warning banner and retry-refund button in Admin AfterSalesView', async () => {
    const asRefunding = {
      id: '301',
      tenantId: 'default',
      afterSaleNo: 'AS-ADM-301',
      idempotencyKey: 'k-adm-301',
      orderId: '901',
      orderNo: 'ORD-901',
      payOrderNo: 'PAY-901',
      memberId: '11',
      merchantId: '2001',
      afterSaleType: 'REFUND_ONLY',
      status: 'REFUNDING',
      reasonCode: 'DEFECT',
      orderSettledSnapshot: true,
      refundGoodsCents: 15000,
      refundShippingCents: 0,
      refundBuyerCents: 15000,
      refundPlatformPromoCents: 0,
      refundMerchantPromoCents: 0,
      refundCommissionCents: 0,
      restockOnRefund: true,
      version: 2,
      createdAt: '2026-01-01T00:00:00.000Z',
      updatedAt: '2026-01-01T00:00:00.000Z',
    }
    let retried = false
    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const req = input as Request
      const url = req.url
      if (url.endsWith('/api/v1/mall/admin/after-sales/AS-ADM-301/retry-refund') && req.method === 'POST') {
        retried = true
        return new Response(
          JSON.stringify({
            afterSale: { ...asRefunding, status: 'REFUNDED', refundCommissionCents: 750 },
            items: [],
            logs: [],
            idempotentReplay: false,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.endsWith('/api/v1/mall/admin/after-sales/AS-ADM-301') && req.method === 'GET') {
        return new Response(
          JSON.stringify({
            afterSale: retried ? { ...asRefunding, status: 'REFUNDED' } : asRefunding,
            items: [],
            logs: [],
            idempotentReplay: false,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/admin/after-sales') && req.method === 'GET') {
        return new Response(
          JSON.stringify({
            items: [retried ? { ...asRefunding, status: 'REFUNDED' } : asRefunding],
            total: 1,
            page: 1,
            pageSize: 20,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      throw new Error(`Unexpected URL: ${url}`)
    })

    const { pinia } = setupAuth(fetchMock)
    const wrapper = mount(AdminAfterSalesView, {
      global: { plugins: [pinia], stubs: { DialogPortal: { template: '<div><slot /></div>' } } },
    })
    await flushPromises()

    const inspectBtn = wrapper.findAll('button').find((b) => b.text().includes('查看与处理'))
    expect(inspectBtn).toBeDefined()
    await inspectBtn!.trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-testid="admin-after-sale-refunding-banner"]').exists()).toBe(true)
    const retryBtn = wrapper.find('[data-testid="admin-after-sale-retry-btn"]')
    expect(retryBtn.exists()).toBe(true)
    await retryBtn.trigger('click')
    await flushPromises()

    expect(retried).toBe(true)
    expect(wrapper.find('[data-testid="admin-after-sale-refunding-banner"]').exists()).toBe(false)
  })

  it('supports merchant debt inspection, offline cash repay with 409 guard, and settlement debt snapshot display', async () => {
    let debtBalance = 10000
    const logs = [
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
    ]

    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const req = input as Request
      const url = req.url
      if (url.includes('/api/v1/mall/admin/merchants/applications')) {
        return new Response(JSON.stringify({ items: [], total: 0, page: 1, pageSize: 20 }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }
      if (url.endsWith('/api/v1/mall/admin/merchants/2001/debt/repay') && req.method === 'POST') {
        const body = JSON.parse(await req.text()) as { amountCents: number; idempotencyKey: string }
        if (body.amountCents > debtBalance) {
          return new Response(
            JSON.stringify({
              status: 409,
              errorCode: 'MALL_MERCHANT_DEBT_REPAY_EXCEEDS_BALANCE',
              message: 'Repay exceeds debt balance',
            }),
            { status: 409, headers: { 'Content-Type': 'application/json' } },
          )
        }
        debtBalance -= body.amountCents
        const newLog = {
          id: '2',
          tenantId: 'default',
          merchantId: '2001',
          changeType: 'OFFLINE_REPAY',
          deltaCents: -body.amountCents,
          balanceAfterCents: debtBalance,
          refType: 'OFFLINE_REPAY',
          refNo: 'DRP-2',
          idempotencyKey: body.idempotencyKey,
          remark: 'Cash repay',
          createdAt: '2026-01-02T00:00:00.000Z',
        }
        logs.unshift(newLog)
        return new Response(
          JSON.stringify({
            merchantId: '2001',
            debtBalanceCents: debtBalance,
            payableAvailableCents: 0,
            log: newLog,
            idempotentReplay: false,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/admin/merchants/2001/debt')) {
        return new Response(
          JSON.stringify({
            merchantId: '2001',
            debtBalanceCents: debtBalance,
            payableAvailableCents: 0,
            logs: { items: logs, total: logs.length, page: 1, pageSize: 10 },
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.endsWith('/api/v1/mall/admin/merchants/2001')) {
        return new Response(
          JSON.stringify({
            merchantId: '2001',
            tenantId: 'default',
            merchantCode: 'M-DEBT',
            merchantName: '垫付测试店',
            merchantType: 'THIRD_PARTY',
            status: 'ACTIVE',
            version: 1,
            createdAt: '2026-01-01T00:00:00.000Z',
            updatedAt: '2026-01-01T00:00:00.000Z',
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/admin/merchants')) {
        return new Response(
          JSON.stringify({
            items: [
              {
                merchantId: '2001',
                tenantId: 'default',
                merchantCode: 'M-DEBT',
                merchantName: '垫付测试店',
                merchantType: 'THIRD_PARTY',
                status: 'ACTIVE',
                version: 1,
                createdAt: '2026-01-01T00:00:00.000Z',
                updatedAt: '2026-01-01T00:00:00.000Z',
              },
            ],
            total: 1,
            page: 1,
            pageSize: 20,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/admin/settlements/jobs')) {
        return new Response(JSON.stringify({ items: [], total: 0, page: 1, pageSize: 20 }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }
      if (url.includes('/api/v1/mall/admin/settlements')) {
        return new Response(
          JSON.stringify({
            items: [
              {
                settlement: {
                  id: '701',
                  tenantId: 'default',
                  settlementNo: 'STL-DEBT-1',
                  merchantId: '2001',
                  periodStart: '2026-01-01T00:00:00.000Z',
                  periodEnd: '2026-01-02T00:00:00.000Z',
                  orderCount: 1,
                  afterSaleCount: 1,
                  grossOrderAmountCents: 6000,
                  commissionCents: 300,
                  refundClawbackCents: 14250,
                  debtAdvanceCents: 10000,
                  debtOffsetCents: 5700,
                  netSettlementCents: -8550,
                  ledgerBalanceSnapshotCents: 0,
                  debtBalanceSnapshotCents: 4300,
                  status: 'GENERATED',
                  version: 1,
                  createdAt: '2026-01-02T00:00:00.000Z',
                  updatedAt: '2026-01-02T00:00:00.000Z',
                },
                items: [],
              },
            ],
            total: 1,
            page: 1,
            pageSize: 20,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      throw new Error(`Unexpected URL: ${url}`)
    })

    const { pinia } = setupAuth(fetchMock)
    const merchantsWrapper = mount(MerchantsView, {
      global: { plugins: [pinia], stubs: { DialogPortal: { template: '<div><slot /></div>' } } },
    })
    await flushPromises()

    await merchantsWrapper.find('[data-testid="tab-merchants"]').trigger('click')
    await merchantsWrapper.find('[data-testid="manage-merchant-2001"]').trigger('click')
    await flushPromises()

    expect(merchantsWrapper.find('[data-testid="admin-merchant-debt-balance"]').text()).toContain('100.00')
    await merchantsWrapper.find('[data-testid="open-repay-debt-btn"]').trigger('click')
    await merchantsWrapper.find('#repay-amount-input').setValue('200.00')
    await merchantsWrapper.find('[data-testid="repay-debt-submit-btn"]').trigger('click')
    await flushPromises()
    expect(merchantsWrapper.find('[data-testid="repay-debt-error"]').text()).toContain(
      'MALL_MERCHANT_DEBT_REPAY_EXCEEDS_BALANCE',
    )

    await merchantsWrapper.find('#repay-amount-input').setValue('100.00')
    await merchantsWrapper.find('[data-testid="repay-debt-submit-btn"]').trigger('click')
    await flushPromises()
    expect(merchantsWrapper.find('[data-testid="admin-merchant-debt-balance"]').text()).toContain('0.00')

    const settlementsWrapper = mount(SettlementsView, {
      global: { plugins: [pinia], stubs: { DialogPortal: { template: '<div><slot /></div>' } } },
    })
    await flushPromises()
    await settlementsWrapper.find('tbody tr').trigger('click')
    await flushPromises()
    expect(settlementsWrapper.find('[data-testid="settlement-debt-advance"]').text()).toContain('100.00')
    expect(settlementsWrapper.find('[data-testid="settlement-debt-offset"]').text()).toContain('57.00')
    expect(settlementsWrapper.find('[data-testid="settlement-debt-balance-snapshot"]').text()).toContain('43.00')
  })

  it('supports Admin member status governance (ACTIVE <-> FROZEN with tokenVersion increment)', async () => {
    let frozen = false
    const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
      const req = input as Request
      const url = req.url
      const method = (init?.method ?? req.method ?? 'GET').toUpperCase()
      if (url.endsWith('/api/v1/mall/admin/members/101/status') && method === 'POST') {
        frozen = true
        return new Response(
          JSON.stringify({
            id: '101',
            tenantId: 'default',
            memberNo: 'MBR-101',
            mobile: '13800000101',
            nickname: '测试会员',
            status: 'FROZEN',
            registerChannel: 'H5',
            tokenVersion: 2,
            version: 2,
            createdAt: '2026-01-01T00:00:00Z',
            updatedAt: '2026-01-01T00:01:00Z',
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/admin/members') && method === 'GET') {
        return new Response(
          JSON.stringify({
            items: [
              {
                id: '101',
                tenantId: 'default',
                memberNo: 'MBR-101',
                mobile: '13800000101',
                nickname: '测试会员',
                status: frozen ? 'FROZEN' : 'ACTIVE',
                registerChannel: 'H5',
                tokenVersion: frozen ? 2 : 1,
                version: frozen ? 2 : 1,
                createdAt: '2026-01-01T00:00:00Z',
                updatedAt: '2026-01-01T00:00:00Z',
              },
            ],
            total: 1,
            page: 1,
            pageSize: 20,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      throw new Error(`Unexpected URL: ${method} ${url}`)
    })

    const { pinia } = setupAuth(fetchMock, ['mall:member:read', 'mall:member:write'])
    const wrapper = mount(MembersView, { global: { plugins: [pinia] } })
    await flushPromises()
    expect(wrapper.find('[data-testid="member-status-101"]').text()).toContain('启用中')
    await wrapper.find('[data-testid="freeze-member-101"]').trigger('click')
    await flushPromises()
    expect(frozen).toBe(true)
    expect(wrapper.find('[data-testid="member-status-101"]').text()).toContain('已冻结')
    wrapper.unmount()
  })
})
