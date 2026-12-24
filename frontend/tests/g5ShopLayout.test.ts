import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createRealmTokenStore, type StorageLike } from '@ledgermall/api'
import { createMerchantApi } from '@merchant/api/merchantClient'
import { configureMerchantApi } from '@merchant/stores/auth'
import ShopLayoutView from '@merchant/views/operations/ShopLayoutView.vue'
import { createStorefrontApi } from '@storefront/api/storefrontClient'
import { configureStorefrontApi } from '@storefront/stores/auth'
import ShopView from '@storefront/views/shop/ShopView.vue'
import ShopLayoutBlocks from '@storefront/views/shop/ShopLayoutBlocks.vue'
import { createTestRouterHistory, createStorefrontRouter } from '@storefront/router'
import { installUni, mountPage, type UniRequest } from './miniappHarness'
import ShopPage from '../apps/miniapp/src/pages/shop/index.vue'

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

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

const SHOP_DOC = {
  schemaVersion: 1,
  components: [
    { type: 'NAV', title: '店铺导航', items: [
      { label: '本店分类', target: 'CATEGORY', targetId: '31' },
      { label: '店铺券', target: 'COUPON', targetId: '71' },
    ] },
    { type: 'COUPON', title: '店铺券', items: [
      { label: '领取', target: 'COUPON', targetId: '71' },
    ] },
    { type: 'PRODUCT', title: '本店热卖', items: [
      { label: '本店在售', target: 'PRODUCT', targetId: '11' },
      { label: '别家商品', target: 'PRODUCT', targetId: '22' },
    ] },
  ],
} as const

function spuDetail(merchantId: string) {
  return {
    spu: { id: '11', merchantId, title: '本店商品', itemType: 'PHYSICAL', minPriceCents: 600, maxPriceCents: 600 },
    skus: [{ id: '1', spuId: '11', skuCode: 'S1', skuName: '规格', spec: {}, salePriceCents: 600, marketPriceCents: 600, weightGrams: 0, status: 'ON_SALE', availableQty: 9 }],
  }
}

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('Merchant 店铺装修编辑器', () => {
  it('加载本店草稿并写回 merchant 域接口，无需传递 merchantId', async () => {
    let savedDraft: unknown = null
    let published: unknown = null
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = (input instanceof Request ? input.method : init?.method) ?? 'GET'
      if (url.endsWith('/api/v1/mall/merchant/home-layout') && method === 'GET') {
        return jsonResponse({
          draft: { version: 1, document: SHOP_DOC, images: { '5': 'http://cdn/a.png' } },
          liveVersion: 1,
          history: [{ version: 1, action: 'PUBLISH', sourceVersion: 1, operatorId: '9', createdAt: '2026-01-01T00:00:00Z' }],
        })
      }
      if (url.endsWith('/api/v1/mall/merchant/home-layout') && method === 'PUT') {
        savedDraft = JSON.parse(String(init?.body ?? (input instanceof Request ? await input.clone().text() : '')))
        return jsonResponse({ version: 2, document: SHOP_DOC, images: { '5': 'http://cdn/a.png' } })
      }
      if (url.endsWith('/api/v1/mall/merchant/home-layout/publish') && method === 'POST') {
        published = JSON.parse(String(init?.body ?? (input instanceof Request ? await input.clone().text() : '')))
        return jsonResponse({ version: 2, document: SHOP_DOC, images: {} })
      }
      if (url.endsWith('/api/v1/mall/merchant/home-layout/preview-ticket') && method === 'POST') {
        return jsonResponse({ ticket: 'b'.repeat(32), expiresAt: '2026-01-01T00:05:00.000Z' })
      }
      if (url.includes('/api/v1/mall/merchant/media/library')) {
        return jsonResponse({ items: [{ id: '5', fileName: 'a-banner.png', url: 'http://cdn/a.png', category: 'campaign', references: 1 }], categories: ['campaign'], hasMore: false })
      }
      return jsonResponse({}, 404)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    const api = createMerchantApi({ baseUrl: 'http://127.0.0.1:8080', storage, fetch: fetchMock as never })
    api.tokenStore.setSession({ accessToken: 'tok-merchant', sessionId: 'sess-1' })
    configureMerchantApi(api)

    const wrapper = mount(ShopLayoutView)
    await flushPromises()

    expect(wrapper.text()).toContain('草稿版本 1')
    expect(wrapper.text()).toContain('回滚到此版本')
    await wrapper.get('[data-testid="layout-save"]').trigger('click')
    await flushPromises()
    expect(savedDraft).toMatchObject({ version: 1 })
    await wrapper.get('[data-testid="layout-publish"]').trigger('click')
    await flushPromises()
    expect(published).toMatchObject({ version: 2, liveVersion: 1 })
  })
})

describe('Storefront 店铺页渲染商户布局', () => {
  it('按顺序渲染店铺导航/商品并跳过别家商品，分类导航触发店铺筛选', async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.includes('/api/v1/mall/spus/22')) return jsonResponse({}, 404)
      if (url.includes('/api/v1/mall/spus/11')) return jsonResponse(spuDetail('77'))
      if (url.includes('/api/v1/mall/coupons/templates')) {
        return jsonResponse({ items: [{ id: '71', name: '店铺满减券', thresholdCents: 2000, discountValue: 300, status: 'ACTIVE', issuedQty: 0, totalQuota: 10 }], hasMore: false })
      }
      return jsonResponse({})
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'tok' })
    configureStorefrontApi(createStorefrontApi({ storage, fetch: fetchMock as never }))
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/')
    await router.isReady()

    const wrapper = mount(ShopLayoutBlocks, {
      global: { plugins: [pinia, router] },
      props: {
        layout: { version: 1, document: SHOP_DOC, images: {} },
        merchantId: '77',
      },
    })
    await flushPromises()
    await flushPromises()

    expect(wrapper.find('[data-testid="shop-layout-nav"]').exists()).toBe(true)
    const productBlock = wrapper.find('[data-testid="shop-layout-product"]')
    expect(productBlock.exists()).toBe(true)
    expect(productBlock.text()).toContain('本店商品')
    expect(productBlock.text()).toContain('库存 9')
    expect(productBlock.text()).not.toContain('别家商品')
    expect(wrapper.find('[data-testid="shop-layout-coupon"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('店铺满减券')

    // Category nav entry delegates to the shop page filter
    await wrapper.findAll('[data-testid="shop-layout-nav"] button')[0]!.trigger('click')
    expect(wrapper.emitted('category')?.[0]).toEqual(['31'])
  })

  it('未装修店铺保持原布局头部', async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/shops/77/home-layout')) return jsonResponse({ version: 0 })
      if (url.endsWith('/api/v1/mall/shops/77')) {
        return jsonResponse({
          merchantId: '77', merchantCode: 'G5_A', merchantName: 'G5店铺A', merchantType: 'B2B2C', status: 'ACTIVE',
          onSaleSpuCount: 0, totalSoldQty: 0,
        })
      }
      if (url.includes('/shops/77/spus')) return jsonResponse({ items: [], total: 0, page: 1, pageSize: 12 })
      if (url.includes('/api/v1/mall/merchants/77')) return jsonResponse({})
      return jsonResponse({})
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'tok' })
    configureStorefrontApi(createStorefrontApi({ storage, fetch: fetchMock as never }))
    const { createTestRouterHistory, createStorefrontRouter } = await import('@storefront/router')
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/shops/77')
    await router.isReady()

    const wrapper = mount(ShopView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    await flushPromises()
    expect(wrapper.find('[data-testid="shop-header-card"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="shop-layout-blocks"]').exists()).toBe(false)
  })
})

describe('小程序店铺页渲染商户布局', () => {
  it('消费 G5 协议渲染本店内容，未装修回退店铺商品列表', async () => {
    const requests: UniRequest[] = []
    const { uni } = installUni((req) => requests.push(req))
    const { wrapper, events } = mountPage(ShopPage, { merchantId: '77' })


    async function respond(path: string, data: unknown, statusCode = 200) {
      await flushPromises()
      await flushPromises()
      const req = requests.find((r) => new URL(r.url).pathname.endsWith(path))
      if (!req) throw new Error(`未收到请求 ${path}`)
      req.success({ statusCode, data })
      await flushPromises()
    }

    await respond('/shops/77', { merchantId: '77', merchantName: 'G5店铺A' })
    await respond('/shops/77/home-layout', {
      version: 1,
      document: SHOP_DOC,
      images: {},
    })
    await respond('/spus/11', spuDetail('77'))
    await respond('/coupons/templates', { items: [{ id: '71', name: '店铺满减券', thresholdCents: 2000, discountValue: 300, status: 'ACTIVE', issuedQty: 0, totalQuota: 10, merchantId: '77' }], hasMore: false })
    await respond('/spus/22', {}, 404)
    await respond('/shops/77/spus', { items: [], total: 0, page: 1, pageSize: 20 })

    expect(wrapper.find('[data-testid="mini-shop-nav-0"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('本店商品')
    expect(wrapper.text()).toContain('库存 9')
    expect(wrapper.text()).not.toContain('别家商品')

    // Category nav navigates back into the shop page with the category filter
    await wrapper.get('[data-testid="mini-shop-nav-0"]').trigger('tap')
    expect(uni.redirectTo).toHaveBeenCalledWith({ url: '/pages/shop/index?merchantId=77&categoryId=31' })
    events.unload()

    // Unpublished -> plain shop product list
    const fallbackRequests: UniRequest[] = []
    installUni((req) => fallbackRequests.push(req))
    const fallbackPage = mountPage(ShopPage, { merchantId: '88' })
    await flushPromises()
    const layoutReq = fallbackRequests.find((r) => new URL(r.url).pathname.endsWith('/shops/88/home-layout'))
    layoutReq?.success({ statusCode: 200, data: { version: 0 } })
    await flushPromises()
    expect(fallbackPage.wrapper.text()).toContain('商品')
    expect(fallbackPage.wrapper.find('[data-testid="mini-shop-nav-0"]').exists()).toBe(false)
    fallbackPage.events.unload()
  })
})
