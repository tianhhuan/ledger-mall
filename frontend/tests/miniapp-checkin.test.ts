import { flushPromises } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { miniappApi as api } from '../apps/miniapp/src/api/uniClient'
import { installUni, mountPage, type UniRequest } from './miniappHarness'
import Checkin from '../apps/miniapp/src/pages/member/checkin.vue'
import Profile from '../apps/miniapp/src/pages/member/index.vue'

type Match = string | ((url: URL) => boolean)
function setup() {
  const requests: UniRequest[] = []
  const { uni } = installUni(r => requests.push(r))
  api.tokenStore.setSession({ accessToken: 'member-a' })
  async function respond(matcher: Match, data: unknown, statusCode = 200) {
    for (let i = 0; i < 30; i++) {
      await flushPromises()
      const idx = requests.findIndex(r => {
        const url = new URL(r.url)
        return typeof matcher === 'string' ? url.pathname.endsWith(matcher) : matcher(url)
      })
      if (idx >= 0) {
        const req = requests.splice(idx, 1)[0]!
        req.success({ statusCode, data })
        await flushPromises()
        return req
      }
    }
    throw new Error(`未收到请求 ${String(matcher)}`)
  }
  return { uni, requests, respond }
}
const status = {
  configured: true, todayBusinessDate: '2026-12-24', timezone: 'Asia/Shanghai', checkedInToday: false,
  currentStreakDays: 2, nextCycleDay: 3, todayBasePoints: 10, todayBonusPoints: 5,
  calendar: [
    { businessDate: '2026-12-23', checkedIn: true, points: 10, cycleDay: 2, isToday: false },
    { businessDate: '2026-12-24', checkedIn: false, points: 0, cycleDay: 0, isToday: true },
  ],
  currentRule: { id: '1', timezone: 'Asia/Shanghai', basePoints: 10, cycleDays: 3, cycleBonusPoints: 5, effectiveFrom: '2026-01-01T00:00:00.000Z', status: 'ACTIVE' },
}
const record = {
  id: '1', businessDate: '2026-12-24', timezone: 'Asia/Shanghai', ruleId: '1', cycleDay: 3, streakDays: 3,
  basePoints: 10, bonusPoints: 5, totalPoints: 15, createdAt: '2026-12-24T02:00:00.000Z',
}
afterEach(() => vi.unstubAllGlobals())

describe('小程序签到页面与 B2B2C 隐藏入口', () => {
  it('展示日历、连续天数、历史并在签到后刷新状态', async () => {
    const { respond } = setup()
    const { wrapper, events } = mountPage(Checkin)
    await respond('/checkin/status', status)
    await respond('/checkin/history', { items: [], total: 0, page: 1, pageSize: 10 })
    expect(wrapper.get('.streak').text()).toBe('2')
    expect(wrapper.get('[data-day="2026-12-24"]').text()).toContain('今日')
    expect(wrapper.get('[data-day="2026-12-24"]').text()).toContain('—')
    await wrapper.get('.checkin-btn').trigger('tap')
    await respond('/loyalty/checkin', {
      record, account: { pointsBalance: 25, lifetimePointsEarned: 25, lifetimePointsSpent: 0 },
      ledgerEntry: { id: '2', changeType: 'CHECKIN_REWARD', deltaPoints: 15, balanceAfter: 25 },
      idempotentReplay: false,
      status: { ...status, checkedInToday: true, currentStreakDays: 3, nextCycleDay: 1 },
    }, 200)
    await respond('/checkin/history', { items: [record], total: 1, page: 1, pageSize: 10 })
    await flushPromises()
    expect(wrapper.get('.checkin-btn').text()).toContain('今日已签到')
    expect(wrapper.get('.checkin-btn').attributes('disabled')).toBeDefined()
    expect(wrapper.get('.streak').text()).toBe('3')
    expect(wrapper.get('[data-history="2026-12-24"]').text()).toContain('+15')
    events.unload()
    wrapper.unmount()
  })

  it('B2C 状态接口可用时显示入口，404 时隐藏入口', async () => {
    const first = setup()
    const p1 = mountPage(Profile)
    await first.respond('/members/me', { nickname: '会员', mobile: '13900001111', memberNo: 'M1' })
    await first.respond('/checkin/status', { status: 404, errorCode: 'NOT_FOUND', message: 'Resource not found' }, 404)
    await flushPromises()
    expect(p1.wrapper.text()).not.toContain('每日签到')
    p1.events.unload()
    p1.wrapper.unmount()
    vi.unstubAllGlobals()

    const second = setup()
    const p2 = mountPage(Profile)
    await second.respond('/members/me', { nickname: '会员', mobile: '13900001111', memberNo: 'M2' })
    await second.respond('/checkin/status', status)
    await flushPromises()
    expect(p2.wrapper.text()).toContain('每日签到')
    p2.events.unload()
    p2.wrapper.unmount()
  })
})
