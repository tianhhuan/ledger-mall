import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { type StorageLike } from '@ledgermall/api'
import { createAdminApi, type CurrentUserResponse } from '@/api/adminClient'
import { configureAdminApi, useAuthStore } from '@/stores/auth'
import AdminSeckillView from '@/views/marketing/SeckillView.vue'
import AdminDistributionView from '@/views/marketing/DistributionView.vue'
import AdminOpsSlotsView from '@/views/ops/OpsSlotsAgreementsView.vue'
import { createStorefrontApi } from '@storefront/api/storefrontClient'
import { createStorefrontRouter, createTestRouterHistory } from '@storefront/router'
import { configureStorefrontApi, useMemberAuthStore } from '@storefront/stores/auth'
import HomeView from '@storefront/views/catalog/HomeView.vue'
import CheckoutView from '@storefront/views/checkout/CheckoutView.vue'
import SeckillView from '@storefront/views/seckill/SeckillView.vue'
import DistributionView from '@storefront/views/distribution/DistributionView.vue'
import AgreementView from '@storefront/views/agreements/AgreementView.vue'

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

const s3AdminUser: CurrentUserResponse = {
  sessionId: 'sess-s3',
  roles: [],
  permissions: [
    'mall:seckill:read',
    'mall:seckill:write',
    'mall:distribution:read',
    'mall:distribution:write',
    'mall:ops-config:read',
    'mall:ops-config:write',
  ],
  profile: {
    id: '1',
    username: 's3admin',
    nickname: 'S3 Admin',
    email: null,
    phone: null,
    gender: 'UNKNOWN',
    deptId: null,
    avatarUrl: null,
    isSuperAdmin: true,
    pwdResetAt: null,
    updatedAt: '2026-12-07T00:00:00.000Z',
  },
}

describe('Slice S3 Admin & Storefront UI views', () => {
  it('renders admin seckill, distribution & ops-slots/agreements views cleanly', async () => {
    const fetchSpy = vi.fn<typeof fetch>(async (input) => {
      const url = reqUrl(input)
      if (url.includes('/api/v1/mall/admin/seckill/activities')) {
        return jsonResponse({
          items: [
            {
              id: '501',
              tenantId: 'default',
              merchantId: '0',
              title: 'S3限时闪购',
              startAt: '2026-12-07T00:00:00.000Z',
              endAt: '2026-12-08T00:00:00.000Z',
              status: 'ACTIVE',
              version: 1,
              createdAt: '2026-12-07T00:00:00.000Z',
              updatedAt: '2026-12-07T00:00:00.000Z',
            },
          ],
          total: 1,
          page: 1,
          pageSize: 20,
        })
      }
      if (url.endsWith('/api/v1/mall/admin/distribution/config')) {
        return jsonResponse({
          tenantId: 'default',
          enabled: true,
          level1Bps: 500,
          level2Bps: 200,
          freezeDays: 7,
          updatedAt: '2026-12-07T00:00:00.000Z',
        })
      }
      if (url.includes('/api/v1/mall/admin/distribution/distributors')) {
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 10 })
      }
      if (url.includes('/api/v1/mall/admin/distribution/orders')) {
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 10 })
      }
      if (url.includes('/api/v1/mall/admin/ops/slots')) {
        return jsonResponse({
          items: [
            {
              id: '601',
              tenantId: 'default',
              slotType: 'BANNER',
              title: '冬日大促Banner',
              subtitle: '跨店满减可叠加',
              sortOrder: 10,
              status: 'ACTIVE',
              version: 1,
              createdAt: '2026-12-07T00:00:00.000Z',
              updatedAt: '2026-12-07T00:00:00.000Z',
            },
          ],
          total: 1,
          page: 1,
          pageSize: 50,
        })
      }
      if (url.endsWith('/api/v1/mall/admin/agreements')) {
        return jsonResponse({
          items: [
            {
              id: '701',
              tenantId: 'default',
              agreementCode: 'USER_TERMS',
              title: '用户服务协议',
              content: '合规条款正文内容',
              versionNo: 'v1.0',
              status: 'PUBLISHED',
              publishedAt: '2026-12-07T00:00:00.000Z',
              updatedAt: '2026-12-07T00:00:00.000Z',
            },
          ],
        })
      }
      throw new Error(`Unexpected admin fetch: ${url}`)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const adminApi = createAdminApi({ baseUrl: 'http://localhost', storage: createMemoryStorage(), fetch: fetchSpy })
    adminApi.tokenStore.setSession({ accessToken: 'tok-s3', sessionId: 'sess-s3' })
    configureAdminApi(adminApi)
    useAuthStore(pinia).user = s3AdminUser

    const secWrap = mount(AdminSeckillView, { global: { plugins: [pinia] } })
    await flushPromises()
    expect(secWrap.text()).toContain('S3限时闪购')

    const distWrap = mount(AdminDistributionView, { global: { plugins: [pinia] } })
    await flushPromises()
    expect(distWrap.text()).toContain('全局分销规则配置')
    expect((distWrap.get('[data-testid="dist-l1-bps"]').element as HTMLInputElement).value).toBe('500')

    const opsWrap = mount(AdminOpsSlotsView, { global: { plugins: [pinia] } })
    await flushPromises()
    expect(opsWrap.text()).toContain('冬日大促Banner')
    expect(opsWrap.text()).toContain('USER_TERMS')
  })

  it('renders storefront ops slots, seckill zone, stacked checkout, distribution & agreements', async () => {
    const previewCalls: Array<Record<string, unknown>> = []
    const fetchSpy = vi.fn<typeof fetch>(async (input, init) => {
      const url = reqUrl(input)
      if (url.endsWith('/api/v1/system/modules')) {
        return jsonResponse({
          items: [
            { key: 'core', name: 'Core', version: '1.8.0', description: '', enabled: true, builtin: true, enableFlag: null, dependencies: [] },
            { key: 'mall', name: 'Mall Core', version: '0.1.0', description: '', enabled: true, builtin: false, enableFlag: null, dependencies: ['core'] },
            { key: 'mall-b2c', name: 'Mall B2C', version: '0.1.0', description: '', enabled: true, builtin: false, enableFlag: null, dependencies: ['mall'] },
          ],
        })
      }
      if (url.endsWith('/api/v1/mall/categories')) {
        return jsonResponse({ items: [] })
      }
      if (url.includes('/api/v1/mall/spus?')) {
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 12 })
      }
      if (url.includes('/api/v1/mall/ops/slots')) {
        return jsonResponse({
          items: [
            {
              id: '601',
              tenantId: 'default',
              slotType: 'BANNER',
              title: '首页精选Banner',
              subtitle: '全场满减',
              linkUrl: '/',
              sortOrder: 10,
              status: 'ACTIVE',
              version: 1,
              createdAt: '2026-12-07T00:00:00.000Z',
              updatedAt: '2026-12-07T00:00:00.000Z',
            },
          ],
        })
      }
      if (url.endsWith('/api/v1/mall/seckill/activities')) {
        return jsonResponse({
          items: [
            {
              activity: {
                id: '501',
                tenantId: 'default',
                merchantId: '0',
                title: '整点秒杀专场',
                startAt: '2026-12-07T00:00:00.000Z',
                endAt: '2026-12-08T00:00:00.000Z',
                status: 'ACTIVE',
                version: 1,
                createdAt: '2026-12-07T00:00:00.000Z',
                updatedAt: '2026-12-07T00:00:00.000Z',
              },
              items: [
                {
                  id: '801',
                  tenantId: 'default',
                  activityId: '501',
                  merchantId: '1',
                  spuId: '100',
                  skuId: '101',
                  spuTitle: '降噪耳机',
                  skuName: '标准版',
                  salePriceCents: 19900,
                  seckillPriceCents: 9900,
                  totalStock: 10,
                  remainingStock: 8,
                  onceLimit: 2,
                  userTotalLimit: 4,
                  sortOrder: 0,
                  status: 'ACTIVE',
                  version: 1,
                },
              ],
            },
          ],
        })
      }
      if (url.includes('/api/v1/mall/payment-channels')) {
        return jsonResponse({ items: [] })
      }
      if (url.includes('/api/v1/mall/addresses')) {
        return jsonResponse({ items: [] })
      }
      if (url.includes('/api/v1/mall/coupons/mine')) {
        return jsonResponse({
          items: [
            {
              id: '1',
              tenantId: 'default',
              couponNo: 'PLAT-01',
              templateId: '1',
              memberId: '10',
              merchantId: '0',
              fundingParty: 'PLATFORM',
              platformShareBps: 10000,
              discountType: 'FIXED_AMOUNT',
              thresholdCents: 1000,
              discountValue: 1000,
              maxDiscountCents: 1000,
              templateName: '平台满10减10',
              status: 'AVAILABLE',
              validFrom: '2026-12-01T00:00:00.000Z',
              validTo: '2026-12-31T00:00:00.000Z',
              version: 1,
              createdAt: '2026-12-01T00:00:00.000Z',
              updatedAt: '2026-12-01T00:00:00.000Z',
            },
            {
              id: '2',
              tenantId: 'default',
              couponNo: 'MCH-01',
              templateId: '2',
              memberId: '10',
              merchantId: '20',
              fundingParty: 'MERCHANT',
              platformShareBps: 0,
              discountType: 'FIXED_AMOUNT',
              thresholdCents: 1000,
              discountValue: 500,
              maxDiscountCents: 500,
              templateName: '店铺20减5元',
              status: 'AVAILABLE',
              validFrom: '2026-12-01T00:00:00.000Z',
              validTo: '2026-12-31T00:00:00.000Z',
              version: 1,
              createdAt: '2026-12-01T00:00:00.000Z',
              updatedAt: '2026-12-01T00:00:00.000Z',
            },
          ],
        })
      }
      if (url.endsWith('/api/v1/mall/cart')) {
        return jsonResponse({ items: [], selectedSubtotalCents: 10000 })
      }
      if (url.endsWith('/api/v1/mall/orders/preview')) {
        let raw = init?.body ? String(init.body) : ''
        if (!raw && typeof input !== 'string' && !(input instanceof URL) && input.body) {
          raw = await input.clone().text()
        }
        const body = raw ? (JSON.parse(raw) as Record<string, unknown>) : {}
        previewCalls.push(body)
        return jsonResponse({
          currency: 'CNY',
          goodsAmountCents: 10000,
          shippingAmountCents: 0,
          totalDiscountCents: 1500,
          platformDiscountCents: 1000,
          merchantDiscountCents: 500,
          pointsUsed: Number(body.pointsToUse || 0),
          pointsDiscountCents: Number(body.pointsToUse || 0),
          payAmountCents: 8500 - Number(body.pointsToUse || 0),
          couponNos: body.couponNos ?? [],
          groups: [
            {
              merchantId: '20',
              goodsAmountCents: 10000,
              shippingAmountCents: 0,
              totalDiscountCents: 1500,
              platformDiscountCents: 1000,
              merchantDiscountCents: 500,
              payableAmountCents: 8500,
              lines: [
                {
                  skuId: '201',
                  spuId: '200',
                  merchantId: '20',
                  spuTitle: '好物A',
                  skuName: '默认款',
                  spec: {},
                  itemType: 'PHYSICAL',
                  warehouseCode: 'DEFAULT',
                  unitPriceCents: 10000,
                  quantity: 1,
                  lineSubtotalCents: 10000,
                  totalDiscountCents: 1500,
                  platformDiscountCents: 1000,
                  merchantDiscountCents: 500,
                  payableAmountCents: 8500,
                },
              ],
            },
          ],
        })
      }
      if (url.endsWith('/api/v1/mall/distribution/me')) {
        return jsonResponse({
          id: '1',
          tenantId: 'default',
          memberId: '10',
          inviteCode: 'INVS3TEST',
          status: 'ACTIVE',
          totalCommissionCents: 350,
          frozenCommissionCents: 150,
          availableCommissionCents: 200,
          ledgerAvailableCents: 200,
          createdAt: '2026-12-07T00:00:00.000Z',
          updatedAt: '2026-12-07T00:00:00.000Z',
        })
      }
      if (url.includes('/api/v1/mall/distribution/orders')) {
        return jsonResponse({ items: [], total: 0, page: 1, pageSize: 10 })
      }
      if (url.endsWith('/api/v1/mall/agreements')) {
        return jsonResponse({
          items: [
            {
              id: '701',
              tenantId: 'default',
              agreementCode: 'USER_TERMS',
              title: '用户服务协议',
              content: '本协议保障双方合规交易。',
              versionNo: 'v1.0',
              status: 'PUBLISHED',
              publishedAt: '2026-12-07T00:00:00.000Z',
              updatedAt: '2026-12-07T00:00:00.000Z',
            },
          ],
        })
      }
      throw new Error(`Unexpected storefront fetch: ${url}`)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const sfApi = createStorefrontApi({ baseUrl: 'http://localhost', storage: createMemoryStorage(), fetch: fetchSpy })
    sfApi.tokenStore.setSession({ accessToken: 'm-tok', sessionId: 'm-sess' })
    configureStorefrontApi(sfApi)
    const auth = useMemberAuthStore(pinia)
    auth.deploymentPath = 'b2c'
    auth.b2cLoyaltyEnabled = true
    auth.pathChecked = true
    auth.bootstrapped = true
    auth.member = {
      id: '10',
      tenantId: 'default',
      memberNo: 'M10',
      mobile: '13800138000',
      nickname: '买家A',
      status: 'ACTIVE',
      registeredChannel: 'H5',
      createdAt: '2026-12-07T00:00:00.000Z',
      updatedAt: '2026-12-07T00:00:00.000Z',
    }
    const router = createStorefrontRouter(pinia, { history: createTestRouterHistory() })
    await router.push('/')
    await router.isReady()

    const homeWrap = mount(HomeView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    expect(homeWrap.find('[data-testid="home-ops-slots"]').text()).toContain('首页精选Banner')
    expect(homeWrap.find('[data-testid="home-seckill-zone"]').text()).toContain('整点秒杀专场')

    const secWrap = mount(SeckillView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    expect(secWrap.find('[data-testid="seckill-non-stackable-notice"]').exists()).toBe(true)
    expect(secWrap.find('[data-testid="seckill-item-101"]').text()).toContain('降噪耳机')

    const checkoutWrap = mount(CheckoutView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    await checkoutWrap.get('[data-testid="checkout-platform-coupon-select"]').setValue('PLAT-01')
    await checkoutWrap.get('[data-testid="checkout-store-coupon-select-20"]').setValue('MCH-01')
    await checkoutWrap.get('[data-testid="checkout-points-input"]').setValue('100')
    await checkoutWrap.get('[data-testid="checkout-apply-points-btn"]').trigger('click')
    await flushPromises()

    const lastPreview = previewCalls[previewCalls.length - 1]
    expect(lastPreview.couponNos).toEqual(['PLAT-01', 'MCH-01'])
    expect(lastPreview.pointsToUse).toBe(100)
    expect(checkoutWrap.find('[data-testid="checkout-points-discount"]').exists()).toBe(true)

    const distWrap = mount(DistributionView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    expect(distWrap.get('[data-testid="my-invite-code"]').text()).toContain('INVS3TEST')

    const agWrap = mount(AgreementView, { global: { plugins: [pinia, router] } })
    await flushPromises()
    expect(agWrap.get('[data-testid="agreement-content"]').text()).toContain('本协议保障双方合规交易')
  })
})
