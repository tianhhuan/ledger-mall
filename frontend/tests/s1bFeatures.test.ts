import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createRealmTokenStore, type StorageLike } from '@ledgermall/api'
import {
  SkuSpecMatrix,
  computeReachabilityMatrix,
  extractSpecDimensions,
  findExactReachableSku,
  type SkuMatrixItem,
} from '@ledgermall/ui'
import { createStorefrontApi } from '@storefront/api/storefrontClient'
import { createStorefrontRouter, createTestRouterHistory } from '@storefront/router'
import { configureStorefrontApi } from '@storefront/stores/auth'
import HomeView from '@storefront/views/catalog/HomeView.vue'
import ProductDetailView from '@storefront/views/catalog/ProductDetailView.vue'
import ShopView from '@storefront/views/shop/ShopView.vue'
import AddressesView from '@storefront/views/addresses/AddressesView.vue'
import CheckoutView from '@storefront/views/checkout/CheckoutView.vue'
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

function reqMethod(input: RequestInfo | URL, init?: RequestInit): string {
  if (init?.method) return init.method.toUpperCase()
  if (typeof input !== 'string' && !(input instanceof URL)) {
    return input.method.toUpperCase()
  }
  return 'GET'
}

async function reqJsonBody(input: RequestInfo | URL, init?: RequestInit): Promise<Record<string, unknown>> {
  if (init?.body) {
    return JSON.parse(String(init.body)) as Record<string, unknown>
  }
  if (typeof input !== 'string' && !(input instanceof URL) && input.body) {
    const txt = await input.clone().text()
    return txt ? (JSON.parse(txt) as Record<string, unknown>) : {}
  }
  return {}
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
  mobile: '13900135678',
  nickname: 'S1B测试买家',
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

describe('S1-B multi-spec SKU reachability matrix & storefront integration', () => {
  const matrixSkus: SkuMatrixItem[] = [
    {
      id: 'sku-blk-m',
      skuName: '黑色 M',
      status: 'ACTIVE',
      availableQty: 5,
      spec: { 颜色: '黑色', 尺码: 'M' },
    },
    {
      id: 'sku-blk-l',
      skuName: '黑色 L',
      status: 'ACTIVE',
      availableQty: 0, // Out of stock -> unreachable!
      spec: { 颜色: '黑色', 尺码: 'L' },
    },
    {
      id: 'sku-wht-l',
      skuName: '白色 L',
      status: 'ACTIVE',
      availableQty: 4,
      spec: { 颜色: '白色', 尺码: 'L' },
    },
    {
      id: 'sku-wht-m',
      skuName: '白色 M',
      status: 'INACTIVE',
      availableQty: 9,
      spec: { 颜色: '白色', 尺码: 'M' },
    },
  ]

  it('computes cross-dimension reachability matrix & disables invalid options in SkuSpecMatrix', async () => {
    const dims = extractSpecDimensions(matrixSkus)
    expect(dims).toEqual([
      { key: '颜色', values: ['黑色', '白色'] },
      { key: '尺码', values: ['M', 'L'] },
    ])

    const matrixWithBlack = computeReachabilityMatrix(matrixSkus, { 颜色: '黑色' }, dims)
    expect(matrixWithBlack['尺码']).toEqual({ M: true, L: false })

    const matrixWithWhite = computeReachabilityMatrix(matrixSkus, { 颜色: '白色' }, dims)
    expect(matrixWithWhite['尺码']).toEqual({ M: false, L: true })

    expect(findExactReachableSku(matrixSkus, { 颜色: '黑色', 尺码: 'M' }, dims)?.id).toBe('sku-blk-m')
    expect(findExactReachableSku(matrixSkus, { 颜色: '黑色', 尺码: 'L' }, dims)).toBeNull()

    const wrapper = mount(SkuSpecMatrix, {
      props: {
        skus: matrixSkus,
        modelValue: 'sku-blk-m',
      },
    })

    // Initial selection is black + M -> 尺码:L must be disabled, 尺码:M enabled
    expect(wrapper.get('[data-testid="spec-option-尺码-L"]').attributes('disabled')).toBeDefined()
    expect(wrapper.get('[data-testid="spec-option-尺码-L"]').attributes('aria-disabled')).toBe('true')
    expect(wrapper.get('[data-testid="spec-option-尺码-M"]').attributes('disabled')).toBeUndefined()

    // Deselect 颜色=黑色 by clicking it again -> 尺码:M stays selected, so 颜色=白色 becomes disabled!
    await wrapper.get('[data-testid="spec-option-颜色-黑色"]').trigger('click')
    expect(wrapper.emitted('update:modelValue')?.at(-1)).toEqual([''])
    expect(wrapper.get('[data-testid="spec-incomplete-hint"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="spec-option-颜色-白色"]').attributes('disabled')).toBeDefined()

    // Deselect 尺码=M -> both 颜色=白色 and 尺码=L become reachable again
    await wrapper.get('[data-testid="spec-option-尺码-M"]').trigger('click')
    expect(wrapper.get('[data-testid="spec-option-颜色-白色"]').attributes('disabled')).toBeUndefined()
    expect(wrapper.get('[data-testid="spec-option-尺码-L"]').attributes('disabled')).toBeUndefined()

    // Select 颜色=白色 -> 尺码=L becomes enabled and 尺码=M becomes disabled
    await wrapper.get('[data-testid="spec-option-颜色-白色"]').trigger('click')
    expect(wrapper.get('[data-testid="spec-option-尺码-M"]').attributes('disabled')).toBeDefined()
    expect(wrapper.get('[data-testid="spec-option-尺码-L"]').attributes('disabled')).toBeUndefined()
    await wrapper.get('[data-testid="spec-option-尺码-L"]').trigger('click')
    expect(wrapper.emitted('update:modelValue')?.at(-1)).toEqual(['sku-wht-l'])
    wrapper.unmount()
  })

  it('integrates SkuSpecMatrix, shop link, and favorite toggle on ProductDetailView', async () => {
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'mem-token' })
    let favState = false

    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = reqMethod(input, init)
      if (url.endsWith('/api/v1/mall/admin/merchants')) return jsonResponse({}, 401)
      if (url.endsWith('/api/v1/mall/members/me')) return jsonResponse(sampleMember)
      if (url.endsWith('/api/v1/mall/spus/101')) {
        return jsonResponse({
          spu: {
            id: '101',
            merchantId: '2001',
            categoryId: '10',
            spuCode: 'SPU-101',
            title: '多规格冲锋衣',
            subtitle: '三合一防风',
            mainImageUrl: null,
            itemType: 'PHYSICAL',
            saleStatus: 'ON_SALE',
            auditStatus: 'APPROVED',
            minPriceCents: 29900,
            maxPriceCents: 39900,
            version: 1,
            createdAt: '2026-01-01T00:00:00.000Z',
            updatedAt: '2026-01-01T00:00:00.000Z',
          },
          skus: [
            {
              id: 'sku-blk-m',
              spuId: '101',
              skuCode: 'SKU-BLK-M',
              skuName: '黑色 M',
              spec: { 颜色: '黑色', 尺码: 'M' },
              salePriceCents: 29900,
              marketPriceCents: 39900,
              availableQty: 5,
              status: 'ACTIVE',
            },
            {
              id: 'sku-blk-l',
              spuId: '101',
              skuCode: 'SKU-BLK-L',
              skuName: '黑色 L',
              spec: { 颜色: '黑色', 尺码: 'L' },
              salePriceCents: 32900,
              marketPriceCents: 39900,
              availableQty: 0,
              status: 'ACTIVE',
            },
            {
              id: 'sku-wht-l',
              spuId: '101',
              skuCode: 'SKU-WHT-L',
              skuName: '白色 L',
              spec: { 颜色: '白色', 尺码: 'L' },
              salePriceCents: 35900,
              marketPriceCents: 39900,
              availableQty: 8,
              status: 'ACTIVE',
            },
          ],
        })
      }
      if (url.endsWith('/api/v1/mall/favorites/101')) {
        if (method === 'PUT') favState = true
        if (method === 'DELETE') favState = false
        return jsonResponse({ spuId: '101', favorited: favState })
      }
      return jsonResponse({}, 404)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createStorefrontApi({ storage, fetch: fetchMock })
    configureStorefrontApi(api)
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/products/101')
    await router.isReady()

    const wrapper = mount(ProductDetailView, {
      global: { plugins: [pinia, router] },
    })
    await flushPromises()

    expect(wrapper.find('[data-testid="sku-spec-matrix"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="detail-shop-link"]').attributes('href')).toBe('/shops/2001')
    expect(wrapper.get('[data-testid="spec-option-尺码-L"]').attributes('disabled')).toBeDefined()
    expect(wrapper.get('[data-testid="toggle-favorite-btn"]').text()).toContain('收藏')

    await wrapper.get('[data-testid="toggle-favorite-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="toggle-favorite-btn"]').text()).toContain('已收藏')

    await wrapper.get('[data-testid="toggle-favorite-btn"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="toggle-favorite-btn"]').text()).toContain('收藏')
    wrapper.unmount()
  })

  it('supports HomeView sort parameter and ShopView merchant storefront loading', async () => {
    const storage = createMemoryStorage()
    const capturedSpuQueries: string[] = []
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/categories')) {
        return jsonResponse({ items: [] })
      }
      if (url.includes('/api/v1/mall/spus')) {
        capturedSpuQueries.push(url)
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 12 })
      }
      if (url.endsWith('/api/v1/mall/shops/2001')) {
        return jsonResponse({
          merchantId: '2001',
          merchantCode: 'M_ALPHA',
          merchantName: '严选旗舰店A',
          merchantType: 'THIRD_PARTY',
          status: 'ACTIVE',
          logoUrl: null,
          bannerUrl: null,
          shopDescription: '专注品质好物',
          onSaleSpuCount: 12,
          totalSoldQty: 350,
        })
      }
      return jsonResponse({}, 404)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    configureStorefrontApi(createStorefrontApi({ storage, fetch: fetchMock }))
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/')
    await router.isReady()

    const homeW = mount(HomeView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    await homeW.get('[data-testid="catalog-sort-select"]').setValue('PRICE_ASC')
    await flushPromises()
    expect(capturedSpuQueries.some((q) => q.includes('sort=PRICE_ASC'))).toBe(true)
    homeW.unmount()

    await router.push('/shops/2001')
    await router.isReady()
    const shopW = mount(ShopView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    expect(shopW.get('[data-testid="shop-merchant-name"]').text()).toBe('严选旗舰店A')
    expect(shopW.get('[data-testid="shop-onsale-count"]').text()).toBe('12')
    expect(shopW.get('[data-testid="shop-total-sold"]').text()).toBe('350')
    shopW.unmount()
  })

  it('supports AddressesView region cascading + CRUD and CheckoutView saved addressId submission', async () => {
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'mem-token' })

    const addressRows = [
      {
        id: '9001',
        memberId: '1001',
        receiverName: '默认收件人',
        receiverMobile: '13900135678',
        provinceId: '110000',
        provinceName: '北京市',
        cityId: '110100',
        cityName: '北京市',
        districtId: '110101',
        districtName: '东城区',
        detailAddress: '长安街 1 号',
        postalCode: null,
        addressLabel: '公司',
        isDefault: true,
        createdAt: '2026-01-01T00:00:00.000Z',
        updatedAt: '2026-01-01T00:00:00.000Z',
      },
    ]
    let placedBody: Record<string, unknown> | null = null

    const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = reqUrl(input)
      const method = reqMethod(input, init)
      if (url.endsWith('/api/v1/mall/admin/merchants')) return jsonResponse({}, 401)
      if (url.endsWith('/api/v1/mall/members/me')) return jsonResponse(sampleMember)
      if (url.endsWith('/api/v1/mall/regions/tree')) {
        return jsonResponse({
          totalNodes: 3,
          items: [
            {
              id: '110000',
              parentId: '0',
              level: 1,
              name: '北京市',
              children: [
                {
                  id: '110100',
                  parentId: '110000',
                  level: 2,
                  name: '北京市',
                  children: [
                    { id: '110101', parentId: '110100', level: 3, name: '东城区', children: [] },
                  ],
                },
              ],
            },
          ],
        })
      }
      if (url.endsWith('/api/v1/mall/addresses') && method === 'GET') {
        return jsonResponse({ items: addressRows, maxLimit: 20 })
      }
      if (url.endsWith('/api/v1/mall/addresses') && method === 'POST') {
        const parsed = await reqJsonBody(input, init)
        const created = {
          id: '9002',
          memberId: '1001',
          receiverName: String(parsed.receiverName ?? ''),
          receiverMobile: String(parsed.receiverMobile ?? ''),
          provinceId: String(parsed.provinceId ?? ''),
          provinceName: '北京市',
          cityId: String(parsed.cityId ?? ''),
          cityName: '北京市',
          districtId: String(parsed.districtId ?? ''),
          districtName: '东城区',
          detailAddress: String(parsed.detailAddress ?? ''),
          postalCode: (parsed.postalCode as string | null) ?? null,
          addressLabel: (parsed.addressLabel as string | null) ?? null,
          isDefault: Boolean(parsed.isDefault),
          createdAt: '2026-01-01T00:00:00.000Z',
          updatedAt: '2026-01-01T00:00:00.000Z',
        }
        addressRows.push(created)
        return jsonResponse(created, 201)
      }
      if (url.endsWith('/api/v1/mall/coupons/mine?status=AVAILABLE')) {
        return jsonResponse({ items: [] })
      }
      if (url.endsWith('/api/v1/mall/payment-channels')) {
        return jsonResponse({
          items: [{ channelCode: 'MOCK_GATEWAY', channelName: 'Mock', enabled: true, supportedTradeTypes: [] }],
        })
      }
      if (url.endsWith('/api/v1/mall/cart')) {
        return jsonResponse({
          memberId: '1001',
          items: [],
          selectedGoodsAmountCents: 10000,
          selectedCount: 1,
          updatedAt: '2026-01-01T00:00:00.000Z',
        })
      }
      if (url.endsWith('/api/v1/mall/orders/preview')) {
        return jsonResponse({
          goodsAmountCents: 10000,
          shippingAmountCents: 0,
          totalDiscountCents: 0,
          platformDiscountCents: 0,
          merchantDiscountCents: 0,
          payAmountCents: 10000,
          appliedCouponNo: null,
          groups: [
            {
              merchantId: '1',
              merchantName: '平台自营',
              goodsAmountCents: 10000,
              shippingAmountCents: 0,
              totalDiscountCents: 0,
              platformDiscountCents: 0,
              merchantDiscountCents: 0,
              payAmountCents: 10000,
              items: [
                {
                  spuId: '101',
                  skuId: 'sku-1',
                  spuTitle: '好物',
                  skuName: '标准',
                  quantity: 1,
                  unitPriceCents: 10000,
                  lineGoodsCents: 10000,
                  totalDiscountCents: 0,
                  payableAmountCents: 10000,
                },
              ],
            },
          ],
        })
      }
      if (url.endsWith('/api/v1/mall/orders') && method === 'POST') {
        placedBody = await reqJsonBody(input, init)
        return jsonResponse({
          payOrder: {
            id: '701',
            payOrderNo: 'PAY-S1B-1',
            memberId: '1001',
            payChannel: 'MOCK_GATEWAY',
            totalAmountCents: 10000,
            status: 'WAIT_PAY',
            expiredAt: '2026-01-02T00:00:00.000Z',
            paidAt: null,
            createdAt: '2026-01-01T00:00:00.000Z',
          },
          orders: [],
          paymentIntent: null,
        })
      }
      return jsonResponse({}, 404)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    configureStorefrontApi(createStorefrontApi({ storage, fetch: fetchMock }))
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })

    const addrW = mount(AddressesView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    expect(addrW.find('[data-testid="address-card-9001"]').exists()).toBe(true)

    await addrW.get('[data-testid="open-create-address-btn"]').trigger('click')
    await flushPromises()
    // Dialog content teleports to body; submit via component handler through DOM input query
    const nameInput = document.body.querySelector('[data-testid="addr-book-name"]') as HTMLInputElement
    const mobileInput = document.body.querySelector('[data-testid="addr-book-mobile"]') as HTMLInputElement
    const detailInput = document.body.querySelector('[data-testid="addr-book-detail"]') as HTMLInputElement
    const submitBtn = document.body.querySelector('[data-testid="addr-book-submit"]') as HTMLButtonElement
    nameInput.value = '李四'
    nameInput.dispatchEvent(new Event('input'))
    mobileInput.value = '13900138888'
    mobileInput.dispatchEvent(new Event('input'))
    detailInput.value = '王府井大街 88 号'
    detailInput.dispatchEvent(new Event('input'))
    submitBtn.click()
    await flushPromises()
    expect(addressRows).toHaveLength(2)
    addrW.unmount()

    await router.push('/checkout')
    await router.isReady()
    const checkoutW = mount(CheckoutView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    expect(checkoutW.find('[data-testid="checkout-address-book"]').exists()).toBe(true)
    expect(checkoutW.find('[data-testid="checkout-address-option-9001"]').exists()).toBe(true)
    await checkoutW.get('[data-testid="place-order-btn"]').trigger('click')
    await flushPromises()
    expect(placedBody?.addressId).toBe('9001')
    checkoutW.unmount()
  })

  it('queries real-time shipment tracks and updates status badge to DELIVERED in OrderDetailView', async () => {
    const storage = createMemoryStorage()
    createRealmTokenStore('member', storage).setSession({ accessToken: 'mem-token' })

    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/mall/admin/merchants')) return jsonResponse({}, 401)
      if (url.endsWith('/api/v1/mall/members/me')) return jsonResponse(sampleMember)
      if (url.endsWith('/api/v1/mall/orders/ORD-S1B-801')) {
        return jsonResponse({
          order: {
            id: '801',
            tenantId: 'default',
            orderNo: 'ORD-S1B-801',
            payOrderId: '901',
            payOrderNo: 'PAY-901',
            memberId: '1001',
            merchantId: '2001',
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
            status: 'SHIPPED',
            receiverName: '张三',
            receiverMobile: '13900135678',
            receiverAddress: '北京市东城区长安街 1 号',
            receiverRegionCode: 'DEFAULT',
            paidAt: '2026-01-01T01:00:00.000Z',
            completedAt: null,
            closedAt: null,
            version: 1,
            createdAt: '2026-01-01T00:00:00.000Z',
            updatedAt: '2026-01-01T01:00:00.000Z',
          },
          items: [
            {
              id: '501',
              orderId: '801',
              orderNo: 'ORD-S1B-801',
              spuId: '101',
              skuId: 'sku-blk-m',
              spuTitle: '多规格冲锋衣',
              skuName: '黑色 M',
              unitPriceCents: 20000,
              quantity: 1,
              shippedQty: 1,
              refundedQty: 0,
              goodsAmountCents: 20000,
              totalDiscountCents: 0,
              platformDiscountCents: 0,
              merchantDiscountCents: 0,
              payableAmountCents: 20000,
              refundedAmountCents: 0,
            },
          ],
          promoAllocations: [],
        })
      }
      if (url.endsWith('/api/v1/mall/orders/ORD-S1B-801/shipments')) {
        return jsonResponse({
          items: [
            {
              shipment: {
                id: '601',
                shipmentNo: 'SHP-S1B-1',
                orderNo: 'ORD-S1B-801',
                merchantId: '2001',
                carrierCode: 'shunfeng',
                carrierName: '顺丰速运',
                trackingNo: 'SF1234567890',
                status: 'SHIPPED',
                shippedAt: '2026-01-01T02:00:00.000Z',
                createdAt: '2026-01-01T02:00:00.000Z',
              },
              items: [{ id: '611', shipmentId: '601', orderItemId: '501', quantity: 1 }],
            },
          ],
        })
      }
      if (url.includes('/api/v1/mall/after-sales')) {
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 50 })
      }
      if (url.includes('/api/v1/mall/orders/ORD-S1B-801/shipments/SHP-S1B-1/tracks')) {
        return jsonResponse({
          shipmentNo: 'SHP-S1B-1',
          orderNo: 'ORD-S1B-801',
          carrierCode: 'shunfeng',
          carrierName: '顺丰速运',
          trackingNo: 'SF1234567890',
          phoneTail4: '5678',
          shipmentStatus: 'DELIVERED',
          providerState: '3',
          delivered: true,
          cacheHit: true,
          cacheKey: 'it:logistics:shunfeng:SF1234567890:5678',
          queriedAt: '2026-01-02T03:00:00.000Z',
          deliveredAt: '2026-01-02T02:55:00.000Z',
          tracks: [
            { ftime: '2026-01-02 02:55:00', time: '2026-01-02 02:55:00', context: '快件已签收', status: '签收' },
          ],
        })
      }
      return jsonResponse({}, 404)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    configureStorefrontApi(createStorefrontApi({ storage, fetch: fetchMock }))
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/orders/ORD-S1B-801')
    await router.isReady()

    const wrapper = mount(OrderDetailView, { global: { plugins: [pinia, router] } })
    await flushPromises()

    await wrapper.get('[data-testid="query-tracks-SHP-S1B-1"]').trigger('click')
    await flushPromises()

    const tracksBox = wrapper.get('[data-testid="shipment-tracks-SHP-S1B-1"]')
    expect(tracksBox.text()).toContain('快件已签收')
    expect(tracksBox.text()).toContain('5678')
    expect(tracksBox.text()).toContain('Redis 缓存命中')
    expect(wrapper.get('[data-testid="shipment-card-SF1234567890"]').text()).toContain('已签收')
    wrapper.unmount()
  })
})
