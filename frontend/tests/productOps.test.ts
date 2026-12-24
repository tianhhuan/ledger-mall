import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import type { StorageLike } from '@ledgermall/api'
import { createAdminApi, type CurrentUserResponse } from '@/api/adminClient'
import { configureAdminApi, useAuthStore } from '@/stores/auth'
import SpuCreateDialog from '@/views/catalog/SpuCreateDialog.vue'
import ProductsView from '@/views/catalog/ProductsView.vue'

function memoryStorage(): StorageLike {
  const map = new Map<string, string>()
  return {
    get length() { return map.size },
    key: (i) => Array.from(map.keys())[i] ?? null,
    getItem: (k) => map.get(k) ?? null,
    setItem: (k, v) => { map.set(k, v) },
    removeItem: (k) => { map.delete(k) },
  }
}
const json = (data: unknown, status = 200) =>
  new Response(JSON.stringify(data), { status, headers: { 'Content-Type': 'application/json' } })
const user: CurrentUserResponse = {
  sessionId: 's-1', roles: [],
  permissions: ['mall:product:read', 'mall:product:write'],
  profile: {
    id: '1', username: 'admin', nickname: 'Admin', email: null, phone: null, gender: 'UNKNOWN',
    deptId: null, avatarUrl: null, isSuperAdmin: true, pwdResetAt: null,
    updatedAt: '2026-01-01T00:00:00.000Z',
  },
}
function configure(fetchMock: typeof fetch) {
  const pinia = createPinia()
  setActivePinia(pinia)
  const api = createAdminApi({ baseUrl: 'http://localhost', storage: memoryStorage(), fetch: fetchMock })
  api.tokenStore.setSession({ accessToken: 'admin-jwt' })
  configureAdminApi(api)
  const auth = useAuthStore(pinia)
  auth.user = user
  auth.bootstrapped = true
  return pinia
}
const tpl = {
  id: '1', tenantId: 'default', merchantId: '0', name: '服装模板',
  dimensions: [{ name: '颜色', values: ['黑', '白'] }, { name: '尺码', values: ['S', 'M'] }],
  version: 1, createdBy: '1', createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z',
}

describe('商品规格模板、复制草稿与批量上下架 UI', () => {
  it('Admin 商品编辑器保存/套用规格模板并预览矩阵生成 SKU 草稿', async () => {
    const bodies: Array<{ path: string; body?: unknown }> = []
    const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
      const req = input as Request
      const method = (init?.method ?? req.method ?? 'GET').toUpperCase()
      const url = new URL(req.url)
      const raw = init?.body ? String(init.body) : await req.clone().text()
      const body = raw ? JSON.parse(raw) : undefined
      bodies.push({ path: url.pathname, body })
      if (url.pathname === '/api/v1/mall/admin/spec-templates' && method === 'GET') return json({ items: [] })
      if (url.pathname === '/api/v1/mall/admin/spec-templates' && method === 'POST') {
        return json({ ...tpl, id: '2', name: body.name, dimensions: body.dimensions }, 201)
      }
      if (url.pathname === '/api/v1/mall/admin/spec-templates/preview') {
        return json({
          dimensions: body.dimensions,
          combinationCount: 2,
          items: [
            { spec: { 颜色: '黑', 尺码: 'S' }, specKey: '{"尺码":"S","颜色":"黑"}' },
            { spec: { 颜色: '白', 尺码: 'M' }, specKey: '{"尺码":"M","颜色":"白"}' },
          ],
        })
      }
      throw new Error(`Unexpected URL: ${method} ${url.pathname}`)
    })
    const pinia = configure(fetchMock)
    const wrapper = mount(SpuCreateDialog, {
      props: { open: false, categories: [{ id: '10', name: '服装', categoryCode: 'CLOTH', level: 1, path: '/10/', parentId: '0', sortOrder: 1, status: 'ACTIVE', version: 1, createdAt: tpl.createdAt, updatedAt: tpl.updatedAt }], shippingTemplates: [] },
      global: { plugins: [pinia], stubs: { DialogPortal: { template: '<div><slot /></div>' } } },
    })
    await wrapper.setProps({ open: true })
    await flushPromises()
    await wrapper.get('[data-testid="spec-template-name"]').setValue('新模板')
    await wrapper.get('[data-testid="spec-dim-name-0"]').setValue('颜色')
    await wrapper.get('[data-testid="spec-dim-values-0"]').setValue('黑,白')
    await wrapper.get('[data-testid="spec-template-save-btn"]').trigger('click')
    await flushPromises()
    expect(bodies.find((b) => b.path === '/api/v1/mall/admin/spec-templates' && b.body)?.body).toEqual({
      name: '新模板', dimensions: [{ name: '颜色', values: ['黑', '白'] }],
    })
    await wrapper.get('[data-testid="spec-matrix-preview-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="spec-matrix-preview"]').text()).toContain('2 个 SKU')
    await wrapper.get('[data-testid="spec-matrix-apply-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.findAll('[data-testid="sku-code-input"]')).toHaveLength(2)
    expect((wrapper.findAll('[data-testid="sku-code-input"]')[0]!.element as HTMLInputElement).value).toMatch(/^SKU-\d+$/)
    wrapper.unmount()
  })

  it('Admin 商品列表支持复制草稿与批量上下架逐项反馈', async () => {
    let batchBody: unknown
    let copyCalls = 0
    const spu = {
      id: '101', tenantId: 'default', merchantId: '0', spuCode: 'SPU-101', categoryId: '10',
      title: '商品A', itemType: 'PHYSICAL', saleStatus: 'ON_SALE', auditStatus: 'APPROVED',
      minPriceCents: 1000, maxPriceCents: 1000, version: 3,
      createdAt: tpl.createdAt, updatedAt: tpl.updatedAt,
    }
    const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
      const req = input as Request
      const method = (init?.method ?? req.method ?? 'GET').toUpperCase()
      const url = new URL(req.url)
      if (url.pathname === '/api/v1/mall/admin/categories') return json({ items: [] })
      if (url.pathname === '/api/v1/mall/admin/shipping-templates') return json({ items: [], total: 0, page: 1, pageSize: 100 })
      if (url.pathname === '/api/v1/mall/admin/spus' && method === 'GET') return json({ items: [spu], total: 1, page: 1, pageSize: 20 })
      if (url.pathname === '/api/v1/mall/admin/spus/101/copy' && method === 'POST') {
        copyCalls += 1
        return json({ spu: { ...spu, id: '102', spuCode: 'SPU-101-COPY-1', title: '商品A (副本)', saleStatus: 'DRAFT', auditStatus: 'NOT_SUBMITTED', version: 1 }, skus: [] }, 201)
      }
      if (url.pathname === '/api/v1/mall/admin/spus/batch-sale-status' && method === 'POST') {
        batchBody = JSON.parse(await req.clone().text())
        return json({
          successCount: 0, failedCount: 1,
          items: [{ spuId: '101', success: false, errorCode: 'MALL_OPTIMISTIC_LOCK_CONFLICT', errorMessage: 'version conflict', currentVersion: 4 }],
        })
      }
      throw new Error(`Unexpected URL: ${method} ${url.pathname}`)
    })
    const pinia = configure(fetchMock)
    const wrapper = mount(ProductsView, {
      global: {
        plugins: [pinia],
        stubs: { SpuCreateDialog: true, SpuEditDialog: true, SpuAuditDialog: true, SpuDetailDrawer: true },
      },
    })
    await flushPromises()
    await wrapper.get('[data-testid="select-spu-101"]').setValue(true)
    await wrapper.get('[data-testid="batch-sale-status-select"]').setValue('OFF_SALE')
    await wrapper.get('[data-testid="batch-sale-submit-btn"]').trigger('click')
    await flushPromises()
    expect(batchBody).toEqual({ saleStatus: 'OFF_SALE', items: [{ spuId: '101', expectedVersion: 3 }] })
    expect(wrapper.get('[data-testid="batch-sale-result"]').text()).toContain('MALL_OPTIMISTIC_LOCK_CONFLICT')
    expect(wrapper.get('[data-testid="batch-sale-result"]').text()).toContain('v4')
    await wrapper.get('[data-testid="copy-spu-101"]').trigger('click')
    await flushPromises()
    expect(copyCalls).toBe(1)
    wrapper.unmount()
  })
})
