import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createRealmTokenStore, type StorageLike } from '@ledgermall/api'
import {
  LAYOUT_COMPONENT_META,
  layoutTargetMiniappUrl,
  layoutTargetOf,
  layoutTargetWebPath,
  validateLayoutDocument,
  type MallLayoutDocument,
} from '@ledgermall/api'
import { createAdminApi } from '../apps/admin/src/api/adminClient'
import { configureAdminApi, useAuthStore } from '../apps/admin/src/stores/auth'
import HomeLayoutView from '../apps/admin/src/views/ops/HomeLayoutView.vue'
import { LayoutEditor } from '@ledgermall/ui'
import { createStorefrontApi } from '@storefront/api/storefrontClient'
import { configureStorefrontApi } from '@storefront/stores/auth'
import HomeView from '@storefront/views/catalog/HomeView.vue'
import { installUni, mountPage, type UniRequest } from './miniappHarness'
import IndexPage from '../apps/miniapp/src/pages/index/index.vue'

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

function validDocument(): MallLayoutDocument {
  return {
    schemaVersion: 1,
    components: [
      { type: 'NAV', title: '导航', items: [{ label: '分类', target: 'CATEGORY', targetId: '7' }] },
      { type: 'SEARCH', title: '搜索', items: [] },
    ],
  }
}

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('共享布局协议校验与跳转解析', () => {
  it('放行合法文档并拒绝未知组件、脚本、非法跳转与缺图轮播', () => {
    expect(validateLayoutDocument(validDocument())).toEqual([])
    expect(validateLayoutDocument({
      schemaVersion: 1,
      components: [{ type: 'IFRAME', title: 'x', items: [] }],
    } as unknown as MallLayoutDocument)[0]).toContain('未知组件')
    expect(validateLayoutDocument({
      schemaVersion: 1,
      components: [{ type: 'NAV', title: '<script>alert(1)</script>', items: [{ label: 'a', target: 'PRODUCT', targetId: '1' }] }],
    })[0]).toContain('纯文本')
    expect(validateLayoutDocument({
      schemaVersion: 1,
      components: [{ type: 'NAV', title: 'x', items: [{ label: 'a', target: 'IFRAME', targetId: '1' }] }],
    })[0]).toContain('非法跳转目标')
    expect(validateLayoutDocument({
      schemaVersion: 1,
      components: [{ type: 'NOTICE', title: 'x', items: [{ label: 'a', target: 'PRODUCT', targetId: '1' }] }],
    })[0]).toContain('公告组件仅可跳转文章')
    expect(validateLayoutDocument({
      schemaVersion: 1,
      components: [{ type: 'SEARCH', title: 'x', items: [{ label: 'a', target: 'SEARCH' }] }],
    })[0]).toContain('搜索组件不能包含跳转项')
    expect(validateLayoutDocument({
      schemaVersion: 1,
      components: [{ type: 'CAROUSEL', title: 'x', items: [{ label: 'a', target: 'PRODUCT', targetId: '1' }] }],
    })[0]).toContain('轮播图必须选择素材库图片')
    expect(validateLayoutDocument({
      schemaVersion: 1,
      components: [{ type: 'NAV', title: 'x', items: [{ label: 'a', target: 'PRODUCT', targetId: '-1' }] }],
    })[0]).toContain('正整数')
  })

  it('两端跳转解析覆盖商品、文章、分类、优惠券、秒杀与搜索', () => {
    expect(layoutTargetWebPath(layoutTargetOf({ label: 'p', target: 'PRODUCT', targetId: '9' }))).toBe('/products/9')
    expect(layoutTargetWebPath(layoutTargetOf({ label: 'a', target: 'ARTICLE', targetId: '3' }))).toBe('/articles/3?kind=ARTICLE')
    expect(layoutTargetWebPath(layoutTargetOf({ label: 'c', target: 'CATEGORY', targetId: '7' }))).toBe('/?categoryId=7')
    expect(layoutTargetWebPath(layoutTargetOf({ label: 'c', target: 'COUPON' }))).toBe('/coupons')
    expect(layoutTargetWebPath(layoutTargetOf({ label: 's', target: 'SECKILL', targetId: '2' }))).toBe('/seckill/2')
    expect(layoutTargetWebPath(layoutTargetOf({ label: '耳机', target: 'SEARCH' }))).toBe('/?keyword=%E8%80%B3%E6%9C%BA')
    expect(layoutTargetMiniappUrl(layoutTargetOf({ label: 'p', target: 'PRODUCT', targetId: '9' }))).toBe('/pages/product/detail?id=9')
    expect(layoutTargetMiniappUrl(layoutTargetOf({ label: 'a', target: 'ARTICLE', targetId: '3' }))).toBe('/pages/articles/index?id=3&kind=ARTICLE')
    expect(layoutTargetMiniappUrl(layoutTargetOf({ label: 'c', target: 'CATEGORY', targetId: '7' }))).toBe('/pages/discover/index?categoryId=7')
    expect(layoutTargetMiniappUrl(layoutTargetOf({ label: 'c', target: 'COUPON' }))).toBe('/pages/member/coupons')
    expect(layoutTargetMiniappUrl(layoutTargetOf({ label: 's', target: 'SECKILL', targetId: '2' }))).toBe('/pages/seckill/index')
    expect(LAYOUT_COMPONENT_META).toHaveLength(7)
  })
})

describe('Admin 首页装修编辑器', () => {
  it('加载草稿与历史、保存草稿、发布与回滚', async () => {
    let savedDraft: unknown = null
    let published: unknown = null
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = (input instanceof Request ? input.method : init?.method) ?? 'GET'
      if (url.endsWith('/api/v1/mall/admin/home-layout') && method === 'GET') {
        return jsonResponse({
          draft: {
            version: 2,
            document: validDocument(),
            images: { '5': 'http://cdn/banner.png' },
          },
          liveVersion: 1,
          history: [
            { version: 1, action: 'PUBLISH', sourceVersion: 2, operatorId: '1', createdAt: '2026-01-01T00:00:00Z' },
          ],
        })
      }
      if (url.endsWith('/api/v1/mall/admin/home-layout') && method === 'PUT') {
        savedDraft = JSON.parse(String(init?.body ?? (input instanceof Request ? await input.clone().text() : '')))
        return jsonResponse({
          version: 3,
          document: validDocument(),
          images: { '5': 'http://cdn/banner.png' },
        })
      }
      if (url.endsWith('/api/v1/mall/admin/home-layout/publish') && method === 'POST') {
        published = JSON.parse(String(init?.body ?? (input instanceof Request ? await input.clone().text() : '')))
        return jsonResponse({ version: 2, document: validDocument(), images: {} })
      }
      if (url.endsWith('/api/v1/mall/admin/home-layout/preview-ticket') && method === 'POST') {
        return jsonResponse({ ticket: 'a'.repeat(32), expiresAt: '2026-01-01T00:05:00Z' })
      }
      if (url.includes('/api/v1/mall/admin/media/library')) {
        return jsonResponse({ items: [{ id: '5', fileName: 'banner.png', url: 'http://cdn/banner.png', category: 'campaign', references: 1 }], categories: ['campaign'], hasMore: false })
      }
      return jsonResponse({}, 404)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    const api = createAdminApi({ baseUrl: 'http://127.0.0.1:8080', storage, fetch: fetchMock })
    api.tokenStore.setSession({ accessToken: 'tok-admin', sessionId: 'sess-1' })
    configureAdminApi(api)
    const auth = useAuthStore()
    auth.user = {
      profile: { id: '1', username: 'admin', displayName: 'Admin', status: 'ACTIVE', isSuperAdmin: true },
      roles: ['SUPER_ADMIN'],
      permissions: ['mall:ops-config:read', 'mall:ops-config:write'],
    } as never

    const wrapper = mount(HomeLayoutView, { global: { plugins: [pinia] } })
    await flushPromises()

    expect(wrapper.text()).toContain('草稿版本 2')
    expect(wrapper.text()).toContain('线上版本 1')
    expect(wrapper.findAll('[data-testid="layout-component"]').length).toBe(2)
    expect(wrapper.text()).toContain('回滚到此版本')

    // Publish: draft PUT + atomic publish POST with current versions
    await wrapper.find('[data-testid="layout-publish"]').trigger('click')
    await flushPromises()
    expect(savedDraft).toMatchObject({ version: 2 })
    expect(published).toMatchObject({ version: 3, liveVersion: 1 })

    // Rollback to release 1
    await wrapper.find('[data-testid="layout-rollback-1"]').trigger('click')
    await flushPromises()
    expect(published).toMatchObject({ version: 2, liveVersion: 1, restoreVersion: 1 })

    // Preview ticket
    await wrapper.find('[data-testid="layout-preview"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="layout-preview-ticket"]').text()).toBe('a'.repeat(32))

    // Invalid document blocks saving (unknown component injected locally)
    const invalidDoc = {
      schemaVersion: 1,
      components: [{ type: 'IFRAME', title: 'x', items: [] }],
    } as unknown as MallLayoutDocument
    // @ts-expect-error test mutation on the shared editor child
    wrapper.getComponent(LayoutEditor).vm.document = invalidDoc
    await flushPromises()
    expect(wrapper.find('[data-testid="layout-validation"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="layout-save"]').attributes('disabled')).toBeDefined()
  })
})

describe('Storefront 首页渲染发布布局', () => {
  function layoutBody(version: number) {
    return {
      version,
      ...(version > 0 ? {
        document: {
          schemaVersion: 1,
          components: [
            { type: 'NAV', title: '导航', items: [
              { label: '领券', target: 'COUPON' },
              { label: '新品', target: 'PRODUCT', targetId: '11' },
            ] },
            { type: 'SEARCH', title: '搜索', items: [] },
            { type: 'PRODUCT', title: '今日推荐', items: [
              { label: '在售', target: 'PRODUCT', targetId: '11' },
              { label: '下架', target: 'PRODUCT', targetId: '22' },
            ] },
          ],
        },
        images: {},
      } : {}),
    }
  }

  it('按文档顺序渲染导航/搜索/商品，跳过下架商品，未发布时回退', async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/home-layout')) return jsonResponse(layoutBody(1))
      if (url.includes('/api/v1/mall/categories')) return jsonResponse({ items: [] })
      if (url.includes('/api/v1/mall/ops/slots') || url.includes('/api/v1/mall/seckill/activities')) {
        return jsonResponse({ items: [] })
      }
      if (url.includes('/api/v1/mall/spus/11')) {
        return jsonResponse({
          spu: { id: '11', merchantId: '0', title: '实时商品', itemType: 'PHYSICAL', minPriceCents: 990, maxPriceCents: 990, mainImageUrl: 'http://cdn/x.png' },
          skus: [{ id: '1', spuId: '11', skuCode: 'S1', skuName: '规格', spec: {}, salePriceCents: 990, marketPriceCents: 990, weightGrams: 0, status: 'ON_SALE', availableQty: 7 }],
        })
      }
      if (url.includes('/api/v1/mall/spus/22')) return jsonResponse({}, 404)
      if (url.includes('/api/v1/mall/spus/search')) {
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 12, facets: { categories: [], merchants: [], guarantees: [] } })
      }
      return jsonResponse({})
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'tok' })
    const api = createStorefrontApi({ storage, fetch: fetchMock })
    configureStorefrontApi(api)
    const { createTestRouterHistory, createStorefrontRouter } = await import('@storefront/router')
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/')
    await router.isReady()

    const wrapper = mount(HomeView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    await flushPromises()

    const blocks = wrapper.find('[data-testid="home-layout-blocks"]')
    expect(blocks.exists()).toBe(true)
    expect(wrapper.find('[data-testid="layout-block-nav"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="layout-block-search"]').exists()).toBe(true)
    const productBlock = wrapper.find('[data-testid="layout-block-product"]')
    expect(productBlock.exists()).toBe(true)
    expect(productBlock.text()).toContain('实时商品')
    expect(productBlock.text()).toContain('库存 7')
    expect(productBlock.text()).not.toContain('下架')
    // Document order: NAV block appears before PRODUCT block
    const html = wrapper.html()
    expect(html.indexOf('layout-block-nav')).toBeGreaterThan(-1)
    expect(html.indexOf('layout-block-nav')).toBeLessThan(html.indexOf('layout-block-product'))
    expect(html.indexOf('layout-block-search')).toBeLessThan(html.indexOf('layout-block-product'))

    // Search from the layout block feeds the catalog query
    await wrapper.find('[data-testid="layout-search-input"]').setValue('耳机')
    await wrapper.find('[data-testid="layout-search-btn"]').trigger('submit')
    await flushPromises()
    const searchCall = fetchMock.mock.calls.map((c) => reqUrl(c[0] as RequestInfo | URL))
      .filter((u) => u.includes('/spus/search'))
      .pop() ?? ''
    expect(searchCall).toContain('keyword=')

    // Version 0 keeps the ops/slots fallback
    const fallbackFetch = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/home-layout')) return jsonResponse(layoutBody(0))
      if (url.includes('/api/v1/mall/categories')) return jsonResponse({ items: [] })
      if (url.includes('/api/v1/mall/ops/slots') || url.includes('/api/v1/mall/seckill/activities')) {
        return jsonResponse({ items: [] })
      }
      if (url.includes('/api/v1/mall/spus/search') || url.includes('/api/v1/mall/spus')) {
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 12, facets: { categories: [], merchants: [], guarantees: [] } })
      }
      return jsonResponse({})
    })
    const api2 = createStorefrontApi({ storage, fetch: fallbackFetch })
    configureStorefrontApi(api2)
    const fallback = mount(HomeView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    await flushPromises()
    expect(fallback.find('[data-testid="home-layout-blocks"]').exists()).toBe(false)
    expect(fallback.find('[data-testid="home-ops-slots"]').exists()).toBe(false)
  })
})

describe('小程序首页渲染发布布局', () => {
  it('消费 G3 协议并按顺序渲染，未发布回退运营位', async () => {
    const requests: UniRequest[] = []
    const { uni } = installUni((req) => requests.push(req))
    const { wrapper, events } = mountPage(IndexPage)

    async function respond(path: string, data: unknown, statusCode = 200) {
      await flushPromises()
      const req = requests.find((r) => new URL(r.url).pathname.endsWith(path))
      if (!req) throw new Error(`未收到请求 ${path}`)
      req.success({ statusCode, data })
      await flushPromises()
    }

    await respond('/home-layout', {
      version: 1,
      document: {
        schemaVersion: 1,
        components: [
          { type: 'NAV', title: '导航', items: [{ label: '优惠券', target: 'COUPON' }, { label: '秒杀', target: 'SECKILL', targetId: '3' }] },
          { type: 'SECKILL', title: '秒杀专场', items: [{ label: '秒杀', target: 'SECKILL', targetId: '3' }] },
          { type: 'PRODUCT', title: '推荐', items: [{ label: '在售', target: 'PRODUCT', targetId: '11' }, { label: '下架', target: 'PRODUCT', targetId: '22' }] },
        ],
      },
      images: {},
    })
    await respond('/spus/11', {
      spu: { id: '11', merchantId: '0', title: '小程序商品', itemType: 'PHYSICAL', minPriceCents: 500, maxPriceCents: 500 },
      skus: [{ id: '1', spuId: '11', skuCode: 'S1', skuName: '规格', spec: {}, salePriceCents: 500, marketPriceCents: 500, weightGrams: 0, status: 'ON_SALE', availableQty: 3 }],
    })
    await respond('/seckill/activities/3', {
      activity: { id: '3', tenantId: 'default', merchantId: '0', title: '限时秒杀', startAt: '2026-01-01T00:00:00Z', endAt: '2026-01-02T00:00:00Z', status: 'ONGOING', version: 1, createdAt: '2026-01-01T00:00:00Z', updatedAt: '2026-01-01T00:00:00Z' },
      items: [{ id: '9', tenantId: 'default', activityId: '3', merchantId: '0', spuId: '11', skuId: '1', seckillPriceCents: 100, totalStock: 10, remainingStock: 5, onceLimit: 1, userTotalLimit: 1, sortOrder: 1, status: 'ACTIVE', version: 1 }],
    })
    await respond('/spus/22', {}, 404)

    expect(wrapper.find('[data-testid="mini-layout-nav-0"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="mini-layout-seckill"]').exists()).toBe(true)
    const productBlockText = wrapper.text()
    expect(productBlockText).toContain('小程序商品')
    expect(productBlockText).toContain('库存 3')
    expect(productBlockText).not.toContain('下架')
    expect(wrapper.text()).toContain('推荐')

    // NAV jump uses the miniapp target URL
    await wrapper.find('[data-testid="mini-layout-nav-0"]').trigger('tap')
    expect(uni.navigateTo).toHaveBeenCalledWith({ url: '/pages/member/coupons' })
    events.unload()

    // Unpublished -> legacy ops/slots fallback path
    const fallbackRequests: UniRequest[] = []
    installUni((req) => fallbackRequests.push(req))
    const fallbackPage = mountPage(IndexPage)
    await flushPromises()
    const layoutReq = fallbackRequests.find((r) => new URL(r.url).pathname.endsWith('/home-layout'))
    layoutReq?.success({ statusCode: 200, data: { version: 0 } })
    await flushPromises()
    const slotsReq = fallbackRequests.find((r) => new URL(r.url).pathname.endsWith('/ops/slots'))
    expect(slotsReq).toBeTruthy()
    slotsReq?.success({ statusCode: 200, data: { items: [] } })
    await flushPromises()
    expect(fallbackPage.wrapper.text()).toContain('推荐商品')
    fallbackPage.events.unload()
  })
})
