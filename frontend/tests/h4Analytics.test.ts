import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createRealmTokenStore, type StorageLike } from '@ledgermall/api'
import { createStorefrontApi } from '@storefront/api/storefrontClient'
import { configureStorefrontApi, useMemberAuthStore } from '@storefront/stores/auth'
import { createStorefrontRouter, createTestRouterHistory } from '@storefront/router'
import ProductDetailView from '@storefront/views/catalog/ProductDetailView.vue'
import { createAdminApi, type CurrentUserResponse } from '@/api/adminClient'
import { configureAdminApi, useAuthStore } from '@/stores/auth'
import AdminAnalyticsReportView from '@/views/overview/AnalyticsReportView.vue'
import { createMerchantApi, type MerchantMeResponse } from '@merchant/api/merchantClient'
import { configureMerchantApi, useMerchantAuthStore } from '@merchant/stores/auth'
import MerchantAnalyticsReportView from '@merchant/views/overview/AnalyticsReportView.vue'
import { miniappApi as miniApi } from '../apps/miniapp/src/api/uniClient'
import { trackMiniEvent } from '../apps/miniapp/src/utils/analytics'
import { installUni, type UniRequest } from './miniappHarness'

function createMemoryStorage(): StorageLike {
  const store = new Map<string, string>()
  return {
    get length() { return store.size },
    key(index: number) { return Array.from(store.keys())[index] ?? null },
    getItem(key: string) { return store.get(key) ?? null },
    setItem(key: string, value: string) { store.set(key, value) },
    removeItem(key: string) { store.delete(key) },
  }
}
function reqUrl(input: RequestInfo | URL): string {
  if (typeof input === 'string') return input
  if (input instanceof URL) return input.toString()
  return input.url
}
function reqMethod(input: RequestInfo | URL, init?: RequestInit): string {
  if (init?.method) return init.method.toUpperCase()
  if (typeof input !== 'string' && !(input instanceof URL)) return input.method.toUpperCase()
  return 'GET'
}
function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })
}

const sampleReport = {
  from: '2026-12-01T00:00:00.000Z',
  to: '2026-12-31T00:00:00.000Z',
  merchantId: null,
  dataUpdatedAt: '2026-12-31T01:02:03.000Z',
  paidGmvCents: 11500,
  paidOrderCount: 6,
  itemPayableCents: 11500,
  refundTotalCents: 2000,
  refundCount: 1,
  netTurnoverCents: 9500,
  paidMemberCount: 3,
  repeatMemberCount: 1,
  repeatPurchaseRateBps: 3333,
  couponIssuedCount: 1,
  couponUsedCount: 1,
  couponRedemptionRateBps: 10000,
  groupCreatedCount: 2,
  groupSucceededCount: 1,
  groupFailedCount: 1,
  groupSuccessRateBps: 5000,
  daily: [
    {
      date: '2026-12-29',
      paidGmvCents: 9500, paidOrderCount: 4, itemPayableCents: 9500,
      paidMemberCount: 2, repeatMemberCount: 1,
      refundTotalCents: 0, refundCount: 0, netTurnoverCents: 9500,
      couponIssuedCount: 1, couponUsedCount: 1,
      groupCreatedCount: 0, groupSucceededCount: 0, groupFailedCount: 0,
      productViewVisitors: 3, addToCartVisitors: 1, checkoutVisitors: 1, paidVisitors: 2,
    },
    {
      date: '2026-12-30',
      paidGmvCents: 2000, paidOrderCount: 2, itemPayableCents: 2000,
      paidMemberCount: 2, repeatMemberCount: 1,
      refundTotalCents: 2000, refundCount: 1, netTurnoverCents: 0,
      couponIssuedCount: 0, couponUsedCount: 0,
      groupCreatedCount: 2, groupSucceededCount: 1, groupFailedCount: 1,
      productViewVisitors: 0, addToCartVisitors: 0, checkoutVisitors: 0, paidVisitors: 2,
    },
  ],
  productRanking: [
    { spuId: '101', spuTitle: 'H4热卖耳机', soldQty: 4, refundedQty: 1, payableAmountCents: 10000, refundedAmountCents: 2500, netSalesCents: 7500 },
  ],
  memberRanking: [
    { memberId: '1001', nickname: 'H4会员甲', paidOrderCount: 3, paidGmvCents: 8500, refundTotalCents: 0, netSpendCents: 8500, repeatPurchaser: true },
  ],
  couponRanking: [
    { templateId: '301', templateName: 'H4店铺满减券', issuedCount: 1, usedCount: 1, redemptionRateBps: 10000 },
  ],
  groupBuyRanking: [
    { activityId: '401', activityTitle: 'H4成团率活动', createdGroups: 2, succeededGroups: 1, failedGroups: 1, successRateBps: 5000 },
  ],
  funnel: {
    productViewVisitors: 3, addToCartVisitors: 1, checkoutVisitors: 1, paidVisitors: 3,
    viewToCartRateBps: 3333, cartToCheckoutRateBps: 10000, checkoutToPaidRateBps: 30000, viewToPaidRateBps: 10000,
  },
}

const adminUser: CurrentUserResponse = {
  sessionId: 'sess-h4',
  roles: [],
  permissions: ['mall:analytics:read', 'mall:analytics:write'],
  profile: {
    id: '1', username: 'admin', nickname: 'Admin', email: null, phone: null, gender: 'UNKNOWN',
    deptId: null, avatarUrl: null, isSuperAdmin: true, pwdResetAt: null, updatedAt: '2026-01-01T00:00:00.000Z',
  },
}

const merchantMe: MerchantMeResponse = {
  account: {
    id: '9001', merchantId: '5001', username: 'h4_owner', displayName: '店主',
    role: 'OWNER', status: 'ACTIVE', lastLoginAt: null,
  },
  merchant: {
    id: '5001', merchantId: '5001', merchantCode: 'H4_MA', merchantName: 'H4店铺A',
    merchantType: 'THIRD_PARTY', status: 'ACTIVE', defaultCommissionBps: 800,
    minWithdrawCents: 100, version: 1, productAuditExempt: true, settlementDelayDays: 0,
    createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z',
  },
}

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('Phase H4 经营分析日报与真实埋点', () => {
  it('Admin 经营分析日报展示指标、日趋势、四类排行、数据更新时间并触发历史重算', async () => {
    let recomputeBody: Record<string, unknown> | null = null
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = reqMethod(input, init)
      if (url.includes('/api/v1/mall/admin/analytics/report')) {
        return jsonResponse({ ...sampleReport, merchantId: '5001' })
      }
      if (url.includes('/api/v1/mall/admin/analytics/recompute') && method === 'POST') {
        const text = init?.body !== undefined
          ? String(init.body)
          : (input instanceof Request ? await input.clone().text() : '{}')
        recomputeBody = JSON.parse(text || '{}')
        return jsonResponse({ from: sampleReport.from, to: sampleReport.to, merchantId: '5001', recomputedRows: 2, dataUpdatedAt: sampleReport.dataUpdatedAt })
      }
      return jsonResponse({})
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createAdminApi({ baseUrl: 'http://localhost', storage: createMemoryStorage(), fetch: fetchMock as never })
    api.tokenStore.setSession({ accessToken: 'admin-token' })
    configureAdminApi(api)
    const auth = useAuthStore(pinia)
    auth.user = adminUser
    auth.bootstrapped = true

    const wrapper = mount(AdminAnalyticsReportView, { global: { plugins: [pinia] } })
    await flushPromises()
    await flushPromises()
    expect(wrapper.get('[data-testid="admin-analytics-report-view"]').text()).toContain('经营分析日报')
    expect(wrapper.get('[data-testid="admin-analytics-updated-at"]').text()).toContain('2026')
    expect(wrapper.get('[data-testid="admin-analytics-paid-gmv"]').text()).toContain('paidGmvCents=11500')
    expect(wrapper.get('[data-testid="admin-analytics-refund-total"]').text()).toContain('refundTotalCents=2000')
    expect(wrapper.get('[data-testid="admin-analytics-repeat-rate"]').text()).toContain('33.33%')
    expect(wrapper.get('[data-testid="admin-analytics-group-rate"]').text()).toContain('5000 bps')
    expect(wrapper.get('[data-testid="admin-funnel-product-view"]').text()).toBe('3')
    expect(wrapper.get('[data-testid="admin-analytics-day-2026-12-29"]').text()).toContain('95.00')
    expect(wrapper.get('[data-testid="admin-product-ranking"]').text()).toContain('H4热卖耳机')
    expect(wrapper.get('[data-testid="admin-member-ranking"]').text()).toContain('H4会员甲')
    expect(wrapper.get('[data-testid="admin-coupon-ranking"]').text()).toContain('H4店铺满减券')
    expect(wrapper.get('[data-testid="admin-groupbuy-ranking"]').text()).toContain('H4成团率活动')

    await wrapper.get('[data-testid="admin-analytics-recompute-btn"]').trigger('click')
    for (let i = 0; i < 4; i += 1) await flushPromises()
    expect(recomputeBody).toBeTruthy()
    expect(recomputeBody).toHaveProperty('from')
    expect(recomputeBody).toHaveProperty('to')
    wrapper.unmount()
  })

  it('Merchant 经营分析日报仅展示本店范围、数据更新时间与趋势排行（无历史重算写权限入口）', async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.includes('/api/v1/mall/merchant/analytics/report')) {
        return jsonResponse({ ...sampleReport, merchantId: '5001' })
      }
      return jsonResponse({})
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createMerchantApi({ baseUrl: 'http://localhost', storage: createMemoryStorage(), fetch: fetchMock as never })
    api.tokenStore.setSession({ accessToken: 'merchant-token' })
    configureMerchantApi(api)
    const auth = useMerchantAuthStore(pinia)
    Object.assign(auth, { operator: merchantMe.account, merchant: merchantMe.merchant, bootstrapped: true, moduleChecked: true, b2b2cEnabled: true })

    const wrapper = mount(MerchantAnalyticsReportView, { global: { plugins: [pinia] } })
    await flushPromises()
    await flushPromises()
    expect(wrapper.get('[data-testid="merchant-analytics-scope"]').text()).toContain('5001')
    expect(wrapper.get('[data-testid="merchant-analytics-updated-at"]').text()).toContain('2026')
    expect(wrapper.get('[data-testid="merchant-analytics-paid-gmv"]').text()).toContain('paidGmvCents=11500')
    expect(wrapper.get('[data-testid="merchant-analytics-net-turnover"]').text()).toContain('netTurnoverCents=9500')
    expect(wrapper.get('[data-testid="merchant-funnel-paid"]').text()).toBe('3')
    expect(wrapper.get('[data-testid="merchant-product-ranking"]').text()).toContain('H4热卖耳机')
    expect(wrapper.find('[data-testid="merchant-analytics-recompute-btn"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('Storefront 商品详情与小程序真实埋点接入（PRODUCT_VIEW/ADD_TO_CART/CHECKOUT_START）', async () => {
    const events: Array<Record<string, unknown>> = []
    const storage = createMemoryStorage()
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/analytics/events')) {
        const text = init?.body !== undefined
          ? String(init.body)
          : (input instanceof Request ? await input.clone().text() : '{}')
        events.push(JSON.parse(text || '{}'))
        return jsonResponse({ eventId: 'evt-1', eventType: 'PRODUCT_VIEW', duplicate: false, merchantId: '101', occurredAt: '2026-01-01T00:00:00.000Z', receivedAt: '2026-01-01T00:00:00.000Z' })
      }
      if (url.endsWith('/api/v1/mall/spus/101')) {
        return jsonResponse({
          spu: { id: '101', merchantId: '101', categoryId: '10', spuCode: 'SPU-101', title: 'H4埋点商品', subtitle: null, mainImageUrl: null, itemType: 'PHYSICAL', saleStatus: 'ON_SALE', auditStatus: 'APPROVED', minPriceCents: 9900, maxPriceCents: 9900, version: 1, createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z' },
          skus: [{ id: '1001', spuId: '101', skuCode: 'SKU-1001', skuName: '标准款', spec: { color: 'black' }, salePriceCents: 9900, marketPriceCents: 9900, availableQty: 5, status: 'ACTIVE' }],
        })
      }
      return jsonResponse({ items: [], total: 0, page: 1, pageSize: 10, summary: { totalCount: 0, avgRatingTimes100: 0, positiveCount: 0 } })
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createStorefrontApi({ storage, fetch: fetchMock as never })
    configureStorefrontApi(api)
    const auth = useMemberAuthStore(pinia)
    auth.pathChecked = true
    auth.deploymentPath = 'b2c'
    auth.bootstrapped = true
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/products/101')
    await router.isReady()
    const wrapper = mount(ProductDetailView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    await flushPromises()
    const viewEvent = events.find(e => e.eventType === 'PRODUCT_VIEW')
    expect(viewEvent).toBeTruthy()
    expect(viewEvent).toMatchObject({ eventType: 'PRODUCT_VIEW', spuId: '101', skuId: '1001' })
    expect(String(viewEvent?.eventId)).not.toBe('')
    expect(String(viewEvent?.visitorId)).not.toBe('')
    wrapper.unmount()

    const requests: UniRequest[] = []
    installUni((req) => requests.push(req))
    miniApi.tokenStore.clear()
    trackMiniEvent('ADD_TO_CART', { spuId: '101', skuId: '1001' })
    await flushPromises()
    const req = requests.find(r => new URL(r.url).pathname.endsWith('/analytics/events'))
    expect(req).toBeTruthy()
    expect(req?.method).toBe('POST')
    expect(JSON.parse(String(req?.data))).toMatchObject({ eventType: 'ADD_TO_CART', spuId: '101', skuId: '1001' })
    expect(JSON.parse(String(req?.data)).eventId).toBeTruthy()
    expect(JSON.parse(String(req?.data)).visitorId).toBeTruthy()
  })
})
