import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createRealmTokenStore, type StorageLike } from '@ledgermall/api'
import { createAdminApi, type CurrentUserResponse } from '@/api/adminClient'
import { configureAdminApi, useAuthStore } from '@/stores/auth'
import CheckinRulesPanel from '@/views/b2c/CheckinRulesPanel.vue'
import { createStorefrontApi } from '@storefront/api/storefrontClient'
import { configureStorefrontApi } from '@storefront/stores/auth'
import LoyaltyView from '@storefront/views/loyalty/LoyaltyView.vue'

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
  sessionId: 's-1', roles: [], permissions: ['mall:b2c-loyalty:read', 'mall:b2c-loyalty:write'],
  profile: {
    id: '1', username: 'admin', nickname: 'Admin', email: null, phone: null, gender: 'UNKNOWN',
    deptId: null, avatarUrl: null, isSuperAdmin: true, pwdResetAt: null,
    updatedAt: '2026-01-01T00:00:00.000Z',
  },
}
const account = {
  memberId: '1001', tierCode: 'BRONZE', growthValue: 0, pointsBalance: 150, lifetimePointsEarned: 200,
  lifetimePointsSpent: 50, version: 2, createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z',
}
const rule = {
  id: '1', tenantId: 'default', timezone: 'Asia/Shanghai', basePoints: 10, cycleDays: 7, cycleBonusPoints: 50,
  effectiveFrom: '2026-01-01T00:00:00.000Z', status: 'ACTIVE', createdBy: '1', version: 1,
  createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z',
}
const statusView = {
  configured: true, todayBusinessDate: '2026-12-24', timezone: 'Asia/Shanghai', checkedInToday: false,
  currentStreakDays: 2, nextCycleDay: 3, todayBasePoints: 10, todayBonusPoints: 50,
  calendar: Array.from({ length: 14 }, (_, i) => ({
    businessDate: `2026-12-${String(11 + i).padStart(2, '0')}`,
    checkedIn: i === 12 || i === 13 ? false : i > 9,
    points: i > 9 && i < 12 ? 10 : 0, cycleDay: i === 12 ? 2 : 0, isToday: i === 13,
  })),
  currentRule: rule,
}
const record = {
  id: '1', businessDate: '2026-12-24', timezone: 'Asia/Shanghai', ruleId: '1', cycleDay: 3, streakDays: 3,
  basePoints: 10, bonusPoints: 50, totalPoints: 60, createdAt: '2026-12-24T02:00:00.000Z',
}

describe('B2C 每日签到规则与两端展示', () => {
  it('Admin 创建签到规则并展示生效版本', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    let rules: typeof rule[] = []
    let postedBody: Record<string, unknown> | undefined
    const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
      const req = input as Request
      const method = (init?.method ?? req.method ?? 'GET').toUpperCase()
      const url = new URL(req.url)
      if (url.pathname === '/api/v1/mall/admin/b2c/checkin/rules' && method === 'GET') return json({ items: rules })
      if (url.pathname === '/api/v1/mall/admin/b2c/checkin/rules' && method === 'POST') {
        const raw = await req.clone().text()
        postedBody = JSON.parse(raw)
        const created = { ...rule, ...postedBody, id: '2' } as typeof rule
        rules = [created, ...rules]
        return json(created, 201)
      }
      throw new Error(`Unexpected URL: ${method} ${url.pathname}`)
    })
    const api = createAdminApi({ baseUrl: 'http://localhost', storage: memoryStorage(), fetch: fetchMock })
    api.tokenStore.setSession({ accessToken: 'admin-jwt' })
    configureAdminApi(api)
    const auth = useAuthStore(pinia)
    auth.user = user
    auth.bootstrapped = true
    const wrapper = mount(CheckinRulesPanel, { global: { plugins: [pinia] } })
    await flushPromises()
    expect(wrapper.text()).toContain('暂无签到规则')
    await wrapper.get('[data-testid="checkin-rule-effective"]').setValue('2026-12-24T10:00')
    await wrapper.get('[data-testid="checkin-rule-timezone"]').setValue('Asia/Shanghai')
    await wrapper.get('[data-testid="checkin-rule-base"]').setValue('15')
    await wrapper.get('[data-testid="checkin-rule-cycle"]').setValue('5')
    await wrapper.get('[data-testid="checkin-rule-bonus"]').setValue('30')
    await wrapper.get('[data-testid="checkin-rule-submit"]').trigger('click')
    await flushPromises()
    expect(postedBody).toMatchObject({ timezone: 'Asia/Shanghai', basePoints: 15, cycleDays: 5, cycleBonusPoints: 30, status: 'ACTIVE' })
    expect(String(postedBody!.effectiveFrom)).toMatch(/Z$/)
    expect(wrapper.get('[data-testid="checkin-rule-2"]').text()).toContain('Asia/Shanghai')
    expect(wrapper.get('[data-testid="checkin-rule-2"]').text()).toContain('15 分 / 5 天')
    wrapper.unmount()
  })

  it('Storefront 展示日历/连续天数/历史并完成签到入账', async () => {
    const storage = memoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'mem-token' })
    let checked = false
    const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
      const req = input as Request
      const method = (init?.method ?? req.method ?? 'GET').toUpperCase()
      const url = new URL(req.url)
      if (url.pathname === '/api/v1/mall/b2c/loyalty/me') {
        return json({ account: { ...account, pointsBalance: checked ? 210 : 150 }, currentTier: { id: '1', tierCode: 'BRONZE', tierName: '青铜会员', minGrowthValue: 0, pointsRateBps: 10000, sortOrder: 1, status: 'ACTIVE', createdAt: rule.createdAt, updatedAt: rule.updatedAt } })
      }
      if (url.pathname === '/api/v1/mall/b2c/loyalty/points/ledger') {
        return json({ items: [{ id: '91', memberId: '1001', changeType: 'CHECKIN_REWARD', deltaPoints: 60, balanceAfter: 210, growthDelta: 0, refType: 'CHECKIN', refId: '2026-12-24', idempotencyKey: 'CHECKIN:1001:2026-12-24', remark: 'daily', createdAt: rule.createdAt }], total: 1, page: 1, pageSize: 10 })
      }
      if (url.pathname === '/api/v1/mall/b2c/loyalty/checkin/status') {
        return json(checked ? { ...statusView, checkedInToday: true, currentStreakDays: 3, nextCycleDay: 4, todayBasePoints: 10, todayBonusPoints: 50 } : statusView)
      }
      if (url.pathname === '/api/v1/mall/b2c/loyalty/checkin/history') {
        return json({ items: checked ? [{ ...record }] : [], total: checked ? 1 : 0, page: 1, pageSize: 10 })
      }
      if (url.pathname === '/api/v1/mall/b2c/loyalty/checkin' && method === 'POST') {
        checked = true
        return json({ record, account: { ...account, pointsBalance: 210 }, ledgerEntry: { id: '2', memberId: '1001', changeType: 'CHECKIN_REWARD', deltaPoints: 60, balanceAfter: 210, growthDelta: 0, idempotencyKey: 'CHECKIN:1001:2026-12-24', createdAt: rule.createdAt }, idempotentReplay: false, status: { ...statusView, checkedInToday: true, currentStreakDays: 3, nextCycleDay: 4 } })
      }
      throw new Error(`Unexpected URL: ${method} ${url.pathname}`)
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    configureStorefrontApi(createStorefrontApi({ storage, fetch: fetchMock }))
    const wrapper = mount(LoyaltyView, { global: { plugins: [pinia] } })
    await flushPromises()
    expect(wrapper.get('[data-testid="checkin-card"]').text()).toContain('连续签到')
    expect(wrapper.get('[data-testid="checkin-streak"]').text()).toBe('2')
    expect(wrapper.find('[data-testid="checkin-day-2026-12-24"]').text()).toContain('今日')
    expect(wrapper.find('[data-testid="checkin-day-2026-12-24"]').text()).toContain('—')
    await wrapper.get('[data-testid="checkin-btn"]').trigger('click')
    await flushPromises()
    expect(fetchMock.mock.calls.some((c) => String(c[0] instanceof Request ? c[0].url : c[0]).endsWith('/checkin') && ((c[0] as Request).method === 'POST' || c[1]?.method === 'POST'))).toBe(true)
    expect(wrapper.get('[data-testid="checkin-btn"]').text()).toContain('今日已签到')
    expect(wrapper.get('[data-testid="checkin-btn"]').attributes('disabled')).toBeDefined()
    expect(wrapper.get('[data-testid="checkin-streak"]').text()).toBe('3')
    expect(wrapper.get('[data-testid="checkin-history-2026-12-24"]').text()).toContain('+60')
    expect(wrapper.get('[data-testid="loyalty-points-balance"]').text()).toBe('210')
    expect(wrapper.find('[data-testid="ledger-row-CHECKIN_REWARD"]').exists()).toBe(true)
    wrapper.unmount()
  })

  it('签到接口不可用时隐藏签到卡片且不影响积分主视图', async () => {
    const storage = memoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'mem-token' })
    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const url = new URL((input as Request).url)
      if (url.pathname === '/api/v1/mall/b2c/loyalty/me') return json({ account })
      if (url.pathname === '/api/v1/mall/b2c/loyalty/points/ledger') return json({ items: [], total: 0, page: 1, pageSize: 10 })
      return json({ status: 404, errorCode: 'NOT_FOUND', message: 'Resource not found' }, 404)
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    configureStorefrontApi(createStorefrontApi({ storage, fetch: fetchMock }))
    const wrapper = mount(LoyaltyView, { global: { plugins: [pinia] } })
    await flushPromises()
    expect(wrapper.get('[data-testid="loyalty-points-balance"]').text()).toBe('150')
    expect(wrapper.find('[data-testid="checkin-card"]').exists()).toBe(false)
    wrapper.unmount()
  })
})
