import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import type { StorageLike } from '@ledgermall/api'
import type { SystemModule } from '@ledgermall/api'
import { createAdminApi, type CurrentUserResponse } from '@/api/adminClient'
import { configureAdminApi, useAuthStore } from '@/stores/auth'
import MembersView from '@/views/members/MembersView.vue'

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
  permissions: ['mall:member:read', 'mall:member:write', 'mall:b2c-loyalty:read'],
  profile: {
    id: '1', username: 'admin', nickname: 'Admin', email: null, phone: null, gender: 'UNKNOWN',
    deptId: null, avatarUrl: null, isSuperAdmin: true, pwdResetAt: null,
    updatedAt: '2026-01-01T00:00:00.000Z',
  },
}
function module(key: string): SystemModule {
  return { key, name: key, version: '1', description: '', enabled: true, builtin: true, enableFlag: null, dependencies: [] }
}
const json = (data: unknown, status = 200) =>
  new Response(JSON.stringify(data), { status, headers: { 'Content-Type': 'application/json' } })

const tag = { id: '1', tenantId: 'default', name: '高价值', color: '#0f766e', description: null, memberCount: 2, version: 1, createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z' }
const group = { id: '2', tenantId: 'default', name: '复购组', description: null, memberCount: 1, version: 1, createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z' }
const member = { id: '101', tenantId: 'default', memberNo: 'MBR-101', mobile: '139****0001', nickname: '会员甲', status: 'ACTIVE', registerChannel: 'H5', tokenVersion: 1, version: 1, createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z' }
const detail = {
  member, tags: [tag], groups: [group],
  summary: { orderCount: 1, paidOrderCount: 1, paidAmountCents: 20000, refundedAmountCents: 10000, netPaidAmountCents: 10000, afterSaleCount: 1, couponCount: 1, availableCouponCount: 1 },
}
const order = { orderNo: 'ORD-1', status: 'COMPLETED', goodsAmountCents: 20000, shippingAmountCents: 0, payableAmountCents: 20000, refundedAmountCents: 10000, netPaidAmountCents: 10000, paidAt: '2026-01-01T00:00:00.000Z', createdAt: '2026-01-01T00:00:00.000Z' }
const afterSale = { afterSaleNo: 'AS-1', orderNo: 'ORD-1', afterSaleType: 'REFUND_ONLY', status: 'REFUNDED', refundBuyerCents: 10000, createdAt: '2026-01-01T00:00:00.000Z' }
const coupon = { couponNo: 'C1', templateName: '满减券', discountType: 'FIXED_AMOUNT', thresholdCents: 1000, discountValue: 100, status: 'AVAILABLE', validFrom: '2026-01-01T00:00:00.000Z', validTo: '2030-01-01T00:00:00.000Z', createdAt: '2026-01-01T00:00:00.000Z' }

function setup(modules: SystemModule[]) {
  const pinia = createPinia()
  setActivePinia(pinia)
  let batchCalls = 0
  let loyaltyCalls = 0
  let lastListUrl = ''
  let lastBatchBody: unknown
  const deleteCalls: string[] = []
  const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
    const req = input as Request
    const method = (init?.method ?? req.method ?? 'GET').toUpperCase()
    const url = new URL(req.url)
    if (url.pathname === '/api/v1/mall/admin/member-tags' && method === 'GET') return json({ items: [tag] })
    if (url.pathname === '/api/v1/mall/admin/member-groups' && method === 'GET') return json({ items: [group] })
    if (url.pathname === '/api/v1/mall/admin/member-audit-logs') {
      return json({ items: [{ id: '9', tenantId: 'default', actorId: '1', action: 'TAG_ADD', targetType: 'TAG', targetId: '1', targetName: '高价值', memberIds: ['101', '102'], addedCount: 2, removedCount: 0, skippedCount: 0, createdAt: '2026-01-01T00:00:00.000Z' }], total: 1, page: 1, pageSize: 10 })
    }
    if (url.pathname === '/api/v1/mall/admin/member-tags/1/bindings' && method === 'POST') {
      lastBatchBody = JSON.parse(await req.text())
      batchCalls += 1
      return json({ requestedCount: 2, addedCount: batchCalls === 1 ? 2 : 0, removedCount: 0, skippedCount: batchCalls === 1 ? 0 : 2, memberIds: ['101', '102'], auditId: String(9 + batchCalls) })
    }
    if (url.pathname === '/api/v1/mall/admin/member-tags/1' && method === 'DELETE') {
      deleteCalls.push('1')
      return json({ status: 409, errorCode: 'MALL_MEMBER_TAG_IN_USE', message: '标签已被引用' }, 409)
    }
    if (url.pathname === '/api/v1/mall/admin/member-tags' && method === 'POST') return json({ ...tag, id: '3', name: '新标签', memberCount: 0 }, 201)
    if (url.pathname === '/api/v1/mall/admin/member-groups' && method === 'POST') return json({ ...group, id: '4', name: '新分组', memberCount: 0 }, 201)
    if (url.pathname === '/api/v1/mall/admin/members/101' && method === 'GET') return json(detail)
    if (url.pathname === '/api/v1/mall/admin/members/101/orders') return json({ items: [order], total: 1, page: 1, pageSize: 10 })
    if (url.pathname === '/api/v1/mall/admin/members/101/after-sales') return json({ items: [afterSale], total: 1, page: 1, pageSize: 10 })
    if (url.pathname === '/api/v1/mall/admin/members/101/coupons') return json({ items: [coupon] })
    if (url.pathname === '/api/v1/mall/admin/members' && method === 'GET') {
      lastListUrl = req.url
      return json({ items: [member], total: 1, page: 1, pageSize: 20 })
    }
    if (url.pathname === '/api/v1/mall/admin/b2c/members/101/loyalty') {
      loyaltyCalls += 1
      return json({ account: { memberId: '101', tierCode: 'SILVER', growthValue: 100, pointsBalance: 500, lifetimePointsEarned: 500, lifetimePointsSpent: 0, version: 1, createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z' }, currentTier: { tierCode: 'SILVER', tierName: '白银会员', minGrowthValue: 100, pointsRateBps: 12000, sortOrder: 2, status: 'ACTIVE', createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z' } })
    }
    throw new Error(`Unexpected URL: ${method} ${url.pathname}`)
  })
  const api = createAdminApi({ baseUrl: 'http://localhost', storage: memoryStorage(), fetch: fetchMock })
  api.tokenStore.setSession({ accessToken: 'admin-jwt' })
  configureAdminApi(api)
  const auth = useAuthStore(pinia)
  auth.user = user
  auth.modules = modules
  auth.bootstrapped = true
  return {
    pinia, auth, fetchMock,
    counts: () => ({ batchCalls, loyaltyCalls }),
    lastListUrl: () => lastListUrl,
    lastBatchBody: () => lastBatchBody,
    deleteCalls,
  }
}

describe('Admin MembersView 会员标签、分组、批量与详情', () => {
  it('按标签筛选、批量绑定可重复跳过并展示审计、消费净额与详情分页', async () => {
    const ctx = setup([module('mall-b2c')])
    const wrapper = mount(MembersView, { global: { plugins: [ctx.pinia] } })
    await flushPromises()
    expect(wrapper.text()).toContain('139****0001')
    expect(wrapper.find('[data-testid="member-row-101"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="member-audit-list"]').text()).toContain('TAG_ADD')

    // 按标签筛选后发起查询
    await wrapper.get('[data-testid="filter-member-tag"]').setValue('1')
    await wrapper.get('[data-testid="member-search-btn"]').trigger('click')
    await flushPromises()
    expect(ctx.lastListUrl()).toContain('tagId=1')

    // 勾选会员并批量加入标签，重复点击应显示跳过数
    await wrapper.get('[data-testid="select-member-101"]').setValue(true)
    await wrapper.get('[data-testid="batch-target-select"]').setValue('tag:1')
    await wrapper.get('[data-testid="batch-add-btn"]').trigger('click')
    await flushPromises()
    expect(ctx.lastBatchBody()).toEqual({ action: 'ADD', memberIds: ['101'] })
    expect(ctx.counts().batchCalls).toBe(1)

    // 删除已引用标签被 409 拒绝，标签仍保留
    await wrapper.get('[data-testid="delete-tag-1"]').trigger('click')
    await flushPromises()
    expect(ctx.deleteCalls).toEqual(['1'])
    expect(wrapper.find('[data-testid="tag-row-1"]').exists()).toBe(true)

    // 打开详情：B2C 路径展示等级积分、消费净额、订单/售后/优惠券
    await wrapper.get('[data-testid="view-member-101"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="member-detail"]').text()).toContain('消费净额')
    expect(wrapper.get('[data-testid="member-net-paid"]').text()).toContain('¥100.00')
    expect(wrapper.get('[data-testid="detail-order-ORD-1"]').text()).toContain('¥200.00')
    expect(wrapper.get('[data-testid="detail-order-ORD-1"]').text()).toContain('¥100.00')
    expect(wrapper.get('[data-testid="member-loyalty"]').text()).toContain('白银会员')
    expect(wrapper.get('[data-testid="member-loyalty"]').text()).toContain('500')
    expect(ctx.counts().loyaltyCalls).toBe(1)
    wrapper.unmount()
  })

  it('B2B2C 部署不访问 B2C 专属等级积分接口', async () => {
    const ctx = setup([module('mall-b2b2c')])
    const wrapper = mount(MembersView, { global: { plugins: [ctx.pinia] } })
    await flushPromises()
    await wrapper.get('[data-testid="view-member-101"]').trigger('click')
    await flushPromises()
    expect(ctx.counts().loyaltyCalls).toBe(0)
    expect(wrapper.find('[data-testid="member-loyalty"]').exists()).toBe(false)
    expect(wrapper.get('[data-testid="member-detail"]').text()).toContain('¥100.00')
    wrapper.unmount()
  })
})
