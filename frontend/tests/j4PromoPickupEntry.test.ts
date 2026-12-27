import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createRealmTokenStore, type StorageLike } from '@ledgermall/api'
import { createStorefrontApi } from '@storefront/api/storefrontClient'
import { configureStorefrontApi, useMemberAuthStore } from '@storefront/stores/auth'
import { createStorefrontRouter, createTestRouterHistory } from '@storefront/router'
import SeckillView from '@storefront/views/seckill/SeckillView.vue'
import GroupBuyPanel from '@storefront/views/groupbuy/GroupBuyPanel.vue'

// Phase J4: 拼团/秒杀与自提互斥矩阵的 UI 入口验证。
// 秒杀与拼团走专用下单接口，界面不得出现自提入口，提交体不得携带
// fulfillmentType / pickupStoreId 字段（自提仅保留给普通订单结算页）。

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
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })
}

const seckillActivity = {
  items: [{
    activity: {
      id: '501', tenantId: 'default', merchantId: '1', title: '整点秒杀专场',
      startAt: '2026-12-07T00:00:00.000Z', endAt: '2026-12-08T00:00:00.000Z',
      status: 'ACTIVE', version: 1,
      createdAt: '2026-12-07T00:00:00.000Z', updatedAt: '2026-12-07T00:00:00.000Z',
    },
    items: [{
      id: '801', tenantId: 'default', activityId: '501', merchantId: '1', spuId: '100', skuId: '101',
      spuTitle: '降噪耳机', skuName: '标准版', salePriceCents: 19900, seckillPriceCents: 9900,
      totalStock: 10, remainingStock: 8, onceLimit: 2, userTotalLimit: 4,
      sortOrder: 0, status: 'ACTIVE', version: 1,
      createdAt: '2026-12-07T00:00:00.000Z', updatedAt: '2026-12-07T00:00:00.000Z',
    }],
  }],
}
const placement = {
  payOrder: { payOrderNo: 'PAY-SEC-1', payAmountCents: 9900, currency: 'CNY', status: 'UNPAID' },
  orders: [], paymentInitiation: null, idempotentReplay: false,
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

afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals() })

describe('Phase J4 秒杀与拼团下单不提供自提入口', () => {
  it('秒杀页无自提入口，提交体不含自提字段', async () => {
    let orderBody: Record<string, unknown> | null = null
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = (input instanceof Request ? input.method : init?.method) ?? 'GET'
      if (url.endsWith('/api/v1/mall/seckill/activities')) return jsonResponse(seckillActivity)
      if (url.endsWith('/api/v1/mall/risk/captcha-policy')) return jsonResponse({ seckillCaptchaEnabled: false })
      if (url.endsWith('/api/v1/mall/payment-channels')) return jsonResponse({ items: [channel] })
      if (url.endsWith('/api/v1/mall/addresses')) return jsonResponse({ items: [] })
      if (url.endsWith('/api/v1/mall/seckill/orders') && method === 'POST') {
        orderBody = JSON.parse(String(init?.body ?? (input instanceof Request ? await input.clone().text() : '')))
        return jsonResponse(placement, 201)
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
    await router.push('/seckill')
    await router.isReady()
    const replaceSpy = vi.spyOn(router, 'replace').mockResolvedValue(undefined)

    const wrapper = mount(SeckillView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    await flushPromises()
    expect(wrapper.get('[data-testid="seckill-non-stackable-notice"]').text()).toContain('营销互斥')
    expect(wrapper.find('[data-testid="checkout-fulfillment-pickup"]').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('门店自提')

    await wrapper.get('[data-testid="seckill-buy-btn-101"]').trigger('click')
    for (let i = 0; i < 6; i += 1) await flushPromises()
    expect(orderBody).not.toBeNull()
    expect(orderBody).toMatchObject({ activityId: '501', skuId: '101', quantity: 1, payChannel: 'MOCK_GATEWAY' })
    expect(Object.keys(orderBody as Record<string, unknown>))
      .toEqual(expect.not.arrayContaining(['fulfillmentType', 'pickupStoreId']))
    expect(replaceSpy).toHaveBeenCalledWith({ name: 'pay', params: { payOrderNo: 'PAY-SEC-1' } })
    wrapper.unmount()
  })

  it('拼团面板无自提入口，开团提交体不含自提字段', async () => {
    vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] })
    vi.setSystemTime(new Date(SERVER_TIME))
    let orderBody: Record<string, unknown> | null = null
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = (input instanceof Request ? input.method : init?.method) ?? 'GET'
      if (url.includes('/api/v1/mall/group-buys/activities/1/groups')) {
        return jsonResponse({ items: [pendingGroup], total: 1, page: 1, pageSize: 20, serverTime: SERVER_TIME })
      }
      if (url.endsWith('/api/v1/mall/group-buys/activities')) {
        return jsonResponse({ items: [{ activity: groupActivity, items: [groupItem] }] })
      }
      if (url.endsWith('/api/v1/mall/payment-channels')) return jsonResponse({ items: [channel] })
      if (url.endsWith('/api/v1/mall/addresses')) return jsonResponse({ items: [address] })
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
    expect(wrapper.find('[data-testid="checkout-fulfillment-pickup"]').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('门店自提')

    await wrapper.get('[data-testid="group-buy-join-G1"]').trigger('click')
    for (let i = 0; i < 6; i += 1) await flushPromises()
    expect(orderBody).not.toBeNull()
    expect(orderBody).toMatchObject({ itemId: 'I1', groupId: 'G1ID', quantity: 1, payChannel: 'MOCK_GATEWAY', addressId: 'A1' })
    expect(Object.keys(orderBody as Record<string, unknown>))
      .toEqual(expect.not.arrayContaining(['fulfillmentType', 'pickupStoreId']))
    expect(replaceSpy).toHaveBeenCalledWith({ name: 'pay', params: { payOrderNo: 'PAY-GB-1' } })
    wrapper.unmount()
  })
})
