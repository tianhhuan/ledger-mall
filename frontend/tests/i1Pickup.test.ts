import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createRealmTokenStore, type StorageLike } from '@ledgermall/api'
import { createStorefrontApi } from '@storefront/api/storefrontClient'
import { configureStorefrontApi, useMemberAuthStore } from '@storefront/stores/auth'
import { createStorefrontRouter, createTestRouterHistory } from '@storefront/router'
import CheckoutView from '@storefront/views/checkout/CheckoutView.vue'
import { createAdminApi, type CurrentUserResponse } from '@/api/adminClient'
import { configureAdminApi, useAuthStore } from '@/stores/auth'
import AdminPickupView from '@/views/ops/PickupStoresView.vue'
import { createMerchantApi, type MerchantMeResponse } from '@merchant/api/merchantClient'
import { configureMerchantApi, useMerchantAuthStore } from '@merchant/stores/auth'
import MerchantPickupView from '@merchant/views/shipping/PickupStoresView.vue'
import { miniappApi as miniApi } from '../apps/miniapp/src/api/uniClient'
import { installUni, mountPage, type UniRequest } from './miniappHarness'
import MiniCheckout from '../apps/miniapp/src/pages/checkout/index.vue'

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
function reqMethod(input: RequestInfo | URL, init?: RequestInit): string {
  if (init?.method) return init.method.toUpperCase()
  if (typeof input !== 'string' && !(input instanceof URL)) return input.method.toUpperCase()
  return 'GET'
}
async function reqBody(input: RequestInfo | URL, init?: RequestInit): Promise<Record<string, unknown>> {
  const text = init?.body !== undefined ? String(init.body)
    : input instanceof Request ? await input.clone().text() : ''
  return text ? JSON.parse(text) as Record<string, unknown> : {}
}
function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })
}

const hours = Array.from({ length: 7 }, (_, i) => ({
  dayOfWeek: i + 1, openTime: '09:00', closeTime: i === 6 ? '16:00' : '18:00', closed: false,
}))
const pickupStore = {
  id: 'S1', tenantId: 'default', merchantId: '5001', storeNo: 'I1_STORE_A', name: 'A店自提点',
  contactName: 'A店店长', contactMobile: '13900559010',
  provinceName: '浙江省', cityName: '杭州市', districtName: '西湖区', detailAddress: '文三路 99 号',
  regionCode: '330106', businessHours: hours, status: 'ACTIVE', version: 1,
  createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z',
  productSpuIds: ['101'],
  staff: [{ id: 'T1', tenantId: 'default', merchantId: '5001', storeId: 'S1', staffNo: 'STAFF1', name: '核销员', mobile: '13900559011', roleCode: 'VERIFIER', status: 'ACTIVE', version: 1, createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z' }],
}
const pickupSnapshot = {
  storeId: 'S1', storeNo: 'I1_STORE_A', merchantId: '5001', name: 'A店自提点',
  contactName: 'A店店长', contactMobile: '13900559010',
  provinceName: '浙江省', cityName: '杭州市', districtName: '西湖区', detailAddress: '文三路 99 号',
  regionCode: '330106', businessHours: hours,
}
const cartView = {
  memberId: '1001',
  items: [{ id: 'C1', skuId: 'sku1', spuId: '101', merchantId: '5001', spuTitle: 'I1商品', skuName: '标准款', spec: {}, unitPriceCents: 3000, quantity: 1, selected: true, availableQty: 10, available: true, version: 1, createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z' }],
  selectedSubtotalCents: 3000, selectedTotalQty: 1,
}
function previewResponse(pickup: boolean) {
  return {
    currency: 'CNY', goodsAmountCents: 3000,
    shippingAmountCents: pickup ? 0 : 800,
    totalDiscountCents: 0, platformDiscountCents: 0, merchantDiscountCents: 0,
    payAmountCents: pickup ? 3000 : 3800,
    fulfillmentType: pickup ? 'PICKUP' : 'DELIVERY',
    ...(pickup ? { pickupStore: pickupSnapshot } : {}),
    couponNos: [], pointsUsed: 0, pointsDiscountCents: 0,
    groups: [{
      merchantId: '5001', goodsAmountCents: 3000, shippingAmountCents: pickup ? 0 : 800,
      totalDiscountCents: 0, platformDiscountCents: 0, merchantDiscountCents: 0,
      payableAmountCents: pickup ? 3000 : 3800,
      lines: [{ skuId: 'sku1', spuId: '101', merchantId: '5001', spuTitle: 'I1商品', skuName: '标准款', spec: {}, itemType: 'PHYSICAL', warehouseCode: 'DEFAULT', unitPriceCents: 3000, quantity: 1, lineSubtotalCents: 3000, totalDiscountCents: 0, platformDiscountCents: 0, merchantDiscountCents: 0, payableAmountCents: 3000 }],
    }],
  }
}

const adminUser: CurrentUserResponse = {
  sessionId: 'sess-i1', roles: [], permissions: ['mall:pickup:read', 'mall:pickup:write'],
  profile: { id: '1', username: 'admin', nickname: 'Admin', email: null, phone: null, gender: 'UNKNOWN', deptId: null, avatarUrl: null, isSuperAdmin: true, pwdResetAt: null, updatedAt: '2026-01-01T00:00:00.000Z' },
}
const merchantMe: MerchantMeResponse = {
  operator: { id: '9001', tenantId: 'default', operatorNo: 'OP-1', merchantId: '5001', username: 'm_owner', displayName: '店主', mobile: '13800138000', roleCode: 'OWNER', status: 'ACTIVE', tokenVersion: 1, version: 1, createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z' },
  merchant: { merchantId: '5001', tenantId: 'default', merchantCode: 'I1_MA', merchantName: 'I1店铺A', merchantType: 'THIRD_PARTY', status: 'ACTIVE', operateStatus: 'ACTIVE', contactName: '店主', contactMobile: '13800138000', settlementBankName: '招商银行', settlementBankAccountHolder: 'I1店铺A', settlementBankAccountMasked: '6214 **** **** 3344', defaultCommissionBps: 800, minWithdrawCents: 100, version: 1, createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z', settlementBalance: { totalBalanceCents: 0, frozenBalanceCents: 0, availableBalanceCents: 0 } },
}

afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals() })

describe('Phase I1 门店自提 Web/小程序与管理端冒烟', () => {
  it('Storefront CheckoutView 选择门店自提、免运费预览、提交保存门店快照', async () => {
    vi.stubGlobal('navigator', { clipboard: { writeText: vi.fn(async () => {}) } })
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'member-token' })
    let placedBody: Record<string, unknown> | null = null
    const previewBodies: Array<Record<string, unknown>> = []
    let finishDelivery: ((response: Response) => void) | undefined
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = reqMethod(input, init)
      if (url.includes('/api/v1/mall/pickup/options')) {
        return jsonResponse({ pickupEnabled: true, stores: [pickupStore] })
      }
      if (url.includes('/api/v1/mall/coupons/mine')) return jsonResponse({ items: [] })
      if (url.includes('/api/v1/mall/payment-channels')) {
        return jsonResponse({ items: [{ channelCode: 'LEDGER_BALANCE', displayName: '余额支付', enabled: true, configured: true, supportedTradeTypes: ['DEFAULT'] }] })
      }
      if (url.includes('/api/v1/mall/addresses')) return jsonResponse({ items: [] })
      if (url.includes('/api/v1/mall/cart') && method === 'GET') return jsonResponse(cartView)
      if (url.includes('/api/v1/mall/orders/preview') && method === 'POST') {
        const body = await reqBody(input, init)
        previewBodies.push(body)
        if (previewBodies.length === 2) return new Promise<Response>(resolve => { finishDelivery = resolve })
        return jsonResponse(previewResponse(body.fulfillmentType === 'PICKUP'))
      }
      if (url.includes('/api/v1/mall/orders') && !url.includes('/preview') && method === 'POST') {
        placedBody = await reqBody(input, init)
        return jsonResponse({
          payOrder: { payOrderNo: 'PAY-I1-1', payAmountCents: 3000, currency: 'CNY', status: 'UNPAID', shippingAmountCents: 0 },
          orders: [{ order: { orderNo: 'ORD-I1-1', payOrderNo: 'PAY-I1-1', fulfillmentType: 'PICKUP', pickupStore: pickupSnapshot, status: 'PENDING_PAYMENT' }, items: [], promoAllocations: [] }],
          idempotentReplay: false,
        }, 201)
      }
      return jsonResponse({})
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createStorefrontApi({ storage, fetch: fetchMock as never })
    configureStorefrontApi(api)
    const auth = useMemberAuthStore(pinia)
    auth.pathChecked = true
    auth.deploymentPath = 'b2b2c'
    auth.bootstrapped = true
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/checkout')
    await router.isReady()
    const wrapper = mount(CheckoutView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    await flushPromises()
    expect(wrapper.get('[data-testid="checkout-fulfillment-card"]').text()).toContain('履约方式')
    expect(wrapper.get('[data-testid="checkout-fulfillment-pickup"]').attributes('disabled')).toBeUndefined()
    // A delayed delivery quote must never replace the newer, shipping-free pickup quote.
    await wrapper.get('[data-testid="checkout-fulfillment-delivery"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="checkout-fulfillment-pickup"]').trigger('click')
    for (let i = 0; i < 5; i += 1) await flushPromises()
    expect(wrapper.get('[data-testid="checkout-pickup-stores-card"]').text()).toContain('A店自提点')
    expect(wrapper.get('[data-testid="checkout-pickup-store-S1"]').text()).toContain('文三路 99 号')
    const pickupPreview = previewBodies.find((b) => b.fulfillmentType === 'PICKUP')
    expect(pickupPreview).toMatchObject({ fulfillmentType: 'PICKUP', pickupStoreId: 'S1' })
    if (!finishDelivery) throw new Error('Delivery quote was not requested')
    finishDelivery(jsonResponse(previewResponse(false)))
    await flushPromises()
    expect(wrapper.get('[data-testid="checkout-pay-amount"]').text()).toBe('¥30.00')
    const previewResponseText = wrapper.text()
    expect(previewResponseText).toContain('¥30.00')
    const replaceSpy = vi.spyOn(router, 'replace').mockResolvedValue(undefined)
    await wrapper.get('[data-testid="place-order-btn"]').trigger('click')
    for (let i = 0; i < 6; i += 1) await flushPromises()
    expect(placedBody).toMatchObject({ fulfillmentType: 'PICKUP', pickupStoreId: 'S1' })
    expect(placedBody).not.toHaveProperty('addressId')
    expect(replaceSpy).toHaveBeenCalledWith({ name: 'pay', params: { payOrderNo: 'PAY-I1-1' } })
    wrapper.unmount()
  })

  it('Admin 门店自提页展示总开关/门店/可提商品/核销人员并支持切换开关', async () => {
    let settingBody: Record<string, unknown> | null = null
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = reqMethod(input, init)
      if (url.endsWith('/api/v1/mall/admin/pickup/settings') && method === 'GET') {
        return jsonResponse({ enabled: false, version: 1, updatedAt: '2026-01-01T00:00:00.000Z' })
      }
      if (url.endsWith('/api/v1/mall/admin/pickup/settings') && method === 'PUT') {
        settingBody = await reqBody(input, init)
        return jsonResponse({ enabled: true, version: 2, updatedAt: '2026-01-01T00:00:00.000Z' })
      }
      if (url.includes('/api/v1/mall/admin/pickup/stores')) {
        return jsonResponse({ items: [pickupStore], total: 1, page: 1, pageSize: 50 })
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
    const wrapper = mount(AdminPickupView, { global: { plugins: [pinia] } })
    await flushPromises()
    await flushPromises()
    expect(wrapper.get('[data-testid="admin-pickup-view"]').text()).toContain('门店自提管理')
    expect(wrapper.get('[data-testid="admin-pickup-setting-card"]').text()).toContain('自提已关闭')
    expect(wrapper.get('[data-testid="admin-pickup-store-S1"]').text()).toContain('A店自提点')
    expect(wrapper.get('[data-testid="admin-pickup-staff-T1"]').text()).toContain('核销员')
    await wrapper.get('[data-testid="admin-pickup-setting-toggle"]').trigger('click')
    for (let i = 0; i < 3; i += 1) await flushPromises()
    expect(settingBody).toMatchObject({ enabled: true, version: 1 })
    expect(wrapper.get('[data-testid="admin-pickup-setting-card"]').text()).toContain('自提已开启')
    wrapper.unmount()
  })

  it('Merchant 门店自提页仅展示本店门店并可创建门店', async () => {
    let createBody: Record<string, unknown> | null = null
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = reqMethod(input, init)
      if (url.includes('/api/v1/mall/merchant/pickup/settings')) {
        return jsonResponse({ enabled: true, version: 2, updatedAt: '2026-01-01T00:00:00.000Z' })
      }
      if (url.includes('/api/v1/mall/merchant/pickup/stores') && method === 'GET') {
        return jsonResponse({ items: [pickupStore], total: 1, page: 1, pageSize: 50 })
      }
      if (url.includes('/api/v1/mall/merchant/pickup/stores') && method === 'POST') {
        createBody = await reqBody(input, init)
        return jsonResponse({ ...pickupStore, id: 'S2', storeNo: String(createBody.storeNo), name: String(createBody.name) }, 201)
      }
      return jsonResponse({})
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createMerchantApi({ baseUrl: 'http://localhost', storage: createMemoryStorage(), fetch: fetchMock as never })
    api.tokenStore.setSession({ accessToken: 'merchant-token' })
    configureMerchantApi(api)
    const auth = useMerchantAuthStore(pinia)
    Object.assign(auth, { operator: merchantMe.operator, merchant: merchantMe.merchant, bootstrapped: true, moduleChecked: true, b2b2cEnabled: true })
    const wrapper = mount(MerchantPickupView, { global: { plugins: [pinia] } })
    await flushPromises()
    await flushPromises()
    expect(wrapper.get('[data-testid="merchant-pickup-view"]').text()).toContain('本店自提门店管理')
    expect(wrapper.get('[data-testid="merchant-pickup-setting-card"]').text()).toContain('自提已开启')
    expect(wrapper.get('[data-testid="merchant-pickup-store-S1"]').text()).toContain('A店自提点')
    await wrapper.get('[data-testid="merchant-pickup-create-store-no"]').setValue('S2')
    await wrapper.get('[data-testid="merchant-pickup-create-name"]').setValue('新门店')
    await wrapper.get('[data-testid="merchant-pickup-create-address"]').setValue('文二路 1 号')
    await wrapper.get('[data-testid="merchant-pickup-create-submit"]').trigger('click')
    for (let i = 0; i < 4; i += 1) await flushPromises()
    expect(createBody).toMatchObject({ storeNo: 'S2', name: '新门店', detailAddress: '文二路 1 号' })
    wrapper.unmount()
  })

  it('小程序结算可选择门店自提并以自提参数预览与下单', async () => {
    const requests: UniRequest[] = []
    installUni((req) => requests.push(req))
    miniApi.tokenStore.setSession({ accessToken: 'member-token' })
    async function respond(match: string | ((url: URL) => boolean), data: unknown, statusCode = 200) {
      for (let i = 0; i < 30; i += 1) {
        await flushPromises()
        const idx = requests.findIndex((r) => {
          const u = new URL(r.url)
          return typeof match === 'string' ? u.pathname.endsWith(match) : match(u)
        })
        if (idx >= 0) {
          const req = requests.splice(idx, 1)[0]!
          req.success({ statusCode, data })
          await flushPromises()
          return req
        }
      }
      throw new Error(`未收到请求 ${String(match)}`)
    }
    const address = { id: 'A1', receiverName: '张三', receiverMobile: '13800138000', provinceName: '浙江省', cityName: '杭州市', districtName: '西湖区', detailAddress: '文三路1号', isDefault: true }
    const { wrapper, events } = mountPage(MiniCheckout, { skuId: 'sku1', quantity: '1' })
    await respond('/addresses', { items: [address] })
    await respond('/coupons/mine', { items: [] })
    await respond('/pickup/options', { pickupEnabled: true, stores: [pickupStore] })
    const deliveryPreview = await respond('/preview', previewResponse(false))
    expect(JSON.parse(String(deliveryPreview.data))).toMatchObject({ items: [{ skuId: 'sku1', quantity: 1 }], addressId: 'A1' })
    await wrapper.get('[data-testid="mini-fulfillment-pickup"]').trigger('tap')
    await respond('/addresses', { items: [address] })
    await respond('/coupons/mine', { items: [] })
    await respond('/pickup/options', { pickupEnabled: true, stores: [pickupStore] })
    const pickupPreview = await respond('/preview', previewResponse(true))
    expect(JSON.parse(String(pickupPreview.data))).toMatchObject({ fulfillmentType: 'PICKUP', pickupStoreId: 'S1' })
    expect(wrapper.get('[data-testid="mini-pickup-store-S1"]').text()).toContain('A店自提点')
    await wrapper.get('[data-testid="mini-checkout-submit"]').trigger('tap')
    await respond('/oauth-bindings', { items: [{ provider: 'WECHAT_MINIAPP', openId: 'wx-openid' }] })
    const orderReq = await respond('/orders', {
      payOrder: { payOrderNo: 'PAY-MINI-1' },
      orders: [{ order: { orderNo: 'ORD-MINI-1', fulfillmentType: 'PICKUP', pickupStore: pickupSnapshot, status: 'PENDING_PAYMENT' }, items: [], promoAllocations: [] }],
      paymentInitiation: { extraParams: {} },
    }, 201)
    expect(JSON.parse(String(orderReq.data))).toMatchObject({ fulfillmentType: 'PICKUP', pickupStoreId: 'S1' })
    expect(JSON.parse(String(orderReq.data))).not.toHaveProperty('addressId')
    expect(wrapper.text()).toContain('未取得微信支付参数')
    events.unload()
    wrapper.unmount()
  })
})
