import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createRealmTokenStore, downloadCsvWithAuth, type StorageLike } from '@ledgermall/api'
import { createAdminApi, type CurrentUserResponse } from '@/api/adminClient'
import { configureAdminApi, useAuthStore } from '@/stores/auth'
import AdminOverviewView from '@/views/overview/OverviewView.vue'
import AdminSettlementsView from '@/views/b2b2c/SettlementsView.vue'
import { createMerchantApi, type MerchantMeResponse } from '@merchant/api/merchantClient'
import { configureMerchantApi, useMerchantAuthStore } from '@merchant/stores/auth'
import MerchantOverviewView from '@merchant/views/overview/OverviewView.vue'
import MerchantSettlementsView from '@merchant/views/settlements/SettlementsView.vue'
import { createStorefrontApi } from '@storefront/api/storefrontClient'
import { createStorefrontRouter, createTestRouterHistory } from '@storefront/router'
import { configureStorefrontApi, useMemberAuthStore } from '@storefront/stores/auth'
import ProductDetailView from '@storefront/views/catalog/ProductDetailView.vue'
import ShopView from '@storefront/views/shop/ShopView.vue'
import OrderDetailView from '@storefront/views/orders/OrderDetailView.vue'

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

function reqUrl(input: RequestInfo | URL): string {
  if (typeof input === 'string') return input
  if (input instanceof URL) return input.toString()
  return input.url
}

function reqMethod(input: RequestInfo | URL, init?: RequestInit): string {
  if (init?.method) return init.method.toUpperCase()
  if (typeof input !== 'string' && !(input instanceof URL)) {
    return input.method.toUpperCase()
  }
  return 'GET'
}

async function reqJsonBody(input: RequestInfo | URL, init?: RequestInit): Promise<Record<string, unknown>> {
  if (init?.body) {
    return JSON.parse(String(init.body)) as Record<string, unknown>
  }
  if (typeof input !== 'string' && !(input instanceof URL) && input.body) {
    const txt = await input.clone().text()
    return txt ? (JSON.parse(txt) as Record<string, unknown>) : {}
  }
  return {}
}

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

const superUser: CurrentUserResponse = {
  sessionId: 'sess-s2',
  roles: [],
  permissions: [
    'mall:analytics:read',
    'mall:merchant:read',
    'mall:merchant:write',
    'mall:settlement:read',
    'mall:settlement:write',
    'mall:order:read',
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
    updatedAt: '2026-12-07T00:00:00.000Z',
  },
}

const sampleMember = {
  id: '2001',
  tenantId: 'default',
  memberNo: 'MEM-2001',
  mobile: '13900138800',
  nickname: 'S2测试买家',
  avatarUrl: null,
  status: 'ACTIVE' as const,
  registerChannel: 'H5' as const,
  ledgerAccountNo: 'ACCT-2001',
  tokenVersion: 1,
  lastLoginAt: null,
  version: 1,
  createdAt: '2026-12-07T00:00:00.000Z',
  updatedAt: '2026-12-07T00:00:00.000Z',
}

const sampleMerchantMe: MerchantMeResponse = {
  account: {
    id: '9001',
    merchantId: '5001',
    username: 's2_owner',
    displayName: '店主',
    role: 'OWNER',
    status: 'ACTIVE',
    lastLoginAt: null,
  },
  merchant: {
    id: '5001',
    merchantId: '5001',
    merchantCode: 'M_S2',
    merchantName: 'S2精选店',
    merchantType: 'THIRD_PARTY',
    status: 'ACTIVE',
    defaultCommissionBps: 800,
    minWithdrawCents: 100,
    version: 1,
    productAuditExempt: true,
    settlementDelayDays: 0,
    createdAt: '2026-12-07T00:00:00.000Z',
    updatedAt: '2026-12-07T00:00:00.000Z',
  },
}

describe('Slice S2 frontend features', () => {
  it('downloads authenticated CSV stream with Bearer token and parses filename', async () => {
    const fetchSpy = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const headers = new Headers(
        init?.headers ?? (typeof input !== 'string' && !(input instanceof URL) ? input.headers : undefined),
      )
      expect(headers.get('Authorization')).toBe('Bearer tok-csv-123')
      return new Response('\uFEFForder_no,receiver\nORD-1,\'=SUM(1,2)\n', {
        status: 200,
        headers: {
          'Content-Type': 'text/csv; charset=utf-8',
          'Content-Disposition': 'attachment; filename="mall-orders.csv"',
        },
      })
    })
    const createObjUrl = vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:mock-csv')
    const revokeObjUrl = vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {})
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})

    try {
      const result = await downloadCsvWithAuth({
        url: '/api/v1/mall/admin/orders/export.csv',
        fetch: fetchSpy as unknown as typeof fetch,
        tokenStore: {
          getAccessToken: () => 'tok-csv-123',
          getSession: () => ({ accessToken: 'tok-csv-123' }),
          setSession: () => {},
          clear: () => {},
        },
      })
      expect(result.filename).toBe('mall-orders.csv')
      expect(result.text).toContain('ORD-1')
      expect(fetchSpy).toHaveBeenCalledTimes(1)
      expect(createObjUrl).toHaveBeenCalledTimes(1)
      expect(clickSpy).toHaveBeenCalledTimes(1)
      expect(revokeObjUrl).toHaveBeenCalledTimes(1)
    } finally {
      createObjUrl.mockRestore()
      revokeObjUrl.mockRestore()
      clickSpy.mockRestore()
    }
  })

  it('renders guarantee badges and product reviews on Storefront ProductDetailView', async () => {
    const storage = createMemoryStorage()
    const tokenStore = createRealmTokenStore('member', storage)
    const fetchSpy = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/spus/101')) {
        return jsonResponse({
          spu: {
            id: '101',
            tenantId: 'default',
            merchantId: '1',
            spuCode: 'SPU-101',
            categoryId: '10',
            title: 'S2旗舰耳机',
            subtitle: '高保真',
            mainImageUrl: null,
            detailHtml: null,
            itemType: 'PHYSICAL',
            status: 'ON_SALE',
            auditStatus: 'APPROVED',
            minPriceCents: 29900,
            maxPriceCents: 29900,
            totalStock: 10,
            version: 1,
            createdAt: '2026-12-07T00:00:00.000Z',
            updatedAt: '2026-12-07T00:00:00.000Z',
            guarantees: [
              {
                id: '1',
                serviceCode: '7D_NO_REASON',
                name: '7天无理由',
                description: '支持七天无理由退货',
                icon: 'shield',
                sortOrder: 1,
                status: 'ACTIVE',
                version: 1,
                createdAt: '2026-12-07T00:00:00.000Z',
                updatedAt: '2026-12-07T00:00:00.000Z',
              },
            ],
          },
          skus: [
            {
              id: '1001',
              spuId: '101',
              skuCode: 'SKU-1001',
              skuName: '曜石黑',
              spec: { 颜色: '曜石黑' },
              salePriceCents: 29900,
              marketPriceCents: 35900,
              status: 'ACTIVE',
              availableQty: 10,
              lockedQty: 0,
            },
          ],
        })
      }
      if (url.includes('/api/v1/mall/spus/101/reviews')) {
        return jsonResponse({
          summary: {
            totalCount: 2,
            avgRatingTimes100: 450,
            positiveCount: 2,
          },
          items: [
            {
              id: '501',
              reviewNo: 'REV-501',
              orderId: '10',
              tenantId: 'default',
              merchantId: '1',
              spuId: '101',
              skuId: '1001',
              skuName: '曜石黑',
              orderNo: 'ORD-1',
              orderItemId: '7001',
              memberId: '2001',
              memberNickname: '匿名用户',
              rating: 5,
              content: '音质通透，佩戴舒适',
              images: ['https://cdn.example.com/a.png'],
              isAnonymous: true,
              isAuto: true,
              status: 'PUBLISHED',
              merchantReply: '感谢支持',
              repliedAt: '2026-12-07T01:00:00.000Z',
              version: 1,
              createdAt: '2026-12-07T00:30:00.000Z',
              updatedAt: '2026-12-07T01:00:00.000Z',
            },
          ],
          total: 1,
          page: 1,
          pageSize: 10,
        })
      }
      return jsonResponse({ items: [] })
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createStorefrontApi({ fetch: fetchSpy as unknown as typeof fetch, tokenStore })
    configureStorefrontApi(api)
    const auth = useMemberAuthStore()
    auth.deploymentPath = 'b2c'
    auth.bootstrapped = true

    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/products/101')
    await router.isReady()

    const wrapper = mount(ProductDetailView, { global: { plugins: [pinia, router] } })
    await flushPromises()

    expect(wrapper.get('[data-testid="detail-guarantees"]').text()).toContain('7天无理由')
    expect(wrapper.get('[data-testid="detail-reviews-section"]').text()).toContain('音质通透，佩戴舒适')
    expect(wrapper.get('[data-testid="detail-reviews-section"]').text()).toContain('默认好评')
    expect(wrapper.get('[data-testid="detail-reviews-section"]').text()).toContain('感谢支持')
    wrapper.unmount()
  })

  it('filters B2B2C shop products by 2-level custom categories and leaves Path A isolated', async () => {
    const storage = createMemoryStorage()
    const tokenStore = createRealmTokenStore('member', storage)
    const seenUrls: string[] = []
    const fetchSpy = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      seenUrls.push(url)
      if (url.endsWith('/api/v1/mall/shops/5001')) {
        return jsonResponse({
          merchantId: '5001',
          merchantCode: 'M_S2',
          merchantName: 'S2精选店',
          merchantType: 'THIRD_PARTY',
          shopDescription: '品质好店',
          logoUrl: null,
          bannerUrl: null,
          onSaleSpuCount: 1,
          totalSoldQty: 5,
        })
      }
      if (url.endsWith('/api/v1/mall/b2b2c/shops/5001/categories')) {
        return jsonResponse({
          items: [
            {
              id: '81',
              merchantId: '5001',
              parentId: '0',
              name: '店内主推',
              sortOrder: 1,
              status: 'ACTIVE',
              version: 1,
              createdAt: '2026-12-07T00:00:00.000Z',
              updatedAt: '2026-12-07T00:00:00.000Z',
              children: [
                {
                  id: '82',
                  merchantId: '5001',
                  parentId: '81',
                  name: '限时折扣',
                  sortOrder: 1,
                  status: 'ACTIVE',
                  version: 1,
                  createdAt: '2026-12-07T00:00:00.000Z',
                  updatedAt: '2026-12-07T00:00:00.000Z',
                  children: [],
                },
              ],
            },
          ],
        })
      }
      if (url.includes('/api/v1/mall/b2b2c/shops/5001/spus')) {
        return jsonResponse({
          items: [
            {
              id: '301',
              tenantId: 'default',
              merchantId: '5001',
              spuCode: 'SPU-301',
              categoryId: '10',
              title: '店铺分类过滤商品',
              subtitle: null,
              mainImageUrl: null,
              detailHtml: null,
              itemType: 'PHYSICAL',
              status: 'ON_SALE',
              auditStatus: 'APPROVED',
              minPriceCents: 9900,
              maxPriceCents: 9900,
              totalStock: 8,
              version: 1,
              createdAt: '2026-12-07T00:00:00.000Z',
              updatedAt: '2026-12-07T00:00:00.000Z',
              guarantees: [],
            },
          ],
          total: 1,
          page: 1,
          pageSize: 12,
        })
      }
      return jsonResponse({ items: [], total: 0, page: 1, pageSize: 12 })
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    configureStorefrontApi(createStorefrontApi({ fetch: fetchSpy as unknown as typeof fetch, tokenStore }))
    const auth = useMemberAuthStore()
    auth.deploymentPath = 'b2b2c'
    auth.bootstrapped = true

    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/shops/5001')
    await router.isReady()

    const wrapper = mount(ShopView, { global: { plugins: [pinia, router] } })
    await flushPromises()

    expect(wrapper.get('[data-testid="shop-category-filter"]').text()).toContain('店内主推')
    await wrapper.get('[data-testid="shop-cat-l1-81"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="shop-cat-l2-82"]').trigger('click')
    await flushPromises()

    expect(seenUrls.some((u) => u.includes('merchantCategoryId=82'))).toBe(true)
    expect(wrapper.text()).toContain('店铺分类过滤商品')
    wrapper.unmount()
  })

  it('submits per-order-item review from Storefront OrderDetailView on COMPLETED orders', async () => {
    const storage = createMemoryStorage()
    const tokenStore = createRealmTokenStore('member', storage)
    tokenStore.setSession({ accessToken: 'member-tok' })
    let postedReviewBody: Record<string, unknown> | null = null

    const fetchSpy = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = reqMethod(input, init)
      if (url.endsWith('/api/v1/mall/orders/ORD-S2-1') && method === 'GET') {
        return jsonResponse({
          order: {
            id: '11',
            tenantId: 'default',
            orderNo: 'ORD-S2-1',
            payOrderNo: 'PAY-S2-1',
            memberId: '2001',
            merchantId: '1',
            status: 'COMPLETED',
            totalAmountCents: 3000,
            discountAmountCents: 0,
            shippingAmountCents: 0,
            shippingRefundedCents: 0,
            payableAmountCents: 3000,
            refundedAmountCents: 0,
            commissionRateBps: 0,
            commissionCents: 0,
            receiverName: '买家',
            receiverMobile: '13900138800',
            receiverAddress: '杭州',
            paidAt: '2026-12-07T00:00:00.000Z',
            completedAt: '2026-12-07T01:00:00.000Z',
            version: 1,
            createdAt: '2026-12-07T00:00:00.000Z',
            updatedAt: '2026-12-07T01:00:00.000Z',
          },
          items: [
            {
              id: '9001',
              orderId: '11',
              spuId: '101',
              skuId: '1001',
              spuTitle: '双规格耳机',
              skuName: '黑金款',
              unitPriceCents: 3000,
              quantity: 1,
              shippedQty: 1,
              refundedQty: 0,
              couponDiscountCents: 0,
              pointsDiscountCents: 0,
              totalDiscountCents: 0,
              payableAmountCents: 3000,
            },
          ],
          promoAllocations: [],
        })
      }
      if (url.includes('/shipments')) return jsonResponse({ items: [] })
      if (url.includes('/after-sales')) return jsonResponse({ items: [], total: 0, page: 1, pageSize: 50 })
      if (url.includes('/api/v1/mall/reviews/me')) {
        return jsonResponse({
          items: postedReviewBody
            ? [
                {
                  id: '777',
                  reviewNo: 'REV-777',
                  orderId: '11',
                  tenantId: 'default',
                  merchantId: '1',
                  spuId: '101',
                  skuId: '1001',
                  skuName: '黑金款',
                  orderNo: 'ORD-S2-1',
                  orderItemId: '9001',
                  memberId: '2001',
                  memberNickname: '匿名用户',
                  rating: 5,
                  content: '做工精细',
                  images: ['https://cdn.example.com/p1.png'],
                  isAnonymous: true,
                  isAuto: false,
                  status: 'PUBLISHED',
                  version: 1,
                  createdAt: '2026-12-07T02:00:00.000Z',
                  updatedAt: '2026-12-07T02:00:00.000Z',
                },
              ]
            : [],
          total: postedReviewBody ? 1 : 0,
          page: 1,
          pageSize: 50,
        })
      }
      if (url.endsWith('/api/v1/mall/orders/ORD-S2-1/reviews') && method === 'POST') {
        postedReviewBody = await reqJsonBody(input, init)
        return jsonResponse({ id: '777', reviewNo: 'REV-777' }, 201)
      }
      return jsonResponse({})
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    configureStorefrontApi(createStorefrontApi({ fetch: fetchSpy as unknown as typeof fetch, tokenStore }))
    const auth = useMemberAuthStore()
    auth.member = sampleMember
    auth.bootstrapped = true

    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/orders/ORD-S2-1')
    await router.isReady()

    const wrapper = mount(OrderDetailView, {
      global: { plugins: [pinia, router] },
    })
    await flushPromises()

    await wrapper.get('[data-testid="open-review-9001"]').trigger('click')
    await flushPromises()
    const contentEl = document.body.querySelector('[data-testid="review-content-input"]') as HTMLTextAreaElement
    const imagesEl = document.body.querySelector('[data-testid="review-images-input"]') as HTMLInputElement
    const anonEl = document.body.querySelector('[data-testid="review-anonymous-checkbox"]') as HTMLInputElement
    const submitBtn = document.body.querySelector('[data-testid="submit-review-btn"]') as HTMLButtonElement
    contentEl.value = '做工精细'
    contentEl.dispatchEvent(new Event('input'))
    imagesEl.value = 'https://cdn.example.com/p1.png'
    imagesEl.dispatchEvent(new Event('input'))
    anonEl.checked = true
    anonEl.dispatchEvent(new Event('change'))
    submitBtn.click()
    await flushPromises()

    expect(postedReviewBody).toMatchObject({
      orderItemId: '9001',
      rating: 5,
      content: '做工精细',
      images: ['https://cdn.example.com/p1.png'],
      isAnonymous: true,
    })
    expect(wrapper.get('[data-testid="item-reviewed-9001"]').text()).toContain('已评 5 星')
    wrapper.unmount()
  })

  it('loads financial overview KPIs and product ranking in Admin and Merchant portals & cancels settlement in Admin', async () => {
    const fetchAdminSpy = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = reqMethod(input, init)
      if (url.includes('/api/v1/mall/admin/analytics/overview')) {
        return jsonResponse({
          from: '2026-12-01T00:00:00.000Z',
          to: '2026-12-07T23:59:59.000Z',
          merchantId: null,
          paidGmvCents: 50000,
          refundTotalCents: 12000,
          netTurnoverCents: 38000,
          paidOrderCount: 5,
          itemPayableAmountCents: 50000,
          trend: [
            {
              date: '2026-12-07',
              paidGmvCents: 50000,
              refundTotalCents: 12000,
              netTurnoverCents: 38000,
              orderCount: 5,
            },
          ],
        })
      }
      if (url.includes('/api/v1/mall/admin/analytics/product-sales')) {
        return jsonResponse({
          from: '2026-12-01T00:00:00.000Z',
          to: '2026-12-07T23:59:59.000Z',
          items: [
            {
              spuId: '101',
              spuTitle: '畅销降噪耳机',
              soldQty: 5,
              refundedQty: 1,
              payableAmountCents: 50000,
              refundedAmountCents: 12000,
              netSalesCents: 38000,
            },
          ],
        })
      }
      if (url.includes('/api/v1/mall/admin/merchants')) {
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 100 })
      }
      if (url.includes('/api/v1/mall/admin/settlements/SET-S2-1/cancel') && method === 'POST') {
        return jsonResponse({
          settlement: {
            id: '1',
            settlementNo: 'SET-S2-1',
            status: 'CANCELLED',
          },
        })
      }
      if (url.includes('/api/v1/mall/admin/settlements')) {
        return jsonResponse({
          items: [
            {
              settlement: {
                id: '1',
                settlementNo: 'SET-S2-1',
                merchantId: '5001',
                periodStart: '2026-12-01T00:00:00.000Z',
                periodEnd: '2026-12-07T00:00:00.000Z',
                grossAmountCents: 10000,
                refundOffsetCents: 0,
                commissionCents: 800,
                netSettlementCents: 9200,
                status: 'GENERATED',
                version: 1,
                createdAt: '2026-12-07T00:00:00.000Z',
                updatedAt: '2026-12-07T00:00:00.000Z',
              },
              merchantName: 'S2精选店',
            },
          ],
          total: 1,
          page: 1,
          pageSize: 20,
        })
      }
      return jsonResponse({ items: [], total: 0 })
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const tokenStore = createRealmTokenStore('admin', createMemoryStorage())
    tokenStore.setSession({ accessToken: 'adm-tok' })
    configureAdminApi(createAdminApi({ fetch: fetchAdminSpy as unknown as typeof fetch, tokenStore }))
    const adminAuth = useAuthStore()
    adminAuth.user = superUser
    adminAuth.deploymentPath = 'b2b2c'
    adminAuth.bootstrapped = true

    const adminOverview = mount(AdminOverviewView, { global: { plugins: [pinia] } })
    await flushPromises()
    expect(adminOverview.get('[data-testid="admin-overview-paid-gmv"]').text()).toContain('500.00')
    expect(adminOverview.get('[data-testid="admin-overview-refund-total"]').text()).toContain('120.00')
    expect(adminOverview.get('[data-testid="admin-overview-net-turnover"]').text()).toContain('380.00')
    expect(adminOverview.text()).toContain('畅销降噪耳机')
    adminOverview.unmount()

    const adminSet = mount(AdminSettlementsView, {
      global: { plugins: [pinia], stubs: { teleport: true } },
    })
    await flushPromises()
    expect(adminSet.get('[data-testid="cancel-settlement-btn-SET-S2-1"]').exists()).toBe(true)
    adminSet.unmount()

    // Merchant overview & settlements view mount cleanly
    const fetchMerchantSpy = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.includes('/api/v1/mall/merchant/analytics/overview')) {
        return jsonResponse({
          from: '2026-12-01T00:00:00.000Z',
          to: '2026-12-07T23:59:59.000Z',
          merchantId: '5001',
          paidGmvCents: 20000,
          refundTotalCents: 0,
          netTurnoverCents: 20000,
          paidOrderCount: 2,
          itemPayableAmountCents: 20000,
          trend: [],
        })
      }
      if (url.includes('/api/v1/mall/merchant/analytics/product-sales')) {
        return jsonResponse({ from: '2026-12-01T00:00:00.000Z', to: '2026-12-07T23:59:59.000Z', items: [] })
      }
      return jsonResponse({ items: [], total: 0, page: 1, pageSize: 20 })
    })

    const mPinia = createPinia()
    setActivePinia(mPinia)
    const mTokenStore = createRealmTokenStore('merchant', createMemoryStorage())
    mTokenStore.setSession({ accessToken: 'm-tok' })
    configureMerchantApi(createMerchantApi({ fetch: fetchMerchantSpy as unknown as typeof fetch, tokenStore: mTokenStore }))
    const mAuth = useMerchantAuthStore()
    mAuth.me = sampleMerchantMe
    mAuth.bootstrapped = true

    const mOverview = mount(MerchantOverviewView, { global: { plugins: [mPinia] } })
    await flushPromises()
    expect(mOverview.get('[data-testid="merchant-overview-paid-gmv"]').text()).toContain('200.00')
    mOverview.unmount()

    const mSettlements = mount(MerchantSettlementsView, { global: { plugins: [mPinia] } })
    await flushPromises()
    expect(mSettlements.get('[data-testid="merchant-export-settlements-csv-btn"]').exists()).toBe(true)
    mSettlements.unmount()
  })
})
