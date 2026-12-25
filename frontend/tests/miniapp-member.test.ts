import { flushPromises } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { miniappApi as api } from '../apps/miniapp/src/api/uniClient'
import { installUni, mountPage, type UniRequest } from './miniappHarness'
import Checkout from '../apps/miniapp/src/pages/checkout/index.vue'
import Coupons from '../apps/miniapp/src/pages/member/coupons.vue'
import Profile from '../apps/miniapp/src/pages/member/index.vue'
import Favorites from '../apps/miniapp/src/pages/member/favorites.vue'
import Addresses from '../apps/miniapp/src/pages/member/addresses.vue'
import { returnSelection } from '../apps/miniapp/src/pages/member/selection'

function setup() {
  const requests: UniRequest[] = []
  const { uni } = installUni(r => requests.push(r))
  api.tokenStore.setSession({ accessToken: 'member-a' })
  async function respond(path: string, data: unknown, statusCode = 200) {
    await flushPromises()
    const index = requests.findIndex(r => new URL(r.url).pathname.endsWith(path))
    if (index < 0) throw new Error(`未收到请求 ${path}`)
    const req = requests.splice(index, 1)[0]!
    req.success({ statusCode, data })
    await flushPromises()
    return req
  }
  return { uni, requests, respond }
}
const address = { id: '22', receiverName: '张三', detailAddress: '一号路', isDefault: true }
const coupon = { id: '4', couponNo: 'C1', templateId: '9', templateName: '测试券', status: 'AVAILABLE', thresholdCents: 100, validTo: '2030-01-01T00:00:00Z' }
const preview = { goodsAmountCents: 1000, shippingAmountCents: 156, totalDiscountCents: 215, payAmountCents: 941, groups: [] }
afterEach(() => vi.unstubAllGlobals())

describe('小程序会员与结算', () => {
  it('提交时使用预览的地址与券，不上传金额，重复点击仅创建一单', async () => {
    const { requests, respond } = setup()
    const { wrapper, events } = mountPage(Checkout, { skuId: '8', quantity: '2' })
    await respond('/addresses', { items: [address] })
    await respond('/coupons/mine', { items: [coupon] })
    await respond('/pickup/options', { pickupEnabled: false, stores: [] })
    await respond('/preview', preview)
    returnSelection({ couponNo: coupon.couponNo })
    events.show()
    await respond('/addresses', { items: [address] })
    await respond('/coupons/mine', { items: [coupon] })
    await respond('/pickup/options', { pickupEnabled: false, stores: [] })
    const req = await respond('/preview', preview)
    expect(JSON.parse(req.data!)).toEqual({ items: [{ skuId: '8', quantity: 2 }], addressId: '22', couponNo: 'C1' })
    expect(wrapper.text()).toContain('运费 ¥1.56')
    expect(wrapper.text()).toContain('优惠 ¥2.15')
    expect(wrapper.text()).toContain('应付 ¥9.41')
    await wrapper.get('.primary').trigger('tap')
    await wrapper.get('.primary').trigger('tap')
    await respond('/oauth-bindings', { items: [{ provider: 'WECHAT_MINIAPP', openId: 'wx' }] })
    const order = await respond('/orders', { payOrder: { payOrderNo: 'p' }, paymentInitiation: { extraParams: {} } })
    expect(JSON.parse(order.data!)).toEqual({ ...JSON.parse(req.data!), payChannel: 'WECHAT_PAY', tradeType: 'JSAPI', openId: 'wx', idempotencyKey: order.header['idempotency-key'] ?? order.header['Idempotency-Key'] })
    await respond('/analytics/events', { eventId: 'e1', eventType: 'CHECKOUT_START', duplicate: false, merchantId: '5001', occurredAt: '2026-01-01T00:00:00.000Z', receivedAt: '2026-01-01T00:00:00.000Z' })
    expect(wrapper.text()).toContain('未取得微信支付参数')
    expect(wrapper.find('.primary').exists()).toBe(false)
    expect(requests).toHaveLength(0)
  })

  it('失效地址不得静默替换，清除旧金额且禁用提交；切换会员只使用新地址', async () => {
    const { requests, respond } = setup()
    const { wrapper, events } = mountPage(Checkout)
    async function book(item: typeof address) {
      await respond('/addresses', { items: [item] })
      await respond('/coupons/mine', { items: [] })
      await respond('/pickup/options', { pickupEnabled: false, stores: [] })
    }
    await book(address)
    await respond('/preview', preview)
    events.show()
    const next = { ...address, id: '33', receiverName: '李四' }
    await book(next)
    expect(wrapper.text()).toContain('地址已失效')
    expect(wrapper.find('.shipping').exists()).toBe(false)
    expect(wrapper.get('.primary').attributes('disabled')).toBeDefined()
    expect(requests).toHaveLength(0)
    api.tokenStore.setSession({ accessToken: 'member-b' })
    events.show()
    await book(next)
    expect(JSON.parse((await respond('/preview', preview)).data!)).toEqual({ addressId: '33', fromCart: true })
    expect(wrapper.text()).not.toContain('张三')
  })

  it('过期后微信登录原地恢复直购 SKU 与数量', async () => {
    const { uni, respond } = setup()
    vi.stubGlobal('wx', { login: ({ success }: { success: (r: { code: string }) => void }) => success({ code: 'temporary' }) })
    const { wrapper } = mountPage(Checkout, { skuId: '12', quantity: '3' })
    await respond('/addresses', {}, 401)
    await respond('/coupons/mine', {}, 401)
    await respond('/pickup/options', { pickupEnabled: false, stores: [] })
    await wrapper.get('.login').trigger('tap')
    await respond('/miniapp/login', { bound: true, accessToken: 'renewed' })
    await respond('/addresses', { items: [address] })
    await respond('/coupons/mine', { items: [] })
    await respond('/pickup/options', { pickupEnabled: false, stores: [] })
    const req = await respond('/preview', preview)
    expect(req.header.authorization ?? req.header.Authorization).toBe('Bearer renewed')
    expect(JSON.parse(req.data!).items).toEqual([{ skuId: '12', quantity: 3 }])
    expect(uni.navigateTo).not.toHaveBeenCalled()
  })

  it('领取中及达到限额后拦截重复领券，切换账号不展示旧券', async () => {
    const { requests, respond } = setup()
    const { wrapper, events } = mountPage(Coupons)
    await respond('/templates', { items: [{ id: '9', name: '测试券', status: 'ACTIVE', totalQuota: 2, issuedQty: 0, perMemberLimit: 1, validTo: coupon.validTo, thresholdCents: 100 }], page: 1, pageSize: 20, total: 1 })
    await respond('/mine', { items: [] })
    await wrapper.get('.claim').trigger('tap')
    await wrapper.get('.claim').trigger('tap')
    await respond('/9/claim', coupon)
    expect(wrapper.text()).toContain('可使用')
    await wrapper.get('button').trigger('tap')
    expect(wrapper.get('.claim').attributes('disabled')).toBeDefined()
    expect(requests).toHaveLength(0)
    api.tokenStore.setSession({ accessToken: 'member-b' })
    events.show()
    await flushPromises()
    expect(wrapper.text()).not.toContain('测试券')
  })

  it('资料脱敏、收藏删除、设默认地址后刷新', async () => {
    const { respond } = setup()
    const profile = mountPage(Profile).wrapper
    await respond('/me', { nickname: '昵称', mobile: '13900001111' })
    expect(profile.text()).toContain('139****1111')
    const favorites = mountPage(Favorites).wrapper
    await respond('/favorites', { items: [{ id: '4', title: '耳机', minPriceCents: 200 }], total: 1, page: 1, pageSize: 20 })
    await favorites.get('button').trigger('tap')
    expect((await respond('/favorites/4', { favorited: false })).method).toBe('DELETE')
    await respond('/favorites', { items: [], total: 0, page: 1, pageSize: 20 })
    expect(favorites.text()).toContain('暂无收藏')
    const book = mountPage(Addresses).wrapper
    await respond('/tree', { items: [{ id: '1', children: [] }] })
    await respond('/addresses', { items: [{ ...address, isDefault: false }] })
    await book.findAll('button')[1]!.trigger('tap')
    expect((await respond('/22/default', address)).method).toBe('POST')
    await respond('/addresses', { items: [address] })
    await respond('/tree', { items: [{ id: '1', children: [] }] })
    expect(book.text()).not.toContain('设为默认')
    expect(book.text()).toContain('默认')
  })
})
