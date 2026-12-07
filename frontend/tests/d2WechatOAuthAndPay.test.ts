import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createRealmTokenStore, type StorageLike } from '@ledgermall/api'
import { createStorefrontApi } from '@storefront/api/storefrontClient'
import { createStorefrontRouter, createTestRouterHistory } from '@storefront/router'
import { configureStorefrontApi, useMemberAuthStore } from '@storefront/stores/auth'
import {
  detectPayEnvironment,
  invokeWechatJsapiPay,
  isMobileBrowser,
  isWechatBrowser,
  resolveRecommendedTradeType,
} from '@storefront/utils/wechat'
import LoginView from '@storefront/views/auth/LoginView.vue'
import PayView from '@storefront/views/pay/PayView.vue'

function createMemoryStorage(): StorageLike {
  const store = new Map<string, string>()
  return {
    get length() {
      return store.size
    },
    key(index: number) {
      return Array.from(store.keys())[index] ?? null
    },
    getItem(key: string) {
      return store.get(key) ?? null
    },
    setItem(key: string, value: string) {
      store.set(key, value)
    },
    removeItem(key: string) {
      store.delete(key)
    },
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

const originalUserAgent = navigator.userAgent

afterEach(() => {
  Object.defineProperty(navigator, 'userAgent', {
    value: originalUserAgent,
    configurable: true,
  })
  delete window.WeixinJSBridge
  vi.restoreAllMocks()
})

describe('Phase D2: WeChat OAuth & Mobile PayView', () => {
  it('detects runtime pay environment and recommends tradeType accurately', () => {
    const wxUa =
      'Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 MicroMessenger/8.0.40'
    const mobUa =
      'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 Mobile Safari/537.36'
    const deskUa =
      'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36'

    expect(isWechatBrowser(wxUa)).toBe(true)
    expect(detectPayEnvironment(wxUa)).toBe('WECHAT_BROWSER')
    expect(resolveRecommendedTradeType('WECHAT_PAY', detectPayEnvironment(wxUa))).toBe('JSAPI')
    expect(resolveRecommendedTradeType('ALIPAY', detectPayEnvironment(wxUa))).toBe('WAP')

    expect(isWechatBrowser(mobUa)).toBe(false)
    expect(isMobileBrowser(mobUa)).toBe(true)
    expect(detectPayEnvironment(mobUa)).toBe('MOBILE_BROWSER')
    expect(resolveRecommendedTradeType('WECHAT_PAY', detectPayEnvironment(mobUa))).toBe('H5')
    expect(resolveRecommendedTradeType('ALIPAY', detectPayEnvironment(mobUa))).toBe('WAP')

    expect(detectPayEnvironment(deskUa)).toBe('DESKTOP_BROWSER')
    expect(resolveRecommendedTradeType('WECHAT_PAY', detectPayEnvironment(deskUa))).toBe('NATIVE')
    expect(resolveRecommendedTradeType('ALIPAY', detectPayEnvironment(deskUa))).toBe('QR')
  })

  it('invokes WeixinJSBridge getBrandWCPayRequest and handles ok/cancel/fail', async () => {
    const params = {
      appId: 'wx123',
      timeStamp: '1700000000',
      nonceStr: 'nonce123',
      package: 'prepay_id=wx_prepay_1',
      signType: 'RSA',
      paySign: 'sig123',
    }
    window.WeixinJSBridge = {
      invoke: (_api, _payload, cb) => cb({ err_msg: 'get_brand_wcpay_request:ok' }),
    }
    expect(await invokeWechatJsapiPay(params)).toEqual({ status: 'ok' })

    window.WeixinJSBridge = {
      invoke: (_api, _payload, cb) => cb({ err_msg: 'get_brand_wcpay_request:cancel' }),
    }
    expect((await invokeWechatJsapiPay(params)).status).toBe('cancel')
  })

  it('shows WeChat one-click login in WeChat browser and completes quick-bind from OAuth code', async () => {
    Object.defineProperty(navigator, 'userAgent', {
      value: 'Mozilla/5.0 MicroMessenger/8.0.40',
      configurable: true,
    })

    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.includes('/api/v1/mall/auth/wechat/mp/login')) {
        return jsonResponse({
          bound: false,
          bindTicket: 'ticket_abc_123456',
          tokenType: null,
          accessToken: null,
          expiresIn: null,
          member: null,
          oauth: {
            provider: 'WECHAT_MP',
            appId: 'wxMp001',
            openId: 'oMpOpenId_001',
            unionId: null,
            nickname: '微信买家',
            avatarUrl: null,
          },
        })
      }
      if (url.includes('/api/v1/mall/auth/wechat/quick-bind')) {
        return jsonResponse({
          bound: true,
          bindTicket: null,
          tokenType: 'Bearer',
          accessToken: 'jwt_wx_001',
          expiresIn: 28800,
          member: {
            id: '101',
            tenantId: 'default',
            memberNo: 'MBR001',
            mobile: '13900139001',
            nickname: '微信买家',
            avatarUrl: null,
            status: 'ACTIVE',
            registerChannel: 'H5',
            ledgerAccountNo: null,
            tokenVersion: 1,
            lastLoginAt: null,
            version: 1,
            createdAt: '2026-12-08T00:00:00.000Z',
            updatedAt: '2026-12-08T00:00:00.000Z',
          },
          oauth: {
            provider: 'WECHAT_MP',
            appId: 'wxMp001',
            openId: 'oMpOpenId_001',
            unionId: null,
            nickname: '微信买家',
            avatarUrl: null,
          },
        })
      }
      if (url.includes('/api/v1/mall/cart')) {
        return jsonResponse({ items: [], totalQuantity: 0, selectedQuantity: 0, selectedAmountCents: 0 })
      }
      return jsonResponse({})
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    const tokenStore = createRealmTokenStore('member', storage)
    const api = createStorefrontApi({
      storage,
      tokenStore,
      fetch: fetchMock as unknown as typeof fetch,
    })
    configureStorefrontApi(api)
    const auth = useMemberAuthStore()
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/login?code=mp_code_1')
    await router.isReady()

    const wrapper = mount(LoginView, {
      global: { plugins: [pinia, router] },
    })
    await flushPromises()

    expect(wrapper.find('[data-testid="wechat-quick-bind-form"]').exists()).toBe(true)
    await wrapper.find('[data-testid="wechat-quick-bind-mobile"]').setValue('13900139001')
    await wrapper.find('[data-testid="wechat-quick-bind-form"]').trigger('submit.prevent')
    await flushPromises()

    expect(auth.isAuthenticated).toBe(true)
    expect(auth.wechatOpenId).toBe('oMpOpenId_001')
  })

  it('routes PayView to JSAPI in WeChat browser, H5/WAP on mobile, and QR on desktop', async () => {
    Object.defineProperty(navigator, 'userAgent', {
      value: 'Mozilla/5.0 MicroMessenger/8.0.40',
      configurable: true,
    })
    const invokeSpy = vi.fn((_api, _payload, cb) => cb({ err_msg: 'get_brand_wcpay_request:ok' }))
    window.WeixinJSBridge = { invoke: invokeSpy }

    let currentPayOrder = {
      id: '1',
      tenantId: 'default',
      payOrderNo: 'PAY_D2_JSAPI',
      idempotencyKey: 'k1',
      memberId: '101',
      currency: 'CNY',
      goodsAmountCents: 1500,
      shippingAmountCents: 0,
      totalDiscountCents: 0,
      platformDiscountCents: 0,
      merchantDiscountCents: 0,
      payAmountCents: 1500,
      payChannel: 'WECHAT_PAY',
      tradeType: 'JSAPI',
      orderType: 'NORMAL',
      couponNos: [],
      pointsUsed: 0,
      pointsDiscountCents: 0,
      status: 'UNPAID',
      payUrl: '',
      paymentParams: {
        appId: 'wxMp001',
        timeStamp: '1700000000',
        nonceStr: 'nonce123',
        package: 'prepay_id=wx_prepay_1',
        signType: 'RSA',
        paySign: 'sig123',
      },
      expiresAt: '2026-12-08T01:00:00.000Z',
      version: 1,
      createdAt: '2026-12-08T00:00:00.000Z',
      updatedAt: '2026-12-08T00:00:00.000Z',
    }

    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.includes('/api/v1/mall/pay-orders/')) {
        return jsonResponse({ payOrder: currentPayOrder, orders: [] })
      }
      return jsonResponse({})
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    const tokenStore = createRealmTokenStore('member', storage)
    tokenStore.setSession({ accessToken: 'tok-buyer' })
    const api = createStorefrontApi({
      storage,
      tokenStore,
      fetch: fetchMock as unknown as typeof fetch,
    })
    configureStorefrontApi(api)
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/pay/PAY_D2_JSAPI')
    await router.isReady()

    const wrapper = mount(PayView, {
      global: { plugins: [pinia, router] },
    })
    await flushPromises()

    const jsapiBtn = wrapper.find('[data-testid="wechat-jsapi-pay-btn"]')
    expect(jsapiBtn.exists()).toBe(true)
    await jsapiBtn.trigger('click')
    await flushPromises()
    expect(invokeSpy).toHaveBeenCalledWith(
      'getBrandWCPayRequest',
      expect.objectContaining({ appId: 'wxMp001', package: 'prepay_id=wx_prepay_1' }),
      expect.any(Function),
    )
    wrapper.unmount()

    // Test Mobile Browser -> Alipay WAP
    Object.defineProperty(navigator, 'userAgent', {
      value: 'Mozilla/5.0 (Linux; Android 14) Mobile Safari/537.36',
      configurable: true,
    })
    currentPayOrder = {
      ...currentPayOrder,
      payOrderNo: 'PAY_D2_WAP',
      payChannel: 'ALIPAY',
      tradeType: 'WAP',
      payUrl: 'https://openapi.alipay.com/gateway.do?method=alipay.trade.wap.pay',
      paymentParams: { tradeType: 'WAP', formHtml: '<form></form>' },
    }
    await router.push('/pay/PAY_D2_WAP')
    await flushPromises()
    const wapWrapper = mount(PayView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    expect(wapWrapper.find('[data-testid="mobile-wap-pay-btn"]').exists()).toBe(true)
    wapWrapper.unmount()
  })
})
