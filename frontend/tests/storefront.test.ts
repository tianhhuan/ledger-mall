import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createRealmTokenStore, type StorageLike } from '@ledgermall/api'
import { createStorefrontApi, type CartItemView } from '@storefront/api/storefrontClient'
import { createStorefrontRouter, createTestRouterHistory } from '@storefront/router'
import { configureStorefrontApi, useMemberAuthStore } from '@storefront/stores/auth'
import { groupCartItemsByMerchant, summarizeCartItems } from '@storefront/utils/cart'
import StorefrontShell from '@storefront/layout/StorefrontShell.vue'
import CartView from '@storefront/views/cart/CartView.vue'
import PayView from '@storefront/views/pay/PayView.vue'
import LoyaltyView from '@storefront/views/loyalty/LoyaltyView.vue'
import CouponsView from '@storefront/views/coupons/CouponsView.vue'
import OrderDetailView from '@storefront/views/orders/OrderDetailView.vue'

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

const sampleMember = {
  id: '1001',
  tenantId: 'default',
  memberNo: 'MEM-1001',
  mobile: '13800138000',
  nickname: '极简测试买家',
  avatarUrl: null,
  status: 'ACTIVE' as const,
  registerChannel: 'H5' as const,
  ledgerAccountNo: 'ACCT-1001',
  tokenVersion: 1,
  lastLoginAt: null,
  version: 1,
  createdAt: '2026-01-01T00:00:00.000Z',
  updatedAt: '2026-01-01T00:00:00.000Z',
}

afterEach(() => {
  vi.unstubAllEnvs()
})

describe('Storefront paths, realm isolation, cart grouping, mock pay gate, loyalty & order detail', () => {
  it('enables /loyalty in B2C mode and blocks /loyalty to /feature-unavailable in B2B2C with zero /b2c/* calls', async () => {
    // 1) B2B2C path probe (401 on /api/v1/mall/admin/merchants)
    const b2b2cCalls: string[] = []
    const b2b2cFetch = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      b2b2cCalls.push(url)
      if (url.endsWith('/api/v1/mall/admin/merchants')) {
        return jsonResponse({ status: 401, errorCode: 'UNAUTHORIZED', message: 'Admin auth required' }, 401)
      }
      if (url.endsWith('/api/v1/mall/categories')) {
        return jsonResponse({ items: [] })
      }
      if (url.includes('/api/v1/mall/spus')) {
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 12 })
      }
      return jsonResponse({}, 404)
    })

    const piniaB2b2c = createPinia()
    setActivePinia(piniaB2b2c)
    const storageB2b2c = createMemoryStorage()
    configureStorefrontApi(createStorefrontApi({ storage: storageB2b2c, fetch: b2b2cFetch }))
    const routerB2b2c = createStorefrontRouter(piniaB2b2c, { history: createTestRouterHistory() })

    await routerB2b2c.push('/loyalty')
    await routerB2b2c.isReady()
    expect(routerB2b2c.currentRoute.value.name).toBe('feature-unavailable')

    const shellB2b2c = mount(StorefrontShell, {
      global: { plugins: [piniaB2b2c, routerB2b2c] },
    })
    await flushPromises()
    expect(shellB2b2c.find('[data-testid="nav-loyalty"]').exists()).toBe(false)
    expect(b2b2cCalls.some((u) => u.includes('/api/v1/mall/b2c/'))).toBe(false)
    shellB2b2c.unmount()

    // 2) B2C path probe (404 on /api/v1/mall/admin/merchants)
    const b2cFetch = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/admin/merchants')) {
        return jsonResponse({ status: 404, message: 'Not Found' }, 404)
      }
      if (url.endsWith('/api/v1/mall/members/me')) {
        return jsonResponse(sampleMember)
      }
      if (url.endsWith('/api/v1/mall/cart')) {
        return jsonResponse({ memberId: '1001', items: [], selectedSubtotalCents: 0, selectedTotalQty: 0 })
      }
      if (url.endsWith('/api/v1/mall/categories')) {
        return jsonResponse({ items: [] })
      }
      if (url.includes('/api/v1/mall/spus')) {
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 12 })
      }
      return jsonResponse({}, 404)
    })

    const piniaB2c = createPinia()
    setActivePinia(piniaB2c)
    const storageB2c = createMemoryStorage()
    createRealmTokenStore('member', storageB2c).setSession({ accessToken: 'mem-token' })
    configureStorefrontApi(createStorefrontApi({ storage: storageB2c, fetch: b2cFetch }))
    const routerB2c = createStorefrontRouter(piniaB2c, { history: createTestRouterHistory() })

    await routerB2c.push('/loyalty')
    await routerB2c.isReady()
    expect(routerB2c.currentRoute.value.name).toBe('loyalty')

    const shellB2c = mount(StorefrontShell, {
      global: { plugins: [piniaB2c, routerB2c] },
    })
    await flushPromises()
    expect(shellB2c.find('[data-testid="nav-loyalty"]').exists()).toBe(true)
    shellB2c.unmount()
  })

  it('evicts only lm_member_ storage on 401 and redirects to /login with redirect query while preserving admin and merchant tokens', async () => {
    const storage = createMemoryStorage()
    const adminStore = createRealmTokenStore('admin', storage)
    const merchantStore = createRealmTokenStore('merchant', storage)
    const memberStore = createRealmTokenStore('member', storage)

    adminStore.setSession({ accessToken: 'admin-keep-token' })
    merchantStore.setSession({ accessToken: 'merchant-keep-token' })
    memberStore.setSession({ accessToken: 'member-expired-token' })

    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/admin/merchants')) {
        return jsonResponse({}, 404)
      }
      if (url.endsWith('/api/v1/mall/members/me')) {
        return jsonResponse({ status: 401, errorCode: 'UNAUTHORIZED', message: 'Expired' }, 401)
      }
      return jsonResponse({}, 404)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    configureStorefrontApi(
      createStorefrontApi({
        storage,
        fetch: fetchMock,
        onUnauthorized: () => {
          useMemberAuthStore(pinia).handleUnauthorized()
        },
      }),
    )
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })

    await router.push('/orders')
    await router.isReady()
    await flushPromises()

    expect(router.currentRoute.value.name).toBe('login')
    expect(router.currentRoute.value.query.redirect).toBe('/orders')
    expect(router.currentRoute.value.query.kicked).toBe('1')

    expect(memberStore.getAccessToken()).toBeNull()
    expect(adminStore.getAccessToken()).toBe('admin-keep-token')
    expect(merchantStore.getAccessToken()).toBe('merchant-keep-token')
  })

  it('groups cart items by merchant (B2B2C multi-merchant vs B2C self-operated) and computes integer cents totals', async () => {
    const items: CartItemView[] = [
      {
        id: '1',
        skuId: '101',
        spuId: '11',
        merchantId: '2001',
        spuTitle: '商户 A 商品',
        skuName: '标准版',
        spec: { color: '银色' },
        unitPriceCents: 1999,
        quantity: 2,
        selected: true,
        availableQty: 10,
        available: true,
        version: 1,
        createdAt: '2026-01-01T00:00:00.000Z',
        updatedAt: '2026-01-01T00:00:00.000Z',
      },
      {
        id: '2',
        skuId: '102',
        spuId: '12',
        merchantId: '2002',
        spuTitle: '商户 B 商品',
        skuName: 'Pro 版',
        spec: { color: '深空黑' },
        unitPriceCents: 5005,
        quantity: 1,
        selected: true,
        availableQty: 5,
        available: true,
        version: 1,
        createdAt: '2026-01-01T00:00:00.000Z',
        updatedAt: '2026-01-01T00:00:00.000Z',
      },
      {
        id: '3',
        skuId: '103',
        spuId: '13',
        merchantId: '2002',
        spuTitle: '未勾选商品',
        skuName: '基础款',
        spec: {},
        unitPriceCents: 3000,
        quantity: 3,
        selected: false,
        availableQty: 8,
        available: true,
        version: 1,
        createdAt: '2026-01-01T00:00:00.000Z',
        updatedAt: '2026-01-01T00:00:00.000Z',
      },
    ]

    const b2b2cGroups = groupCartItemsByMerchant(items, 'b2b2c')
    expect(b2b2cGroups).toHaveLength(2)
    expect(b2b2cGroups[0]!.merchantLabel).toBe('商户 #2001')
    expect(b2b2cGroups[0]!.selectedSubtotalCents).toBe(3998)
    expect(b2b2cGroups[1]!.merchantLabel).toBe('商户 #2002')
    expect(b2b2cGroups[1]!.selectedSubtotalCents).toBe(5005)

    const summary = summarizeCartItems(items)
    expect(summary.selectedCount).toBe(3)
    expect(summary.selectedSubtotalCents).toBe(9003)
    expect(summary.distinctMerchantCount).toBe(2)

    const b2cGroups = groupCartItemsByMerchant(
      [{ ...items[0]!, merchantId: '1' }],
      'b2c',
    )
    expect(b2cGroups).toHaveLength(1)
    expect(b2cGroups[0]!.merchantLabel).toBe('平台自营')

    // Verify CartView component rendering in B2B2C mode
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'mem-token' })
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/admin/merchants')) return jsonResponse({}, 401)
      if (url.endsWith('/api/v1/mall/members/me')) return jsonResponse(sampleMember)
      if (url.endsWith('/api/v1/mall/cart')) {
        return jsonResponse({
          memberId: '1001',
          items,
          selectedSubtotalCents: 9003,
          selectedTotalQty: 3,
        })
      }
      return jsonResponse({}, 404)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    configureStorefrontApi(createStorefrontApi({ storage, fetch: fetchMock }))
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/cart')
    await router.isReady()

    const wrapper = mount(CartView, { global: { plugins: [pinia, router] } })
    await flushPromises()

    expect(wrapper.findAll('[data-testid="cart-merchant-group"]')).toHaveLength(2)
    expect(wrapper.get('[data-testid="cart-selected-total"]').text()).toBe('¥90.03')
    expect(wrapper.find('[data-testid="cart-split-hint"]').exists()).toBe(true)
    wrapper.unmount()
  })

  it('never renders Mock Payment debug section when VITE_ENABLE_MOCK_PAY is disabled', async () => {
    vi.stubEnv('VITE_ENABLE_MOCK_PAY', 'false')

    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'mem-token' })
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/admin/merchants')) return jsonResponse({}, 404)
      if (url.endsWith('/api/v1/mall/members/me')) return jsonResponse(sampleMember)
      if (url.includes('/api/v1/mall/orders?')) {
        return jsonResponse({
          items: [
            {
              id: '501',
              tenantId: 'default',
              orderNo: 'ORD-501',
              payOrderId: '601',
              payOrderNo: 'PAY-601',
              memberId: '1001',
              merchantId: '1',
              goodsAmountCents: 20000,
              shippingAmountCents: 0,
              totalDiscountCents: 0,
              platformDiscountCents: 0,
              merchantDiscountCents: 0,
              payableAmountCents: 20000,
              refundedAmountCents: 0,
              shippingRefundedCents: 0,
              settledPlatformPromoCents: 0,
              settledCommissionCents: 0,
              refundedPlatformPromoCents: 0,
              refundedCommissionCents: 0,
              status: 'PENDING_PAYMENT',
              receiverName: '张买家',
              receiverMobile: '13800138000',
              receiverAddress: '杭州市西湖区',
              version: 1,
              createdAt: '2026-01-01T00:00:00.000Z',
              updatedAt: '2026-01-01T00:00:00.000Z',
            },
          ],
          total: 1,
          page: 1,
          pageSize: 50,
        })
      }
      return jsonResponse({}, 404)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    configureStorefrontApi(createStorefrontApi({ storage, fetch: fetchMock }))
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/pay/PAY-601')
    await router.isReady()

    const wrapper = mount(PayView, { global: { plugins: [pinia, router] } })
    await flushPromises()

    expect(wrapper.get('[data-testid="pay-total-amount"]').text()).toBe('¥200.00')
    expect(wrapper.find('[data-testid="mock-pay-panel"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="mock-pay-callback-btn"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('handles B2C points redemption 409 MALL_B2C_INSUFFICIENT_POINTS and idempotentReplay notices', async () => {
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'mem-token' })

    let redeemAttempt = 0
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/b2c/loyalty/me')) {
        return jsonResponse({
          account: {
            memberId: '1001',
            tierCode: 'SILVER',
            growthValue: 20000,
            pointsBalance: 150,
            lifetimePointsEarned: 200,
            lifetimePointsSpent: 50,
            version: 2,
            createdAt: '2026-01-01T00:00:00.000Z',
            updatedAt: '2026-01-01T00:00:00.000Z',
          },
          currentTier: {
            id: '2',
            tierCode: 'SILVER',
            tierName: '白银会员',
            minGrowthValue: 10000,
            pointsRateBps: 12000,
            sortOrder: 2,
            status: 'ACTIVE',
            createdAt: '2026-01-01T00:00:00.000Z',
            updatedAt: '2026-01-01T00:00:00.000Z',
          },
          nextTier: {
            id: '3',
            tierCode: 'GOLD',
            tierName: '黄金会员',
            minGrowthValue: 50000,
            pointsRateBps: 15000,
            sortOrder: 3,
            status: 'ACTIVE',
            createdAt: '2026-01-01T00:00:00.000Z',
            updatedAt: '2026-01-01T00:00:00.000Z',
          },
        })
      }
      if (url.includes('/api/v1/mall/b2c/loyalty/points/ledger')) {
        return jsonResponse({
          items: [
            {
              id: '91',
              memberId: '1001',
              changeType: 'ORDER_EARN',
              deltaPoints: 200,
              balanceAfter: 200,
              growthDelta: 20000,
              refType: 'ORDER',
              refId: '501',
              idempotencyKey: 'ORDER_EARN:501',
              remark: 'Order completed ORD-501',
              createdAt: '2026-01-01T00:00:00.000Z',
            },
          ],
          total: 1,
          page: 1,
          pageSize: 10,
        })
      }
      if (url.endsWith('/api/v1/mall/b2c/loyalty/points/redeem-coupon')) {
        redeemAttempt += 1
        if (redeemAttempt === 1) {
          return jsonResponse(
            {
              status: 409,
              errorCode: 'MALL_B2C_INSUFFICIENT_POINTS',
              message: 'Points balance 150 is less than required 999',
            },
            409,
          )
        }
        return jsonResponse({
          account: {
            memberId: '1001',
            tierCode: 'SILVER',
            growthValue: 20000,
            pointsBalance: 100,
            lifetimePointsEarned: 200,
            lifetimePointsSpent: 100,
            version: 3,
            createdAt: '2026-01-01T00:00:00.000Z',
            updatedAt: '2026-01-01T00:00:00.000Z',
          },
          ledgerEntry: {
            id: '92',
            memberId: '1001',
            changeType: 'COUPON_REDEEM',
            deltaPoints: -50,
            balanceAfter: 100,
            growthDelta: 0,
            refType: 'COUPON',
            refId: 'CPN-1001',
            idempotencyKey: 'COUPON_REDEEM:1001:rdm_1',
            remark: 'Redeem coupon template 1',
            createdAt: '2026-01-01T00:05:00.000Z',
          },
          coupon: {
            id: '701',
            couponNo: 'CPN-1001',
            templateId: '1',
            memberId: '1001',
            merchantId: '1',
            templateName: '自营满100减20',
            discountType: 'FIXED_AMOUNT',
            thresholdCents: 10000,
            discountValue: 2000,
            status: 'AVAILABLE',
            validFrom: '2026-01-01T00:00:00.000Z',
            validTo: '2026-12-31T23:59:59.000Z',
          },
          idempotentReplay: true,
        })
      }
      return jsonResponse({}, 404)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    configureStorefrontApi(createStorefrontApi({ storage, fetch: fetchMock }))

    const wrapper = mount(LoyaltyView, { global: { plugins: [pinia] } })
    await flushPromises()

    expect(wrapper.get('[data-testid="loyalty-tier-badge"]').text()).toBe('SILVER')
    expect(wrapper.get('[data-testid="loyalty-points-balance"]').text()).toBe('150')
    expect(wrapper.find('[data-testid="ledger-row-ORDER_EARN"]').exists()).toBe(true)

    // Attempt 1 -> 409 MALL_B2C_INSUFFICIENT_POINTS
    await wrapper.get('[data-testid="redeem-template-id"]').setValue('1')
    await wrapper.get('[data-testid="redeem-points-cost"]').setValue('999')
    await wrapper.get('[data-testid="redeem-submit-btn"]').trigger('click')
    await flushPromises()

    expect(wrapper.get('[data-testid="redeem-error"]').text()).toContain('MALL_B2C_INSUFFICIENT_POINTS')

    // Attempt 2 -> idempotentReplay: true
    await wrapper.get('[data-testid="redeem-points-cost"]').setValue('50')
    await wrapper.get('[data-testid="redeem-submit-btn"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-testid="redeem-replay-notice"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="redeem-success-card"]').text()).toContain('CPN-1001')
    wrapper.unmount()
  })

  it('renders multi-parcel shipments and after-sale status badges in OrderDetailView', async () => {
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'mem-token' })

    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/admin/merchants')) return jsonResponse({}, 401)
      if (url.endsWith('/api/v1/mall/members/me')) return jsonResponse(sampleMember)
      if (url.endsWith('/api/v1/mall/orders/ORD-801')) {
        return jsonResponse({
          order: {
            id: '801',
            tenantId: 'default',
            orderNo: 'ORD-801',
            payOrderId: '901',
            payOrderNo: 'PAY-901',
            memberId: '1001',
            merchantId: '2001',
            goodsAmountCents: 20000,
            shippingAmountCents: 1000,
            totalDiscountCents: 500,
            platformDiscountCents: 500,
            merchantDiscountCents: 0,
            payableAmountCents: 20500,
            refundedAmountCents: 0,
            shippingRefundedCents: 0,
            settledPlatformPromoCents: 0,
            settledCommissionCents: 0,
            refundedPlatformPromoCents: 0,
            refundedCommissionCents: 0,
            status: 'SHIPPED',
            receiverName: '张买家',
            receiverMobile: '13800138000',
            receiverAddress: '浙江省杭州市西湖区文三路 99 号',
            version: 2,
            createdAt: '2026-01-01T00:00:00.000Z',
            updatedAt: '2026-01-01T02:00:00.000Z',
          },
          items: [
            {
              id: '8101',
              orderId: '801',
              orderNo: 'ORD-801',
              payOrderNo: 'PAY-901',
              merchantId: '2001',
              spuId: '11',
              skuId: '101',
              spuTitle: '智能降噪耳机',
              skuName: '极夜黑',
              specSnapshot: { color: '极夜黑' },
              itemType: 'PHYSICAL',
              warehouseCode: 'WH-HZ',
              unitPriceCents: 10000,
              quantity: 2,
              lineSubtotalCents: 20000,
              totalDiscountCents: 500,
              platformDiscountCents: 500,
              merchantDiscountCents: 0,
              payableAmountCents: 19500,
              shippedQty: 2,
              refundedQty: 0,
              refundedAmountCents: 0,
              refundedPlatformDiscountCents: 0,
              refundedMerchantDiscountCents: 0,
              createdAt: '2026-01-01T00:00:00.000Z',
            },
          ],
          promoAllocations: [],
        })
      }
      if (url.endsWith('/api/v1/mall/orders/ORD-801/shipments')) {
        return jsonResponse({
          items: [
            {
              shipment: {
                id: '301',
                tenantId: 'default',
                shipmentNo: 'SHP-301',
                orderId: '801',
                orderNo: 'ORD-801',
                merchantId: '2001',
                carrierCode: 'SF',
                carrierName: '顺丰速运',
                trackingNo: 'SF100001',
                status: 'SHIPPED',
                shippedAt: '2026-01-01T01:00:00.000Z',
                createdAt: '2026-01-01T01:00:00.000Z',
              },
              items: [
                {
                  id: '3001',
                  shipmentId: '301',
                  shipmentNo: 'SHP-301',
                  orderId: '801',
                  orderItemId: '8101',
                  skuId: '101',
                  quantity: 1,
                  createdAt: '2026-01-01T01:00:00.000Z',
                },
              ],
            },
            {
              shipment: {
                id: '302',
                tenantId: 'default',
                shipmentNo: 'SHP-302',
                orderId: '801',
                orderNo: 'ORD-801',
                merchantId: '2001',
                carrierCode: 'YTO',
                carrierName: '圆通速递',
                trackingNo: 'YTO200002',
                status: 'SHIPPED',
                shippedAt: '2026-01-01T02:00:00.000Z',
                createdAt: '2026-01-01T02:00:00.000Z',
              },
              items: [
                {
                  id: '3002',
                  shipmentId: '302',
                  shipmentNo: 'SHP-302',
                  orderId: '801',
                  orderItemId: '8101',
                  skuId: '101',
                  quantity: 1,
                  createdAt: '2026-01-01T02:00:00.000Z',
                },
              ],
            },
          ],
        })
      }
      if (url.includes('/api/v1/mall/after-sales')) {
        return jsonResponse({
          items: [
            {
              id: '401',
              tenantId: 'default',
              afterSaleNo: 'AS-401',
              idempotencyKey: 'as_401',
              orderId: '801',
              orderNo: 'ORD-801',
              payOrderNo: 'PAY-901',
              memberId: '1001',
              merchantId: '2001',
              afterSaleType: 'REFUND_ONLY',
              status: 'MERCHANT_REVIEWING',
              reasonCode: 'QUALITY_ISSUE',
              orderSettledSnapshot: false,
              refundGoodsCents: 9750,
              refundShippingCents: 0,
              refundBuyerCents: 9750,
              refundPlatformPromoCents: 250,
              refundMerchantPromoCents: 0,
              refundCommissionCents: 0,
              restockOnRefund: true,
              version: 1,
              createdAt: '2026-01-01T03:00:00.000Z',
              updatedAt: '2026-01-01T03:00:00.000Z',
            },
          ],
          total: 1,
          page: 1,
          pageSize: 50,
        })
      }
      return jsonResponse({}, 404)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    configureStorefrontApi(createStorefrontApi({ storage, fetch: fetchMock }))
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })

    await router.push('/orders/ORD-801')
    await router.isReady()

    const wrapper = mount(OrderDetailView, { global: { plugins: [pinia, router] } })
    await flushPromises()

    expect(wrapper.find('[data-testid="shipment-card-SF100001"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="shipment-card-YTO200002"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="confirm-receipt-btn"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="after-sale-status-AS-401"]').text()).toContain('待商户审核')
    expect(wrapper.get('[data-testid="inspect-after-sale-AS-401"]').exists()).toBe(true)
    wrapper.unmount()
  })

  it('lists public claimable coupons on CouponsView and displays order after-sale detail logs', async () => {
    const storage = createMemoryStorage()
    const tokenStore = createRealmTokenStore('member', storage)
    tokenStore.setSession({ accessToken: 'member-jwt' })

    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const url = typeof input === 'string' ? input : (input as Request).url
      if (url.endsWith('/api/v1/system/modules')) {
        return jsonResponse({ items: [{ code: 'mall', enabled: true, source: 'config' }] })
      }
      if (url.endsWith('/api/v1/mall/members/me')) return jsonResponse(sampleMember)
      if (url.includes('/api/v1/mall/cart')) {
        return jsonResponse({ memberId: '1001', items: [], selectedSubtotalCents: 0, selectedTotalQty: 0 })
      }
      if (url.includes('/api/v1/mall/coupons/templates')) {
        return jsonResponse({
          items: [
            {
              id: '501',
              tenantId: 'default',
              merchantId: '0',
              templateCode: 'PUB_CPN_1',
              name: '公开测试满减券',
              discountType: 'FIXED_AMOUNT',
              fundingParty: 'PLATFORM',
              platformShareBps: 10000,
              thresholdCents: 5000,
              discountValue: 500,
              maxDiscountCents: 0,
              totalQuota: 50,
              issuedQty: 5,
              perMemberLimit: 1,
              validFrom: '2026-01-01T00:00:00Z',
              validTo: '2026-12-31T23:59:59Z',
              status: 'ACTIVE',
              version: 1,
              createdAt: '2026-01-01T00:00:00Z',
              updatedAt: '2026-01-01T00:00:00Z',
            },
          ],
          total: 1,
          page: 1,
          pageSize: 20,
        })
      }
      if (url.endsWith('/api/v1/mall/coupons/501/claim')) {
        return jsonResponse({
          id: '9001',
          tenantId: 'default',
          couponNo: 'CPN-PUB-9001',
          templateId: '501',
          templateName: '公开测试满减券',
          memberId: '1001',
          merchantId: '0',
          discountType: 'FIXED_AMOUNT',
          fundingParty: 'PLATFORM',
          platformShareBps: 10000,
          thresholdCents: 5000,
          discountValue: 500,
          maxDiscountCents: 0,
          status: 'AVAILABLE',
          validFrom: '2026-01-01T00:00:00Z',
          validTo: '2026-12-31T23:59:59Z',
          version: 1,
          createdAt: '2026-01-01T00:00:00Z',
        })
      }
      if (url.includes('/api/v1/mall/coupons/mine')) {
        return jsonResponse({ items: [] })
      }
      if (url.endsWith('/api/v1/mall/after-sales/AS-401')) {
        return jsonResponse({
          afterSale: {
            id: '401',
            tenantId: 'default',
            afterSaleNo: 'AS-401',
            idempotencyKey: 'as_401',
            orderId: '801',
            orderNo: 'ORD-801',
            payOrderNo: 'PAY-901',
            memberId: '1001',
            merchantId: '2001',
            afterSaleType: 'REFUND_ONLY',
            status: 'MERCHANT_REVIEWING',
            reasonCode: 'QUALITY_ISSUE',
            orderSettledSnapshot: false,
            refundGoodsCents: 9750,
            refundShippingCents: 0,
            refundBuyerCents: 9750,
            refundPlatformPromoCents: 250,
            refundMerchantPromoCents: 0,
            refundCommissionCents: 0,
            restockOnRefund: true,
            version: 1,
            createdAt: '2026-01-01T03:00:00.000Z',
            updatedAt: '2026-01-01T03:00:00.000Z',
          },
          items: [
            {
              id: '4011',
              afterSaleId: '401',
              afterSaleNo: 'AS-401',
              orderId: '801',
              orderItemId: '991',
              skuId: '101',
              quantity: 1,
              refundBuyerCents: 9750,
              refundPlatformPromoCents: 250,
              refundMerchantPromoCents: 0,
              createdAt: '2026-01-01T03:00:00.000Z',
            },
          ],
          logs: [
            {
              id: '11',
              afterSaleId: '401',
              action: 'BUYER_APPLY',
              toStatus: 'MERCHANT_REVIEWING',
              actorType: 'BUYER',
              actorId: '1001',
              remark: '买错颜色',
              createdAt: '2026-01-01T03:00:00.000Z',
            },
          ],
        })
      }
      if (url.endsWith('/api/v1/mall/orders/ORD-801')) {
        return jsonResponse({
          order: {
            id: '801',
            tenantId: 'default',
            orderNo: 'ORD-801',
            payOrderId: '901',
            payOrderNo: 'PAY-901',
            memberId: '1001',
            merchantId: '2001',
            goodsAmountCents: 10000,
            shippingAmountCents: 0,
            totalDiscountCents: 0,
            platformDiscountCents: 0,
            merchantDiscountCents: 0,
            payableAmountCents: 10000,
            refundedAmountCents: 0,
            shippingRefundedCents: 0,
            settledPlatformPromoCents: 0,
            settledCommissionCents: 0,
            refundedPlatformPromoCents: 0,
            refundedCommissionCents: 0,
            status: 'SHIPPED',
            receiverName: '张三',
            receiverMobile: '13800000000',
            receiverAddress: '上海市',
            version: 1,
            createdAt: '2026-01-01T00:00:00Z',
            updatedAt: '2026-01-01T00:00:00Z',
          },
          items: [],
          promoAllocations: [],
        })
      }
      if (url.endsWith('/api/v1/mall/orders/ORD-801/shipments')) return jsonResponse({ items: [] })
      if (url.includes('/api/v1/mall/after-sales')) {
        return jsonResponse({
          items: [
            {
              id: '401',
              tenantId: 'default',
              afterSaleNo: 'AS-401',
              idempotencyKey: 'as_401',
              orderId: '801',
              orderNo: 'ORD-801',
              payOrderNo: 'PAY-901',
              memberId: '1001',
              merchantId: '2001',
              afterSaleType: 'REFUND_ONLY',
              status: 'MERCHANT_REVIEWING',
              reasonCode: 'QUALITY_ISSUE',
              orderSettledSnapshot: false,
              refundGoodsCents: 9750,
              refundShippingCents: 0,
              refundBuyerCents: 9750,
              refundPlatformPromoCents: 250,
              refundMerchantPromoCents: 0,
              refundCommissionCents: 0,
              restockOnRefund: true,
              version: 1,
              createdAt: '2026-01-01T03:00:00.000Z',
              updatedAt: '2026-01-01T03:00:00.000Z',
            },
          ],
          total: 1,
          page: 1,
          pageSize: 50,
        })
      }
      return jsonResponse({}, 404)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    configureStorefrontApi(createStorefrontApi({ storage, fetch: fetchMock }))
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })

    await router.push('/coupons')
    await router.isReady()
    const cpnW = mount(CouponsView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    expect(cpnW.find('[data-testid="claimable-template-card-501"]').exists()).toBe(true)
    await cpnW.find('[data-testid="claim-template-btn-501"]').trigger('click')
    await flushPromises()
    expect(cpnW.find('[data-testid="recently-claimed-card"]').exists()).toBe(true)
    cpnW.unmount()

    await router.push('/orders/ORD-801')
    await router.isReady()
    const odW = mount(OrderDetailView, {
      global: { plugins: [pinia, router], stubs: { DialogPortal: { template: '<div><slot /></div>' } } },
    })
    await flushPromises()
    await odW.find('[data-testid="inspect-after-sale-AS-401"]').trigger('click')
    await flushPromises()
    expect(odW.find('[data-testid="storefront-as-log-11"]').text()).toContain('买错颜色')
    odW.unmount()
  })
})
