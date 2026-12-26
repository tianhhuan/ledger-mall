import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createRealmTokenStore, type StorageLike } from '@ledgermall/api'
import { createStorefrontApi } from '@storefront/api/storefrontClient'
import { configureStorefrontApi, useMemberAuthStore } from '@storefront/stores/auth'
import { createStorefrontRouter, createTestRouterHistory } from '@storefront/router'
import OrderDetailView from '@storefront/views/orders/OrderDetailView.vue'
import { createMerchantApi, type MerchantMeResponse } from '@merchant/api/merchantClient'
import { configureMerchantApi, useMerchantAuthStore } from '@merchant/stores/auth'
import MerchantVerifyView from '@merchant/views/pickup/VerifyView.vue'
import AdminVerifyView from '@/views/ops/PickupVerifyView.vue'
import { configureAdminApi, useAuthStore } from '@/stores/auth'
import { createAdminApi } from '@/api/adminClient'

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

const hours = Array.from({ length: 7 }, (_, i) => ({ dayOfWeek: i + 1, openTime: '09:00', closeTime: '18:00', closed: false }))
const pickupSnapshot = {
  storeId: 'S1', storeNo: 'I2_STORE_A', merchantId: '5001', name: 'I2自提A店',
  contactName: 'A店店长', contactMobile: '13900669010',
  provinceName: '浙江省', cityName: '杭州市', districtName: '西湖区', detailAddress: '文三路 99 号',
  regionCode: '330106', businessHours: hours,
}
const orderView = {
  id: '1', tenantId: 'default', orderNo: 'ORD-I2-1', payOrderId: 'P1', payOrderNo: 'PAY-I2-1',
  memberId: '1001', merchantId: '5001', fulfillmentType: 'PICKUP', pickupStore: pickupSnapshot,
  goodsAmountCents: 3000, shippingAmountCents: 0, totalDiscountCents: 0, platformDiscountCents: 0,
  merchantDiscountCents: 0, payableAmountCents: 3000, refundedAmountCents: 0, shippingRefundedCents: 0,
  settledPlatformPromoCents: 0, settledCommissionCents: 0, refundedPlatformPromoCents: 0,
  refundedCommissionCents: 0, status: 'PICKUP_PENDING_VERIFY',
  receiverName: 'A店店长', receiverMobile: '13900669010', receiverAddress: '浙江省 杭州市 西湖区 文三路 99 号',
  version: 1, createdAt: '2026-01-01T11:50:00.000Z', updatedAt: '2026-01-01T12:00:00.000Z',
  paidAt: '2026-01-01T12:00:00.000Z',
}
const credential = {
  orderNo: 'ORD-I2-1', storeId: 'S1', storeName: 'I2自提A店', storeAddress: '浙江省 杭州市 西湖区 文三路 99 号',
  shortCode: '123456', credentialToken: 'a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6',
  expiresAt: '2026-01-01T12:05:00.000Z', serverTime: '2026-01-01T12:00:00.000Z', maxAttempts: 5,
}
const merchantMe: MerchantMeResponse = {
  operator: { id: '9001', tenantId: 'default', operatorNo: 'OP-1', merchantId: '5001', username: 'm_owner', displayName: '店主', mobile: '13800138000', roleCode: 'OWNER', status: 'ACTIVE', tokenVersion: 1, version: 1, createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z' },
  merchant: { merchantId: '5001', tenantId: 'default', merchantCode: 'I2_MA', merchantName: 'I2店铺A', merchantType: 'THIRD_PARTY', status: 'ACTIVE', operateStatus: 'ACTIVE', contactName: '店主', contactMobile: '13800138000', settlementBankName: '招商银行', settlementBankAccountHolder: 'I2店铺A', settlementBankAccountMasked: '6214 **** **** 3344', defaultCommissionBps: 800, minWithdrawCents: 100, version: 1, createdAt: '2026-01-01T00:00:00.000Z', updatedAt: '2026-01-01T00:00:00.000Z', settlementBalance: { totalBalanceCents: 0, frozenBalanceCents: 0, availableBalanceCents: 0 } },
}
const verifyPreview = {
  previewId: '101', serverTime: '2026-01-01T12:00:00.000Z',
  orderNo: 'ORD-I2-1', orderStatus: 'PICKUP_PENDING_VERIFY', fulfillmentType: 'PICKUP',
  merchantId: '5001', storeId: 'S1', storeName: 'I2自提A店', storeAddress: '浙江省 杭州市 西湖区 文三路 99 号',
  buyerDisplayName: 'I**', payableAmountCents: 3000, refundedAmountCents: 0,
  paidAt: '2026-01-01T12:00:00.000Z',
  items: [{ id: 'OI1', spuTitle: 'I2商品', skuName: '标准款', quantity: 1, refundedQty: 0 }],
  credentialExpiresAt: '2026-01-01T12:05:00.000Z', attemptsRemaining: 4,
}

afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); vi.unstubAllGlobals() })

describe.each(['admin', 'merchant'])('J2 %s 核销确认一致性', (realm) => {
  it('改码、乱序、扫码、再次核对和过期废弃旧预览；双击仅提交一次已核对的凭证', async () => {
    const pending: Array<(r: Response) => void> = []
    const confirms: Array<Record<string, unknown>> = []
    const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
      const url = reqUrl(input)
      const base = `/api/v1/mall/${realm}/pickup/verification/`
      if (url.endsWith(base + 'lookup')) return new Promise<Response>(resolve => pending.push(resolve))
      if (url.endsWith(base + 'confirm')) {
        confirms.push(await reqBody(input, init))
        return jsonResponse({ order: { orderNo: 'B', status: 'COMPLETED' } })
      }
      if (url.includes(base + 'logs')) return jsonResponse({ items: [], total: 0, page: 1, pageSize: 20 })
      throw new Error('Unexpected pickup route')
    })
    const pinia = createPinia()
    setActivePinia(pinia)
    const options = { baseUrl: 'http://localhost', storage: createMemoryStorage(), fetch: fetchMock }
    if (realm === 'admin') {
      const api = createAdminApi(options)
      api.tokenStore.setSession({ accessToken: 'admin-test' })
      configureAdminApi(api)
      useAuthStore(pinia).user = {
        sessionId: 'j2', permissions: ['mall:pickup:verify'], roles: [],
        profile: { id: '1', username: 'verifier', nickname: 'Verifier', email: null, phone: null, gender: 'UNKNOWN',
          deptId: null, avatarUrl: null, isSuperAdmin: false, pwdResetAt: null, updatedAt: '2026-01-01T00:00:00.000Z' },
      }
    } else {
      const api = createMerchantApi(options)
      api.tokenStore.setSession({ accessToken: 'merchant-test' })
      configureMerchantApi(api)
    }
    const wrapper = mount(realm === 'admin' ? AdminVerifyView : MerchantVerifyView, { global: { plugins: [pinia] } })
    const el = (part: string) => wrapper.find(`[data-testid="${realm}-verify-${part}"]`)
    const query = async (value: string) => {
      await el('code').setValue(value)
      await el('lookup-btn').trigger('click')
      await flushPromises()
      expect(el('confirm-btn').exists()).toBe(false)
    }
    const a = { ...verifyPreview, orderNo: 'A', storeId: '1' }
    const b = { ...verifyPreview, orderNo: 'B', storeId: '2', previewId: '102' }
    await query('111111')
    pending[0](jsonResponse(a))
    await flushPromises()
    expect(el('preview').text()).toContain('订单 · A')
    await el('code').setValue('222222')
    expect(el('confirm-btn').exists()).toBe(false)
    await query('111111')
    await query('222222')
    pending[2](jsonResponse(b))
    await flushPromises()
    pending[1](jsonResponse(a))
    await flushPromises()
    expect(el('preview').text()).toContain('订单 · B')
    await query('222222')
    pending[3](jsonResponse({ ...b, credentialExpiresAt: b.serverTime }))
    await flushPromises()
    expect(el('preview').exists()).toBe(false)
    await query('111111')
    pending[4](jsonResponse(a))
    await flushPromises()
    const stop = vi.fn()
    vi.stubGlobal('navigator', { mediaDevices: { getUserMedia: async () => ({ getTracks: () => [{ stop }] }) } })
    vi.spyOn(HTMLVideoElement.prototype, 'play').mockResolvedValue(undefined)
    vi.spyOn(HTMLMediaElement.prototype, 'srcObject', 'set').mockImplementation(() => {})
    vi.stubGlobal('BarcodeDetector', class {
      async detect() { return [{ rawValue: 'qr-for-B' }] }
    })
    await el('scan-btn').trigger('click')
    await vi.waitFor(() => expect(pending).toHaveLength(6))
    expect(stop).toHaveBeenCalledOnce()
    expect(el('confirm-btn').exists()).toBe(false)
    pending[5](jsonResponse(b))
    await flushPromises()
    expect(el('preview').text()).toContain('订单 · B')
    const button = el('confirm-btn')
    await Promise.all([button.trigger('click'), button.trigger('click')])
    await flushPromises()
    expect(confirms).toEqual([{ code: 'qr-for-B', previewId: '102', orderNo: 'B', storeId: '2' }])
    expect(el('success').text()).toContain('订单 B')
    wrapper.unmount()
  })
})

describe('Phase I2 自提凭证展示与移动扫码核销冒烟', () => {
  it('Storefront 订单详情展示自提凭证短码/二维码/门店快照与有效期', async () => {
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'member-token' })
    let credentialRequested = false
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = reqMethod(input, init)
      if (url.includes('/api/v1/mall/orders/') && url.endsWith('/pickup-credential') && method === 'POST') {
        credentialRequested = true
        return jsonResponse(credential)
      }
      if (url.endsWith('/api/v1/mall/orders/ORD-I2-1') && method === 'GET') {
        return jsonResponse({ order: orderView, items: [], promoAllocations: [] })
      }
      if (url.includes('/shipments') || url.includes('/after-sales') || url.includes('/reviews') || url.includes('/invoices')) {
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 20, summary: { totalCount: 0, avgRatingTimes100: 0, positiveCount: 0 } })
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
    await router.push('/orders/ORD-I2-1')
    await router.isReady()
    const wrapper = mount(OrderDetailView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    await flushPromises()
    expect(credentialRequested).toBe(true)
    expect(wrapper.get('[data-testid="order-pickup-store"]').text()).toContain('I2自提A店')
    expect(wrapper.get('[data-testid="pickup-credential-card"]').text()).toContain('自提核销凭证')
    expect(wrapper.get('[data-testid="pickup-short-code"]').text()).toBe('123456')
    expect(wrapper.find('[data-testid="pickup-qr-image"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="pickup-credential-countdown"]').text()).toMatch(/00:0[45]:\d\d/)
    expect(wrapper.text()).toContain('最多尝试 5 次')
    expect(wrapper.find('[data-testid="open-after-sale-btn"]').exists()).toBe(true)
    wrapper.unmount()
  })

  it('Merchant 移动扫码核销页核对订单、确认核销并查询审计日志（不展示明文码）', async () => {
    const lookups: Array<Record<string, unknown>> = []
    const confirms: Array<Record<string, unknown>> = []
    let logsCalls = 0
    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = reqMethod(input, init)
      if (url.endsWith('/api/v1/mall/merchant/pickup/verification/lookup') && method === 'POST') {
        lookups.push(await reqBody(input, init))
        return jsonResponse(verifyPreview)
      }
      if (url.endsWith('/api/v1/mall/merchant/pickup/verification/confirm') && method === 'POST') {
        confirms.push(await reqBody(input, init))
        return jsonResponse({
          order: { orderNo: 'ORD-I2-1', status: 'COMPLETED', completedAt: '2026-01-01T12:01:00.000Z', fulfillmentType: 'PICKUP' },
          items: [], promoAllocations: [],
        })
      }
      if (url.includes('/api/v1/mall/merchant/pickup/verification/logs')) {
        logsCalls += 1
        return jsonResponse({
          items: [
            { id: 'L1', tenantId: 'default', storeId: 'S1', staffId: 'T1', operatorId: '9001', orderNo: 'ORD-I2-1', action: 'CONFIRM', result: 'SUCCESS', channel: 'SHORT_CODE', createdAt: '2026-01-01T12:01:00.000Z' },
          ],
          total: 1, page: 1, pageSize: 20,
        })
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
    const wrapper = mount(MerchantVerifyView, { global: { plugins: [pinia] } })
    await flushPromises()
    expect(wrapper.get('[data-testid="merchant-verify-logs-card"]').text()).toContain('CONFIRM')
    await wrapper.get('[data-testid="merchant-verify-code"]').setValue('123456')
    await wrapper.get('[data-testid="merchant-verify-lookup-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="merchant-verify-preview"]').text()).toContain('ORD-I2-1')
    expect(wrapper.get('[data-testid="merchant-verify-preview"]').text()).toContain('I2商品')
    expect(wrapper.get('[data-testid="merchant-verify-preview"]').text()).toContain('I**')
    expect(wrapper.get('[data-testid="merchant-verify-preview"]').text()).toContain('30.00')
    expect(lookups).toEqual([{ code: '123456' }])
    await wrapper.get('[data-testid="merchant-verify-confirm-btn"]').trigger('click')
    await flushPromises()
    await flushPromises()
    expect(confirms).toEqual([{ code: '123456', orderNo: 'ORD-I2-1', storeId: 'S1', previewId: '101' }])
    expect(wrapper.get('[data-testid="merchant-verify-success"]').text()).toContain('核销成功')
    expect(logsCalls).toBeGreaterThanOrEqual(3)
    // Log API response never contains plaintext credential display fields.
    expect(wrapper.get('[data-testid="merchant-verify-logs-card"]').text()).not.toContain('credentialToken')
    expect(wrapper.get('[data-testid="merchant-verify-logs-card"]').text()).not.toContain('shortCode')
    wrapper.unmount()
  })
})
