import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import {
  createRealmTokenStore,
  createServerClock,
  formatServerCountdown,
  type StorageLike,
} from '@ledgermall/api'
import { createStorefrontApi } from '@storefront/api/storefrontClient'
import { configureStorefrontApi, useMemberAuthStore } from '@storefront/stores/auth'
import { createStorefrontRouter, createTestRouterHistory } from '@storefront/router'
import GroupBuyPanel from '@storefront/views/groupbuy/GroupBuyPanel.vue'
import GroupBuyView from '@storefront/views/groupbuy/GroupBuyView.vue'
import GroupBuyGroupView from '@storefront/views/groupbuy/GroupBuyGroupView.vue'
import MyGroupBuysView from '@storefront/views/groupbuy/MyGroupBuysView.vue'
import { createAdminApi, type CurrentUserResponse } from '@/api/adminClient'
import { configureAdminApi, useAuthStore } from '@/stores/auth'
import AdminGroupBuyView from '@/views/marketing/GroupBuyView.vue'
import { createMerchantApi } from '@merchant/api/merchantClient'
import { configureMerchantApi } from '@merchant/stores/auth'
import MerchantGroupBuyView from '@merchant/views/marketing/GroupBuyView.vue'
import { miniappApi as api } from '../apps/miniapp/src/api/uniClient'
import { installUni, mountPage, type UniRequest } from './miniappHarness'
import MiniGroupPage from '../apps/miniapp/src/pages/group-buy/group.vue'
import MiniGroupMine from '../apps/miniapp/src/pages/group-buy/mine.vue'
import MiniProductDetail from '../apps/miniapp/src/pages/product/detail.vue'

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
const SERVER_TIME = '2026-01-01T12:00:00.000Z'
const EXPIRES_AT = '2026-01-01T12:00:30.000Z'
const groupActivity = {
  id: '1', tenantId: 'default', merchantId: '1', title: '周末双人拼团',
  startAt: '2026-01-01T00:00:00.000Z', endAt: '2026-01-02T00:00:00.000Z',
  buyerEntryEnabled: true, status: 'ACTIVE', version: 1,
  createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z',
}
const groupItem = {
  id: 'I1', tenantId: 'default', activityId: '1', merchantId: '1', spuId: 'SPU1', skuId: 'SKU1',
  spuTitle: '拼团耳机', skuName: '曜石黑', salePriceCents: 9900, groupPriceCents: 8800,
  groupSize: 2, totalStock: 10, remainingStock: 8, purchaseLimit: 2, groupValidMinutes: 30,
  sortOrder: 0, status: 'ACTIVE', version: 1,
  createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z',
}
const pendingGroup = {
  groupId: 'G1ID', groupNo: 'G1', activityId: '1', itemId: 'I1', merchantId: '1',
  spuId: 'SPU1', skuId: 'SKU1', spuTitle: '拼团耳机', skuName: '曜石黑', salePriceCents: 9900,
  groupPriceCents: 8800, purchaseLimit: 2, remainingStock: 8, requiredMembers: 2, joinedMembers: 1,
  paidMembers: 1, leaderDisplayName: '张**', expiresAt: EXPIRES_AT,
  createdAt: '2026-01-01T11:59:30.000Z',
}
const pendingGroupFull = {
  ...pendingGroup, groupId: 'G2ID', groupNo: 'G2', joinedMembers: 2, paidMembers: 2,
  leaderDisplayName: '李**', expiresAt: '2026-01-01T12:10:00.000Z',
}
const shareView = {
  groupId: 'G1ID', groupNo: 'G1', activityId: '1', activityTitle: '周末双人拼团',
  itemId: 'I1', merchantId: '1', spuId: 'SPU1', skuId: 'SKU1', spuTitle: '拼团耳机', skuName: '曜石黑',
  salePriceCents: 9900, groupPriceCents: 8800, groupSize: 2, purchaseLimit: 2,
  requiredMembers: 2, joinedMembers: 1, paidMembers: 1, status: 'PENDING', expiresAt: EXPIRES_AT,
  leaderDisplayName: '张**', createdAt: '2026-01-01T11:59:30.000Z', serverTime: SERVER_TIME,
}
const address = {
  id: 'A1', tenantId: 'default', memberId: '1', receiverName: '张三', receiverMobile: '13800138000',
  provinceName: '浙江省', cityName: '杭州市', districtName: '西湖区', detailAddress: '文三路1号',
  provinceCode: '330000', cityCode: '330100', districtCode: '330106', isDefault: true,
  createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z',
}
const channel = { channelCode: 'MOCK_GATEWAY', displayName: '模拟支付', enabled: true, configured: true, supportedTradeTypes: ['DEFAULT'] }

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

describe('Phase H3 服务端倒计时与 Storefront 拼团入口', () => {
  it('倒计时以服务端 serverTime 为准而非本机时钟', () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-01-01T10:00:00.000Z'))
    const clock = createServerClock(SERVER_TIME, Date.now())
    expect(clock.remainingMs(EXPIRES_AT)).toBe(30_000)
    expect(formatServerCountdown(30_000)).toBe('00:00:30')
    vi.advanceTimersByTime(10_000)
    expect(formatServerCountdown(clock.remainingMs(EXPIRES_AT))).toBe('00:00:20')
    vi.useRealTimers()
  })

  it('商品详情拼团面板展示团价、待成团、服务端倒计时、邀请链接与开团/参团下单', async () => {
    vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] })
    vi.setSystemTime(new Date('2026-01-01T10:00:00.000Z'))
    const writeText = vi.fn(async () => {})
    vi.stubGlobal('navigator', { clipboard: { writeText } })
    let orderBody: Record<string, unknown> | null = null
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = (input instanceof Request ? input.method : init?.method) ?? 'GET'
      if (url.includes('/api/v1/mall/group-buys/activities/1/groups')) {
        return jsonResponse({ items: [pendingGroup, pendingGroupFull], total: 2, page: 1, pageSize: 20, serverTime: SERVER_TIME })
      }
      if (url.endsWith('/api/v1/mall/group-buys/activities')) {
        return jsonResponse({ items: [{ activity: groupActivity, items: [groupItem] }] })
      }
      if (url.endsWith('/api/v1/mall/payment-channels')) {
        return jsonResponse({ items: [channel] })
      }
      if (url.endsWith('/api/v1/mall/addresses')) {
        return jsonResponse({ items: [address] })
      }
      if (url.endsWith('/api/v1/mall/group-buys/orders') && method === 'POST') {
        orderBody = JSON.parse(String(init?.body ?? (input instanceof Request ? await input.clone().text() : '')))
        return jsonResponse({
          group: { ...shareView, status: 'PENDING', version: 1, updatedAt: SERVER_TIME },
          participant: {
            id: 'P1', tenantId: 'default', groupId: 'G1ID', groupNo: 'G1', activityId: '1', itemId: 'I1',
            memberId: '1', payOrderNo: 'PAY-GB-1', quantity: 1, unitPriceCents: 8800, leader: false,
            status: 'RESERVED', createdAt: SERVER_TIME, updatedAt: SERVER_TIME,
          },
          order: {
            payOrder: { payOrderNo: 'PAY-GB-1', payAmountCents: 8800, currency: 'CNY', status: 'UNPAID' },
            orders: [], paymentInitiation: null, idempotentReplay: false,
          },
        }, 201)
      }
      return jsonResponse({}, 404)
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'member-token' })
    configureStorefrontApi(createStorefrontApi({ storage, fetch: fetchMock as never }))
    const auth = useMemberAuthStore(pinia)
    auth.pathChecked = true
    auth.deploymentPath = 'b2b2c'
    auth.bootstrapped = true
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/products/SPU1')
    await router.isReady()
    const replaceSpy = vi.spyOn(router, 'replace').mockResolvedValue(undefined)

    const wrapper = mount(GroupBuyPanel, {
      global: { plugins: [pinia, router] },
      props: { skuId: 'SKU1' },
    })
    await flushPromises()
    await flushPromises()
    expect(wrapper.get('[data-testid="product-group-buy-panel"]').text()).toContain('拼团耳机')
    expect(wrapper.get('[data-testid="group-buy-price"]').text()).toContain('88.00')
    expect(wrapper.get('[data-testid="pending-groups-list"]').text()).toContain('团长 张**')
    expect(wrapper.get('[data-testid="group-countdown-G1"]').text()).toBe('00:00:30')
    expect(wrapper.get('[data-testid="group-buy-join-G2"]').text()).toContain('已满团')
    expect(wrapper.get('[data-testid="group-buy-join-G2"]').attributes('disabled')).toBeDefined()

    await vi.advanceTimersByTimeAsync(10_000)
    expect(wrapper.get('[data-testid="group-countdown-G1"]').text()).toBe('00:00:20')
    await wrapper.get('[data-testid="group-buy-share-G1"]').trigger('click')
    expect(writeText).toHaveBeenCalledWith(expect.stringContaining('/group-buys/groups/G1'))

    await wrapper.get('[data-testid="group-buy-join-G1"]').trigger('click')
    for (let i = 0; i < 6; i += 1) await flushPromises()
    expect(orderBody).toMatchObject({ itemId: 'I1', groupId: 'G1ID', quantity: 1, payChannel: 'MOCK_GATEWAY', addressId: 'A1' })
    expect(replaceSpy).toHaveBeenCalledWith({ name: 'pay', params: { payOrderNo: 'PAY-GB-1' } })
    wrapper.unmount()
  })

  it('分享页不泄漏成员联系方式，覆盖过期/满团/失败展示，我的拼团展示退款进度与取消释放', async () => {
    vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] })
    vi.setSystemTime(new Date('2026-01-01T10:00:00.000Z'))
    const writeText = vi.fn(async () => {})
    vi.stubGlobal('navigator', { clipboard: { writeText } })
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.includes('/api/v1/mall/admin/merchants')) return jsonResponse({}, 401)
      if (url.endsWith('/api/v1/mall/members/me')) {
        return jsonResponse({ id: '1', memberNo: 'M1', mobile: '13900001111', nickname: '会员甲', status: 'ACTIVE' })
      }
      if (url.endsWith('/api/v1/mall/members/me/oauth-bindings')) return jsonResponse({ items: [] })
      if (url.includes('/group-buys/groups/G1/share')) return jsonResponse(shareView)
      if (url.includes('/group-buys/groups/G2/share')) {
        return jsonResponse({ ...shareView, groupId: 'G2ID', groupNo: 'G2', status: 'FAILED', failureReason: 'GROUP_BUY_EXPIRED' })
      }
      if (url.includes('/group-buys/groups/G3/share')) {
        return jsonResponse({ ...shareView, groupId: 'G3ID', groupNo: 'G3', expiresAt: '2026-01-01T11:59:50.000Z' })
      }
      if (url.includes('/group-buys/groups/G4/share')) {
        return jsonResponse({ ...shareView, groupId: 'G4ID', groupNo: 'G4', joinedMembers: 2, paidMembers: 2 })
      }
      if (url.includes('/api/v1/mall/payment-channels')) return jsonResponse({ items: [channel] })
      if (url.includes('/api/v1/mall/addresses')) return jsonResponse({ items: [address] })
      if (url.includes('/api/v1/mall/group-buys/mine')) {
        return jsonResponse({
          serverTime: SERVER_TIME,
          total: 3,
          page: 1,
          pageSize: 10,
          items: [
            {
              participantId: 'P1', groupId: 'G1ID', groupNo: 'G1', activityId: '1', activityTitle: '周末双人拼团',
              itemId: 'I1', merchantId: '1', spuId: 'SPU1', skuId: 'SKU1', spuTitle: '拼团耳机', skuName: '曜石黑',
              quantity: 1, unitPriceCents: 8800, leader: true, participantStatus: 'PAID', groupStatus: 'PENDING',
              requiredMembers: 2, joinedMembers: 1, paidMembers: 1, expiresAt: EXPIRES_AT, payOrderNo: 'PAY-GB-1',
              orderNo: 'ORD-GB-1', orderStatus: 'PAID', createdAt: SERVER_TIME, updatedAt: SERVER_TIME,
            },
            {
              participantId: 'P2', groupId: 'G2ID', groupNo: 'G2', activityId: '1', activityTitle: '周末双人拼团',
              itemId: 'I1', merchantId: '1', spuId: 'SPU1', skuId: 'SKU1', spuTitle: '拼团耳机', skuName: '曜石黑',
              quantity: 1, unitPriceCents: 8800, leader: false, participantStatus: 'REFUND_FAILED', groupStatus: 'FAILED',
              requiredMembers: 2, joinedMembers: 2, paidMembers: 2, expiresAt: '2026-01-01T11:00:00.000Z',
              failedAt: '2026-01-01T11:00:01.000Z', failureReason: 'GROUP_BUY_EXPIRED', payOrderNo: 'PAY-GB-2',
              orderNo: 'ORD-GB-2', orderStatus: 'PAID', afterSaleNo: 'AS-GB-2', afterSaleStatus: 'REFUNDING',
              refundStatusDetail: 'FAILED', refundFailureReason: 'simulated refund rejection',
              createdAt: SERVER_TIME, updatedAt: SERVER_TIME,
            },
            {
              participantId: 'P3', groupId: 'G3ID', groupNo: 'G3', activityId: '1', activityTitle: '周末双人拼团',
              itemId: 'I1', merchantId: '1', spuId: 'SPU1', skuId: 'SKU1', spuTitle: '拼团耳机', skuName: '曜石黑',
              quantity: 1, unitPriceCents: 8800, leader: false, participantStatus: 'RELEASED', groupStatus: 'PENDING',
              requiredMembers: 2, joinedMembers: 1, paidMembers: 0, expiresAt: '2026-01-01T10:00:10.000Z',
              payOrderNo: 'PAY-GB-3', releaseReason: 'BUYER_CANCELLED', releasedAt: SERVER_TIME,
              createdAt: SERVER_TIME, updatedAt: SERVER_TIME,
            },
          ],
        })
      }
      return jsonResponse({})
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'member-token' })
    configureStorefrontApi(createStorefrontApi({ storage, fetch: fetchMock as never }))
    const auth = useMemberAuthStore(pinia)
    auth.pathChecked = true
    auth.deploymentPath = 'b2b2c'
    auth.bootstrapped = true
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/group-buys/groups/G1')
    await router.isReady()

    const shareWrapper = mount(GroupBuyGroupView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    await flushPromises()
    const shareText = shareWrapper.text()
    expect(shareText).toContain('周末双人拼团')
    expect(shareText).toContain('团长 张**')
    expect(shareText).not.toContain('13800138000')
    expect(shareText).not.toContain('memberId')
    expect(shareText).not.toContain('PAY-GB-1')
    expect(shareWrapper.get('[data-testid="share-countdown"]').text()).toBe('00:00:30')
    expect(shareWrapper.get('[data-testid="share-invite-link"]').text()).toContain('/group-buys/groups/G1')
    await shareWrapper.get('[data-testid="share-copy-btn"]').trigger('click')
    expect(writeText).toHaveBeenCalledWith(expect.stringContaining('/group-buys/groups/G1'))
    shareWrapper.unmount()

    await router.push('/group-buys/groups/G2')
    const failedShare = mount(GroupBuyGroupView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    await flushPromises()
    expect(failedShare.text()).toContain('拼团已失败')
    expect(failedShare.text()).toContain('查看退款进度')
    failedShare.unmount()

    await router.push('/group-buys/groups/G3')
    const expiredShare = mount(GroupBuyGroupView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    await flushPromises()
    expect(expiredShare.get('[data-testid="share-countdown"]').text()).toBe('已过期')
    expect(expiredShare.text()).toContain('该拼团邀请已过期，无法继续参团')
    expect(expiredShare.find('[data-testid="share-join-btn"]').exists()).toBe(false)
    expiredShare.unmount()

    await router.push('/group-buys/groups/G4')
    const fullShare = mount(GroupBuyGroupView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    await flushPromises()
    expect(fullShare.text()).toContain('该团已满员')
    expect(fullShare.find('[data-testid="share-join-btn"]').exists()).toBe(false)
    fullShare.unmount()

    await router.push('/group-buys/mine')
    const mineWrapper = mount(MyGroupBuysView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    await flushPromises()
    expect(mineWrapper.text()).toContain('拼团耳机')
    expect(mineWrapper.findAll('[data-testid="group-buy-refund-progress"]').length).toBe(1)
    expect(mineWrapper.text()).toContain('AS-GB-2')
    expect(mineWrapper.text()).toContain('退款失败原因：simulated refund rejection')
    expect(mineWrapper.text()).toContain('未支付占位已取消/释放')
    expect(mineWrapper.text()).toContain('BUYER_CANCELLED')
    mineWrapper.unmount()

    // 拼团专区列表入口
    const zoneFetch = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/group-buys/activities')) {
        return jsonResponse({ items: [{ activity: groupActivity, items: [groupItem] }] })
      }
      return jsonResponse({})
    })
    configureStorefrontApi(createStorefrontApi({ storage, fetch: zoneFetch as never }))
    await router.push('/group-buys')
    const zone = mount(GroupBuyView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    expect(zone.get('[data-testid="storefront-group-buy-zone"]').text()).toContain('拼团耳机')
    expect(zone.get('[data-testid="group-buy-go-SKU1"]').exists()).toBe(true)
    zone.unmount()
  })
})

describe('Phase H3 小程序拼团页面与分享参团', () => {
  it('分享页展示安全信息、可复制邀请、登录后参团并提交订单', async () => {
    const requests: UniRequest[] = []
    const { uni } = installUni((req) => requests.push(req))
    api.tokenStore.setSession({ accessToken: 'member-token' })
    async function respond(matcher: string | ((url: URL) => boolean), data: unknown, statusCode = 200) {
      for (let i = 0; i < 30; i += 1) {
        await flushPromises()
        const idx = requests.findIndex((r) => {
          const u = new URL(r.url)
          return typeof matcher === 'string' ? u.pathname.endsWith(matcher) : matcher(u)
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
    const { wrapper, events } = mountPage(MiniGroupPage, { groupNo: 'G1' })
    await respond('/group-buys/groups/G1/share', shareView)
    expect(wrapper.text()).toContain('周末双人拼团')
    expect(wrapper.text()).toContain('团长 张**')
    expect(wrapper.text()).not.toContain('13800138000')
    expect(wrapper.get('[data-testid="mini-group-countdown"]').text()).toMatch(/剩余 00:00:\d\d/)
    const shared = events.shareMessage()
    expect(JSON.stringify(shared)).toContain('/pages/group-buy/group?groupNo=G1')
    expect(JSON.stringify(shared)).not.toContain('13800138000')
    await wrapper.get('[data-testid="mini-group-copy-invite"]').trigger('tap')
    expect(uni.setClipboardData).toHaveBeenCalledWith(expect.objectContaining({
      data: expect.stringContaining('/pages/group-buy/group?groupNo=G1'),
    }))

    await wrapper.get('[data-testid="mini-group-join-btn"]').trigger('tap')
    await respond('/addresses', { items: [address] })
    await respond('/oauth-bindings', { items: [] })
    const orderReq = await respond('/group-buys/orders', {
      group: { ...shareView, status: 'PENDING', version: 1, updatedAt: SERVER_TIME },
      participant: { id: 'P1', status: 'RESERVED' },
      order: { payOrder: { payOrderNo: 'PAY-GB-1' }, orders: [], paymentInitiation: null, idempotentReplay: false },
    }, 201)
    expect(JSON.parse(orderReq.data as string)).toMatchObject({
      itemId: 'I1', groupId: 'G1ID', quantity: 1, payChannel: 'MOCK_GATEWAY', addressId: 'A1',
    })
    expect(uni.redirectTo).toHaveBeenCalledWith({ url: '/pages/group-buy/mine' })
    events.unload()
    wrapper.unmount()
  })

  it('我的拼团展示退款进度与取消释放；商品详情拼团面板展示团价与待成团', async () => {
    const requests: UniRequest[] = []
    const { uni } = installUni((req) => requests.push(req))
    api.tokenStore.setSession({ accessToken: 'member-token' })
    async function respond(matcher: string | ((url: URL) => boolean), data: unknown, statusCode = 200) {
      for (let i = 0; i < 30; i += 1) {
        await flushPromises()
        const idx = requests.findIndex((r) => {
          const u = new URL(r.url)
          return typeof matcher === 'string' ? u.pathname.endsWith(matcher) : matcher(u)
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
    const { wrapper: mine, events } = mountPage(MiniGroupMine)
    await respond('/group-buys/mine', {
      serverTime: SERVER_TIME,
      total: 2,
      page: 1,
      pageSize: 20,
      items: [
        {
          participantId: 'P2', groupId: 'G2ID', groupNo: 'G2', activityId: '1', activityTitle: '周末双人拼团',
          itemId: 'I1', merchantId: '1', spuId: 'SPU1', skuId: 'SKU1', spuTitle: '拼团耳机', skuName: '曜石黑',
          quantity: 1, unitPriceCents: 8800, leader: false, participantStatus: 'REFUNDED', groupStatus: 'FAILED',
          requiredMembers: 2, joinedMembers: 2, paidMembers: 2, expiresAt: '2026-01-01T11:00:00.000Z',
          failureReason: 'GROUP_BUY_EXPIRED', payOrderNo: 'PAY-GB-2', orderNo: 'ORD-GB-2', orderStatus: 'PAID',
          afterSaleNo: 'AS-GB-2', afterSaleStatus: 'REFUNDED', refundStatusDetail: 'SUCCEEDED',
          refundBuyerCents: 8800, createdAt: SERVER_TIME, updatedAt: SERVER_TIME,
        },
        {
          participantId: 'P3', groupId: 'G3ID', groupNo: 'G3', activityId: '1', activityTitle: '周末双人拼团',
          itemId: 'I1', merchantId: '1', spuId: 'SPU1', skuId: 'SKU1', spuTitle: '拼团耳机', skuName: '曜石黑',
          quantity: 1, unitPriceCents: 8800, leader: false, participantStatus: 'RELEASED', groupStatus: 'PENDING',
          requiredMembers: 2, joinedMembers: 1, paidMembers: 0, expiresAt: EXPIRES_AT, payOrderNo: 'PAY-GB-3',
          releaseReason: 'BUYER_CANCELLED', releasedAt: SERVER_TIME, createdAt: SERVER_TIME, updatedAt: SERVER_TIME,
        },
      ],
    })
    expect(mine.get('[data-testid="mini-group-refund-progress"]').text()).toContain('AS-GB-2')
    expect(mine.text()).toContain('退款金额：¥88.00')
    expect(mine.text()).toContain('未支付占位已取消/释放')
    expect(mine.text()).toContain('BUYER_CANCELLED')
    events.unload()
    mine.unmount()
    vi.unstubAllGlobals()

    const requests2: UniRequest[] = []
    const installed2 = installUni((req) => requests2.push(req))
    api.tokenStore.clear()
    async function respond2(matcher: string | ((url: URL) => boolean), data: unknown, statusCode = 200) {
      for (let i = 0; i < 30; i += 1) {
        await flushPromises()
        const idx = requests2.findIndex((r) => {
          const u = new URL(r.url)
          return typeof matcher === 'string' ? u.pathname.endsWith(matcher) : matcher(u)
        })
        if (idx >= 0) {
          const req = requests2.splice(idx, 1)[0]!
          req.success({ statusCode, data })
          await flushPromises()
          return req
        }
      }
      throw new Error(`未收到请求 ${String(matcher)}`)
    }
    const { wrapper: detail, events: detailEvents } = mountPage(MiniProductDetail, { id: 'SPU1' })
    await respond2('/spus/SPU1', {
      spu: { id: 'SPU1', merchantId: '1', title: '拼团耳机', itemType: 'PHYSICAL', minPriceCents: 9900, maxPriceCents: 9900 },
      skus: [{ id: 'SKU1', spuId: 'SPU1', skuCode: 'S1', skuName: '曜石黑', spec: {}, salePriceCents: 9900, marketPriceCents: 9900, availableQty: 8, status: 'ACTIVE' }],
    })
    await respond2('/group-buys/activities', { items: [{ activity: groupActivity, items: [groupItem] }] })
    await respond2((u) => u.pathname.endsWith('/group-buys/activities/1/groups'), {
      items: [pendingGroup], total: 1, page: 1, pageSize: 20, serverTime: SERVER_TIME,
    })
    expect(detail.find('[data-testid="mini-product-group-buy-panel"]').text()).toContain('¥88.00')
    expect(detail.get('[data-testid="mini-group-countdown-G1"]').text()).toContain('剩余')
    await detail.get('[data-testid="mini-group-join-G1"]').trigger('tap')
    expect(installed2.uni.navigateTo).toHaveBeenCalledWith({ url: '/pages/group-buy/group?groupNo=G1' })
    detailEvents.unload()
    detail.unmount()
  })
})

describe('Phase H3 管理后台拼团配置与记录视图', () => {
  const adminUser: CurrentUserResponse = {
    sessionId: 'sess-h3',
    roles: [],
    permissions: ['mall:groupbuy:read', 'mall:groupbuy:write'],
    profile: {
      id: '1', username: 'admin', nickname: 'Admin', email: null, phone: null, gender: 'UNKNOWN',
      deptId: null, avatarUrl: null, isSuperAdmin: true, pwdResetAt: null, updatedAt: '2026-01-01T00:00:00.000Z',
    },
  }
  it('Admin 拼团活动配置、入口开关与拼团记录列表', async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = (input instanceof Request ? input.method : init?.method) ?? 'GET'
      if (url.includes('/api/v1/mall/admin/group-buys/activities') && method === 'GET') {
        return jsonResponse({ items: [groupActivity], total: 1, page: 1, pageSize: 20 })
      }
      if (url.includes('/api/v1/mall/admin/group-buys/activities/1') && method === 'PUT') {
        return jsonResponse({ activity: { ...groupActivity, buyerEntryEnabled: true, version: 2 }, items: [groupItem] })
      }
      if (url.includes('/api/v1/mall/admin/group-buys/groups')) {
        return jsonResponse({
          items: [{ id: 'G1ID', groupNo: 'G1', activityId: '1', activityTitle: '周末双人拼团', itemId: 'I1', merchantId: '1', skuId: 'SKU1', spuId: 'SPU1', spuTitle: '拼团耳机', skuName: '曜石黑', groupPriceCents: 8800, leaderMemberId: '1', requiredMembers: 2, joinedMembers: 1, paidMembers: 1, status: 'PENDING', expiresAt: EXPIRES_AT, version: 1, createdAt: SERVER_TIME, updatedAt: SERVER_TIME }],
          total: 1, page: 1, pageSize: 20, serverTime: SERVER_TIME,
        })
      }
      return jsonResponse({})
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createAdminApi({ baseUrl: 'http://localhost', storage: createMemoryStorage(), fetch: fetchMock as never })
    api.tokenStore.setSession({ accessToken: 'admin-token' })
    configureAdminApi(api)
    const auth = useAuthStore(pinia)
    auth.user = adminUser
    auth.bootstrapped = true
    const wrapper = mount(AdminGroupBuyView)
    await flushPromises()
    await flushPromises()
    expect(wrapper.get('[data-testid="admin-group-buy-view"]').text()).toContain('周末双人拼团')
    expect(wrapper.get('[data-testid="group-buy-record-G1"]').text()).toContain('拼团耳机')
    expect(wrapper.get('[data-testid="group-buy-record-G1"]').text()).toContain('待成团')
    await wrapper.get('[data-testid="group-buy-entry-toggle-1"]').trigger('click')
    await flushPromises()
    const putCall = fetchMock.mock.calls.find(([input, init]) => {
      const method = (input instanceof Request ? input.method : init?.method) ?? 'GET'
      return reqUrl(input).includes('/admin/group-buys/activities/1') && method === 'PUT'
    })
    expect(putCall).toBeTruthy()
    wrapper.unmount()
  })

  it('Merchant 店铺拼团记录与活动列表', async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.includes('/api/v1/mall/merchant/group-buys/activities')) {
        return jsonResponse({ items: [{ ...groupActivity, title: '本店拼团' }], total: 1, page: 1, pageSize: 20 })
      }
      if (url.includes('/api/v1/mall/merchant/group-buys/groups')) {
        return jsonResponse({
          items: [{ id: 'G1ID', groupNo: 'G1', activityId: '1', activityTitle: '本店拼团', itemId: 'I1', merchantId: '1', skuId: 'SKU1', spuId: 'SPU1', spuTitle: '拼团耳机', skuName: '曜石黑', groupPriceCents: 8800, leaderMemberId: '1', requiredMembers: 2, joinedMembers: 1, paidMembers: 1, status: 'PENDING', expiresAt: EXPIRES_AT, version: 1, createdAt: SERVER_TIME, updatedAt: SERVER_TIME }],
          total: 1, page: 1, pageSize: 20, serverTime: SERVER_TIME,
        })
      }
      return jsonResponse({})
    })
    const api = createMerchantApi({ baseUrl: 'http://localhost', storage: createMemoryStorage(), fetch: fetchMock as never })
    api.tokenStore.setSession({ accessToken: 'merchant-token' })
    configureMerchantApi(api)
    const wrapper = mount(MerchantGroupBuyView)
    await flushPromises()
    await flushPromises()
    expect(wrapper.get('[data-testid="merchant-group-buy-view"]').text()).toContain('本店拼团')
    expect(wrapper.get('[data-testid="merchant-group-buy-record-G1"]').text()).toContain('拼团耳机')
    wrapper.unmount()
  })
})
