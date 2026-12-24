import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import type { StorageLike } from '@ledgermall/api'
import { createAdminApi, type CurrentUserResponse } from '@/api/adminClient'
import { configureAdminApi, useAuthStore } from '@/stores/auth'
import MemberCouponGrantsPanel from '@/views/marketing/MemberCouponGrantsPanel.vue'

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
const user: CurrentUserResponse = {
  sessionId: 's-1', roles: [],
  permissions: ['mall:coupon:read', 'mall:coupon:write', 'mall:member:read', 'mall:member:write'],
  profile: {
    id: '1', username: 'admin', nickname: 'Admin', email: null, phone: null, gender: 'UNKNOWN',
    deptId: null, avatarUrl: null, isSuperAdmin: true, pwdResetAt: null,
    updatedAt: '2026-01-01T00:00:00.000Z',
  },
}
const json = (data: unknown, status = 200) =>
  new Response(JSON.stringify(data), { status, headers: { 'Content-Type': 'application/json' } })
const batch = {
  id: '1', batchNo: 'MCG-1', tenantId: 'default', templateId: '10', templateName: '定向券',
  targetType: 'GROUP', totalCount: 2, successCount: 1, skippedCount: 0, failedCount: 1, pendingCount: 0,
  status: 'PARTIAL_FAILED', remark: '测试批次', createdBy: '1', auditId: '9', version: 2,
  createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:01.000Z',
}
const itemSuccess = { id: '1', memberId: '101', status: 'SUCCESS', couponNo: 'CPN-1', reasonCode: null, reasonMessage: null, attempts: 1, createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:01.000Z' }
const itemFailed = { id: '2', memberId: '102', status: 'FAILED', couponNo: null, reasonCode: 'MALL_COUPON_QUOTA_EXCEEDED', reasonMessage: '库存不足', attempts: 1, createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:01.000Z' }

function setup() {
  const pinia = createPinia()
  setActivePinia(pinia)
  const requests: Array<{ method: string; path: string; body?: unknown }> = []
  let created = false
  let retried = false
  const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
    const req = input as Request
    const method = (init?.method ?? req.method ?? 'GET').toUpperCase()
    const url = new URL(req.url)
    const raw = init?.body ? String(init.body) : await req.clone().text()
    const body = raw ? JSON.parse(raw) : undefined
    requests.push({ method, path: url.pathname, body })
    if (url.pathname === '/api/v1/mall/admin/coupon-templates') {
      return json({ items: [{ id: '10', name: '定向券', status: 'ACTIVE', totalQuota: 5, issuedQty: 1 }], total: 1, page: 1, pageSize: 100 })
    }
    if (url.pathname === '/api/v1/mall/admin/member-tags') return json({ items: [{ id: '1', name: '高价值', memberCount: 2 }] })
    if (url.pathname === '/api/v1/mall/admin/member-groups') return json({ items: [{ id: '2', name: '复购组', memberCount: 2 }, { id: '3', name: '新客组', memberCount: 2 }] })
    if (url.pathname === '/api/v1/mall/admin/member-coupon-grants/preview') {
      return json({ templateId: '10', templateName: '定向券', templateStatus: 'ACTIVE', targetType: 'GROUP', requestedMemberCount: 3, dedupedMemberCount: 2, memberIds: ['101', '102'] })
    }
    if (url.pathname === '/api/v1/mall/admin/member-coupon-grants' && method === 'GET') {
      const currentBatch = created
        ? { ...batch, status: retried ? 'COMPLETED' : batch.status, failedCount: retried ? 0 : 1, successCount: retried ? 2 : 1 }
        : null
      return json({ items: currentBatch ? [currentBatch] : [], total: currentBatch ? 1 : 0, page: 1, pageSize: 10 })
    }
    if (url.pathname === '/api/v1/mall/admin/member-coupon-grants' && method === 'POST') {
      created = true
      return json({ batch, items: [itemSuccess, itemFailed] }, 201)
    }
    if (url.pathname === '/api/v1/mall/admin/member-coupon-grants/MCG-1' && method === 'GET') {
      return json({ batch: { ...batch, status: retried ? 'COMPLETED' : batch.status }, items: [itemSuccess, retried ? { ...itemFailed, status: 'SUCCESS', couponNo: 'CPN-2', reasonCode: null, reasonMessage: null, attempts: 2 } : itemFailed] })
    }
    if (url.pathname === '/api/v1/mall/admin/member-coupon-grants/MCG-1/retry' && method === 'POST') {
      retried = true
      return json({ batch: { ...batch, status: 'COMPLETED', failedCount: 0, successCount: 2 }, items: [itemSuccess, { ...itemFailed, status: 'SUCCESS', couponNo: 'CPN-2', reasonCode: null, reasonMessage: null, attempts: 2 }] })
    }
    throw new Error(`Unexpected URL: ${method} ${url.pathname}`)
  })
  const api = createAdminApi({ baseUrl: 'http://localhost', storage: memoryStorage(), fetch: fetchMock })
  api.tokenStore.setSession({ accessToken: 'admin-jwt' })
  configureAdminApi(api)
  const auth = useAuthStore(pinia)
  auth.user = user
  auth.bootstrap = true
  auth.bootstrapped = true
  return { pinia, requests }
}

describe('Admin 定向发券批次面板', () => {
  it('多分组预览去重、确认冻结、展示成功/失败原因并可仅重试失败项', async () => {
    const { pinia, requests } = setup()
    const wrapper = mount(MemberCouponGrantsPanel, { global: { plugins: [pinia] } })
    await flushPromises()
    expect(wrapper.get('[data-testid="grant-confirm-btn"]').attributes('disabled')).toBeDefined()
    await wrapper.get('[data-testid="grant-target-type"]').setValue('GROUP')
    await flushPromises()
    await wrapper.get('[data-testid="grant-group-2"]').setValue(true)
    await wrapper.get('[data-testid="grant-group-3"]').setValue(true)
    await wrapper.get('[data-testid="grant-remark"]').setValue('测试批次')
    await wrapper.get('[data-testid="grant-preview-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="grant-deduped-count"]').text()).toBe('2')
    const previewReq = requests.find((r) => r.path.endsWith('/preview'))!
    expect(previewReq.body).toMatchObject({ templateId: '10', targetType: 'GROUP', targetIds: ['2', '3'] })

    await wrapper.get('[data-testid="grant-confirm-btn"]').trigger('click')
    await flushPromises()
    const createReq = requests.find((r) => r.path === '/api/v1/mall/admin/member-coupon-grants' && r.method === 'POST')!
    expect(createReq.body).toMatchObject({ templateId: '10', targetType: 'GROUP', targetIds: ['2', '3'], remark: '测试批次' })
    expect((createReq.body as { idempotencyKey: string }).idempotencyKey).toBeTruthy()
    const detail = wrapper.get('[data-testid="grant-detail"]')
    expect(detail.text()).toContain('CPN-1')
    expect(detail.text()).toContain('MALL_COUPON_QUOTA_EXCEEDED')
    expect(detail.text()).toContain('库存不足')
    expect(wrapper.get('[data-testid="grant-batch-MCG-1"]').text()).toContain('PARTIAL_FAILED')

    await wrapper.get('[data-testid="grant-retry-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="grant-item-102"]').text()).toContain('SUCCESS')
    expect(wrapper.get('[data-testid="grant-item-102"]').text()).toContain('CPN-2')
    expect(wrapper.get('[data-testid="grant-item-102"]').text()).toContain('2')
    expect(requests.filter((r) => r.path.endsWith('/retry'))).toHaveLength(1)
    wrapper.unmount()
  })
})
