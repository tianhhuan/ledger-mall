import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createRealmTokenStore, type StorageLike } from '@ledgermall/api'
import { createStorefrontApi } from '@storefront/api/storefrontClient'
import { createStorefrontRouter, createTestRouterHistory } from '@storefront/router'
import { configureStorefrontApi, useMemberAuthStore } from '@storefront/stores/auth'
import {
  bindPendingInviteCodeIfAny,
  captureInviteCodeFromQuery,
  clearPendingInviteCode,
  getPendingInviteCode,
} from '@storefront/utils/inviteCode'
import StorefrontShell from '@storefront/layout/StorefrontShell.vue'
import ProductDetailView from '@storefront/views/catalog/ProductDetailView.vue'
import CheckoutView from '@storefront/views/checkout/CheckoutView.vue'
import DistributionView from '@storefront/views/distribution/DistributionView.vue'
import HomeView from '@storefront/views/catalog/HomeView.vue'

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

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

const sampleMember = {
  id: '2001',
  tenantId: 'default',
  memberNo: 'MEM-2001',
  mobile: '13900139000',
  nickname: 'H5测试会员',
  avatarUrl: null,
  status: 'ACTIVE' as const,
  registerChannel: 'H5' as const,
  ledgerAccountNo: 'ACCT-2001',
  tokenVersion: 1,
  lastLoginAt: null,
  version: 1,
  createdAt: '2026-01-01T00:00:00.000Z',
  updatedAt: '2026-01-01T00:00:00.000Z',
}

afterEach(() => {
  clearPendingInviteCode()
  vi.unstubAllEnvs()
})

describe('Phase D1 Storefront Mobile H5 features', () => {
  it('renders 5-tab mobile bottom TabBar and hides it on product-detail & checkout', async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/admin/merchants')) {
        return jsonResponse({ status: 401, errorCode: 'UNAUTHORIZED', message: 'Auth required' }, 401)
      }
      if (url.endsWith('/api/v1/mall/members/me')) {
        return jsonResponse(sampleMember)
      }
      if (url.endsWith('/api/v1/mall/cart')) {
        return jsonResponse({
          items: [
            {
              skuId: 'sku-1',
              spuId: 'spu-1',
              merchantId: 'm-1',
              spuTitle: '旗舰手机',
              skuName: '黑色 128G',
              unitPriceCents: 19900,
              quantity: 2,
              selected: true,
              availableQty: 10,
              status: 'ACTIVE',
            },
          ],
        })
      }
      if (url.includes('/api/v1/mall/categories')) {
        return jsonResponse({ items: [] })
      }
      if (url.includes('/api/v1/mall/ops/slots') || url.includes('/api/v1/mall/seckill/activities')) {
        return jsonResponse({ items: [] })
      }
      if (url.includes('/api/v1/mall/spus/spu-1/reviews')) {
        return jsonResponse({
          summary: { totalCount: 0, positiveCount: 0, avgRatingTimes100: 500 },
          items: [],
          total: 0,
        })
      }
      if (url.includes('/api/v1/mall/spus/spu-1')) {
        return jsonResponse({
          spu: {
            id: 'spu-1',
            merchantId: 'm-1',
            title: '旗舰手机',
            subtitle: 'H5 测试',
            itemType: 'PHYSICAL',
            minPriceCents: 19900,
            maxPriceCents: 24900,
            guarantees: [],
          },
          skus: [
            {
              id: 'sku-1',
              skuCode: 'SKU-1',
              skuName: '黑色 128G',
              spec: { 颜色: '黑色', 容量: '128G' },
              salePriceCents: 19900,
              marketPriceCents: 21900,
              availableQty: 10,
              status: 'ACTIVE',
            },
          ],
        })
      }
      if (url.includes('/api/v1/mall/spus')) {
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 12 })
      }
      if (url.includes('/api/v1/mall/store/')) {
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 10 })
      }
      return jsonResponse({})
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'tok-buyer' })
    const api = createStorefrontApi({ storage, fetch: fetchMock })
    configureStorefrontApi(api)

    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/')
    await router.isReady()

    const wrapper = mount(StorefrontShell, {
      global: { plugins: [pinia, router] },
    })
    await flushPromises()

    const tabBar = wrapper.find('[data-testid="mobile-bottom-tabbar"]')
    expect(tabBar.exists()).toBe(true)
    expect(wrapper.find('[data-testid="mobile-tab-home"]').text()).toContain('首页')
    expect(wrapper.find('[data-testid="mobile-tab-category"]').text()).toContain('分类')
    expect(wrapper.find('[data-testid="mobile-tab-seckill"]').text()).toContain('秒杀')
    expect(wrapper.find('[data-testid="mobile-tab-cart"]').text()).toContain('购物车')
    expect(wrapper.find('[data-testid="mobile-cart-badge"]').text()).toBe('2')
    expect(wrapper.find('[data-testid="mobile-tab-mine"]').text()).toContain('我的')

    await router.push('/products/spu-1')
    await flushPromises()
    expect(wrapper.find('[data-testid="mobile-bottom-tabbar"]').exists()).toBe(false)

    await router.push('/mine')
    await flushPromises()
    expect(wrapper.find('[data-testid="mobile-bottom-tabbar"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="mine-view"]').exists()).toBe(true)
  })

  it('captures inviteCode from URL query and calls bindDistributorReferrer after authentication', async () => {
    const bindCalls: string[] = []
    const api = {
      bindDistributorReferrer: vi.fn(async (payload: { inviteCode: string }) => {
        bindCalls.push(payload.inviteCode)
        return {
          memberId: '2001',
          inviteCode: 'INV-SELF',
          parentMemberId: '1001',
          grandparentMemberId: null,
          totalCommissionCents: 0,
          frozenCommissionCents: 0,
          availableCommissionCents: 0,
        }
      }),
    }

    expect(captureInviteCodeFromQuery({ inviteCode: 'INV-REF-888' })).toBe('INV-REF-888')
    expect(getPendingInviteCode()).toBe('INV-REF-888')

    const bound = await bindPendingInviteCodeIfAny(api)
    expect(bound).toBe(true)
    expect(bindCalls).toEqual(['INV-REF-888'])
    expect(getPendingInviteCode()).toBe('')
  })

  it('renders mobile SKU drawer trigger, sticky action bar, and share card with inviteCode on ProductDetailView', async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/admin/merchants')) {
        return jsonResponse({ status: 401, errorCode: 'UNAUTHORIZED', message: 'Auth required' }, 401)
      }
      if (url.endsWith('/api/v1/mall/store/me')) {
        return jsonResponse(sampleMember)
      }
      if (url.endsWith('/api/v1/mall/distribution/me')) {
        return jsonResponse({
          memberId: '2001',
          inviteCode: 'INV2001',
          parentMemberId: null,
          grandparentMemberId: null,
          totalCommissionCents: 0,
          frozenCommissionCents: 0,
          availableCommissionCents: 0,
        })
      }
      if (url.includes('/api/v1/mall/spus/spu-99/reviews')) {
        return jsonResponse({
          summary: { totalCount: 0, positiveCount: 0, avgRatingTimes100: 500 },
          items: [],
          total: 0,
        })
      }
      if (url.includes('/api/v1/mall/spus/spu-99')) {
        return jsonResponse({
          spu: {
            id: 'spu-99',
            merchantId: 'm-1',
            title: 'H5 折叠屏手机',
            subtitle: '轻薄旗舰',
            itemType: 'PHYSICAL',
            minPriceCents: 599900,
            maxPriceCents: 699900,
            guarantees: [{ id: 'g-1', name: '7天无理由', description: '支持七天无理由退货' }],
          },
          skus: [
            {
              id: 'sku-99a',
              skuCode: 'SKU-99A',
              skuName: '星耀黑 256G',
              spec: { 颜色: '星耀黑', 容量: '256G' },
              salePriceCents: 599900,
              marketPriceCents: 629900,
              availableQty: 5,
              status: 'ACTIVE',
            },
          ],
        })
      }
      if (url.includes('/api/v1/mall/favorites/spu-99')) {
        return jsonResponse({ favorited: false })
      }
      if (url.includes('/api/v1/mall/coupons/templates')) {
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 20 })
      }
      return jsonResponse({})
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'tok-buyer' })
    const api = createStorefrontApi({ storage, fetch: fetchMock })
    configureStorefrontApi(api)
    const auth = useMemberAuthStore()
    await auth.ensurePathProbe()

    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/products/spu-99')
    await router.isReady()

    const wrapper = mount(ProductDetailView, {
      global: {
        plugins: [pinia, router],
        stubs: {
          teleport: true,
          DialogPortal: { template: '<div><slot /></div>' },
        },
      },
    })
    await flushPromises()

    expect(wrapper.find('[data-testid="mobile-product-action-bar"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="mobile-open-sku-drawer"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="mobile-open-service-coupon-drawer"]').exists()).toBe(true)

    await wrapper.find('[data-testid="mobile-bar-add-cart"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="mobile-sku-drawer"]').exists()).toBe(true)

    await wrapper.find('[data-testid="share-product-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="share-link-url"]').text()).toContain('inviteCode=INV2001')
  })

  it('renders mobile sticky checkout bar, address drawer, and coupon drawer on CheckoutView', async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/admin/merchants')) {
        return jsonResponse({ status: 401, errorCode: 'UNAUTHORIZED', message: 'Auth required' }, 401)
      }
      if (url.endsWith('/api/v1/mall/members/me')) {
        return jsonResponse(sampleMember)
      }
      if (url.includes('/api/v1/mall/coupons/mine')) {
        return jsonResponse({ items: [] })
      }
      if (url.endsWith('/api/v1/mall/payment-channels')) {
        return jsonResponse({ items: [] })
      }
      if (url.endsWith('/api/v1/mall/addresses')) {
        return jsonResponse({
          items: [
            {
              id: 'addr-1',
              receiverName: '李买家',
              receiverMobile: '13800138000',
              provinceName: '浙江省',
              cityName: '杭州市',
              districtName: '西湖区',
              detailAddress: '文三路 99 号',
              isDefault: true,
            },
          ],
        })
      }
      if (url.endsWith('/api/v1/mall/cart')) {
        return jsonResponse({ items: [] })
      }
      if (url.endsWith('/api/v1/mall/orders/preview')) {
        return jsonResponse({
          groups: [
            {
              merchantId: '0',
              goodsAmountCents: 19900,
              shippingAmountCents: 0,
              payableAmountCents: 19900,
              lines: [
                {
                  skuId: 'sku-1',
                  spuTitle: '旗舰手机',
                  skuName: '黑色 128G',
                  quantity: 1,
                  payableAmountCents: 19900,
                  totalDiscountCents: 0,
                },
              ],
            },
          ],
          goodsAmountCents: 19900,
          shippingAmountCents: 0,
          platformDiscountCents: 0,
          merchantDiscountCents: 0,
          payAmountCents: 19900,
        })
      }
      return jsonResponse({})
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'tok-buyer' })
    const api = createStorefrontApi({ storage, fetch: fetchMock })
    configureStorefrontApi(api)

    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/checkout')
    await router.isReady()

    const wrapper = mount(CheckoutView, {
      global: {
        plugins: [pinia, router],
        stubs: { teleport: true },
      },
    })
    await flushPromises()

    expect(wrapper.find('[data-testid="mobile-checkout-bar"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="mobile-place-order-btn"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="mobile-open-address-drawer"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="mobile-open-coupon-drawer"]').exists()).toBe(true)
  })

  it('renders distribution share poster card and supports HomeView loadMoreSpus', async () => {
    let pageCalls = 0
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/admin/merchants')) {
        return jsonResponse({ status: 401, errorCode: 'UNAUTHORIZED', message: 'Auth required' }, 401)
      }
      if (url.endsWith('/api/v1/mall/distribution/me')) {
        return jsonResponse({
          memberId: '2001',
          inviteCode: 'INV-SHARE-99',
          parentMemberId: null,
          grandparentMemberId: null,
          totalCommissionCents: 1000,
          frozenCommissionCents: 200,
          availableCommissionCents: 800,
        })
      }
      if (url.includes('/api/v1/mall/distribution/orders')) {
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 10 })
      }
      if (url.includes('/api/v1/mall/categories')) {
        return jsonResponse({ items: [] })
      }
      if (url.includes('/api/v1/mall/ops/slots') || url.includes('/api/v1/mall/seckill/activities')) {
        return jsonResponse({ items: [] })
      }
      if (url.includes('/api/v1/mall/spus/search') || url.includes('/api/v1/mall/spus')) {
        pageCalls += 1
        return jsonResponse({
          items: [
            {
              id: `spu-${pageCalls}`,
              merchantId: '0',
              title: `商品 ${pageCalls}`,
              itemType: 'PHYSICAL',
              minPriceCents: 1000,
              maxPriceCents: 1000,
            },
          ],
          total: 2,
          page: pageCalls,
          pageSize: 12,
          facets: { categories: [], merchants: [], guarantees: [] },
        })
      }
      return jsonResponse({})
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'tok-buyer' })
    const api = createStorefrontApi({ storage, fetch: fetchMock })
    configureStorefrontApi(api)

    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/distribution')
    await router.isReady()

    const distWrapper = mount(DistributionView, {
      global: { plugins: [pinia, router] },
    })
    await flushPromises()
    expect(distWrapper.find('[data-testid="distribution-share-card"]').exists()).toBe(true)
    expect(distWrapper.find('[data-testid="distribution-share-url"]').text()).toContain('inviteCode=INV-SHARE-99')

    await router.push('/')
    await flushPromises()
    const homeWrapper = mount(HomeView, {
      global: { plugins: [pinia, router] },
    })
    await flushPromises()
    const loadMoreBtn = homeWrapper.find('[data-testid="mobile-load-more-btn"]')
    expect(loadMoreBtn.exists()).toBe(true)
    await loadMoreBtn.trigger('click')
    await flushPromises()
    expect(homeWrapper.find('[data-testid="product-card-spu-1"]').exists()).toBe(true)
    expect(homeWrapper.find('[data-testid="product-card-spu-2"]').exists()).toBe(true)
  })
})
