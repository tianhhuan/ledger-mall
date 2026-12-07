import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const { storefrontApiMock, adminApiMock, authStoreMock, adminAuthStoreMock } = vi.hoisted(() => ({
  storefrontApiMock: {
    listCategories: vi.fn(),
    listSpus: vi.fn(),
    searchSpus: vi.fn(),
    suggestSpus: vi.fn(),
    listStoreOpsSlots: vi.fn(),
    listStoreSeckillActivities: vi.fn(),
  },
  adminApiMock: {
    listCategories: vi.fn(),
    listShippingTemplates: vi.fn(),
    listSpus: vi.fn(),
    listSearchRebuildJobs: vi.fn(),
    triggerSearchRebuild: vi.fn(),
  },
  authStoreMock: {
    deploymentPath: 'b2c',
    isAuthenticated: false,
  },
  adminAuthStoreMock: {
    hasPermission: vi.fn(() => true),
  },
}))

vi.mock('../apps/storefront/src/stores/auth', () => ({
  getStorefrontApi: () => storefrontApiMock,
  useMemberAuthStore: () => authStoreMock,
}))

vi.mock('../apps/admin/src/stores/auth', () => ({
  getAdminApi: () => adminApiMock,
  useAuthStore: () => adminAuthStoreMock,
}))

import HomeView from '../apps/storefront/src/views/catalog/HomeView.vue'
import ProductsView from '../apps/admin/src/views/catalog/ProductsView.vue'

describe('Phase C4 Search, Facets, Hot Search & Admin Rebuild UI', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    const store = new Map<string, string>()
    Object.defineProperty(window, 'localStorage', {
      configurable: true,
      value: {
        getItem: (k: string) => store.get(k) ?? null,
        setItem: (k: string, v: string) => { store.set(k, v) },
        removeItem: (k: string) => { store.delete(k) },
        clear: () => { store.clear() },
      },
    })
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('renders storefront faceted search, hot search keywords, history, and autocomplete suggestions', async () => {
    vi.useFakeTimers()
    storefrontApiMock.listCategories.mockResolvedValue([])
    storefrontApiMock.listStoreSeckillActivities.mockResolvedValue({ items: [] })
    storefrontApiMock.listStoreOpsSlots.mockResolvedValue({
      items: [
        {
          id: '10',
          tenantId: 'default',
          slotType: 'HOT_SEARCH',
          title: '降噪耳机',
          sortOrder: 1,
          status: 'ACTIVE',
          version: 1,
          createdAt: '2026-12-08T00:00:00.000Z',
          updatedAt: '2026-12-08T00:00:00.000Z',
        },
      ],
    })
    storefrontApiMock.searchSpus.mockResolvedValue({
      items: [
        {
          id: '101',
          tenantId: 'default',
          merchantId: '1',
          spuCode: 'SPU-101',
          categoryId: '1',
          title: '星辰无线降噪耳机',
          itemType: 'PHYSICAL',
          saleStatus: 'ON_SALE',
          auditStatus: 'APPROVED',
          minPriceCents: 59900,
          maxPriceCents: 59900,
          version: 1,
          createdAt: '2026-12-08T00:00:00.000Z',
          updatedAt: '2026-12-08T00:00:00.000Z',
          guarantees: [],
        },
      ],
      total: 1,
      page: 1,
      pageSize: 12,
      engine: 'MEILISEARCH',
      facets: {
        categories: [{ id: '1', name: '数码', count: 1 }],
        merchants: [{ id: '1', name: '官方旗舰店', count: 1 }],
        guarantees: [{ id: '2', name: '7天无理由退换', count: 1 }],
      },
    })
    storefrontApiMock.suggestSpus.mockResolvedValue({
      engine: 'MEILISEARCH',
      items: [{ spuId: '101', title: '星辰无线降噪耳机', minPriceCents: 59900, mainImageUrl: null }],
    })

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/', component: HomeView },
        { path: '/products/:id', component: { template: '<div />' } },
      ],
    })
    await router.push('/')
    await router.isReady()

    const wrapper = mount(HomeView, {
      global: { plugins: [router] },
    })
    await flushPromises()

    expect(storefrontApiMock.searchSpus).toHaveBeenCalled()
    expect(wrapper.find('[data-testid="search-hot-and-history"]').text()).toContain('降噪耳机')
    expect(wrapper.text()).toContain('7天无理由退换 (1)')

    const input = wrapper.find('[data-testid="catalog-search-input"]')
    await input.setValue('星辰')
    await vi.advanceTimersByTimeAsync(250)
    await flushPromises()

    expect(storefrontApiMock.suggestSpus).toHaveBeenCalledWith({ keyword: '星辰', limit: 6 })
    expect(wrapper.find('[data-testid="search-suggestions"]').text()).toContain('星辰无线降噪耳机')

    await wrapper.find('form').trigger('submit.prevent')
    await flushPromises()
    expect(wrapper.find('[data-testid="search-hot-and-history"]').text()).toContain('星辰')
  })

  it('triggers admin search index rebuild from ProductsView', async () => {
    adminApiMock.listCategories.mockResolvedValue([])
    adminApiMock.listShippingTemplates.mockResolvedValue({ items: [], total: 0, page: 1, pageSize: 100 })
    adminApiMock.listSpus.mockResolvedValue({ items: [], total: 0, page: 1, pageSize: 20 })
    adminApiMock.listSearchRebuildJobs.mockResolvedValue({
      engine: 'MEILISEARCH',
      items: [],
      total: 0,
      page: 1,
      pageSize: 1,
    })
    adminApiMock.triggerSearchRebuild.mockResolvedValue({
      jobNo: 'SRB-001',
      tenantId: 'default',
      engine: 'MEILISEARCH',
      status: 'RUNNING',
      totalCount: 5,
      processedCount: 0,
      syncedCount: 0,
      deletedCount: 0,
      failedCount: 0,
      createdAt: '2026-12-08T00:00:00.000Z',
      updatedAt: '2026-12-08T00:00:00.000Z',
    })

    const wrapper = mount(ProductsView, {
      global: {
        stubs: {
          SpuCreateDialog: true,
          SpuEditDialog: true,
          SpuAuditDialog: true,
          SpuDetailDrawer: true,
        },
      },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('检索引擎: MEILISEARCH')
    await wrapper.find('[data-testid="search-rebuild-btn"]').trigger('click')
    await flushPromises()

    expect(adminApiMock.triggerSearchRebuild).toHaveBeenCalledTimes(1)
  })
})
