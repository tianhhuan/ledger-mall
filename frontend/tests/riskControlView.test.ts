import { describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { createAdminApi, type StorageLike } from '../apps/admin/src/api/adminClient'
import { configureAdminApi, useAuthStore } from '../apps/admin/src/stores/auth'
import RiskControlView from '../apps/admin/src/views/ops/RiskControlView.vue'
import { createStorefrontApi } from '../apps/storefront/src/api/storefrontClient'
import { configureStorefrontApi } from '../apps/storefront/src/stores/auth'
import CaptchaModal from '../apps/storefront/src/components/CaptchaModal.vue'

function createMemoryStorage(): StorageLike {
  const map = new Map<string, string>()
  return {
    getItem: (k: string) => map.get(k) ?? null,
    setItem: (k: string, v: string) => {
      map.set(k, v)
    },
    removeItem: (k: string) => {
      map.delete(k)
    },
  }
}

describe('RiskControlView & CaptchaModal', () => {
  it('renders risk stats, rate limits, blacklist, and saves captcha config', async () => {
    let configSaved = false
    const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
      const url = typeof input === 'string' ? input : (input as Request).url
      const method = (input instanceof Request ? input.method : init?.method) ?? 'GET'

      if (url.endsWith('/api/v1/mall/admin/risk/config') && method === 'GET') {
        return new Response(
          JSON.stringify({
            tenantId: 'default',
            registerCaptchaEnabled: false,
            seckillCaptchaEnabled: false,
            loginFailCaptchaThreshold: 3,
            loginFailWindowSeconds: 900,
            captchaTtlSeconds: 300,
            updatedAt: '2026-12-08T00:00:00.000Z',
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.endsWith('/api/v1/mall/admin/risk/config') && method === 'PUT') {
        configSaved = true
        return new Response(
          JSON.stringify({
            tenantId: 'default',
            registerCaptchaEnabled: true,
            seckillCaptchaEnabled: false,
            loginFailCaptchaThreshold: 3,
            loginFailWindowSeconds: 900,
            captchaTtlSeconds: 300,
            updatedAt: '2026-12-08T00:01:00.000Z',
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.endsWith('/api/v1/mall/admin/risk/policies') && method === 'GET') {
        return new Response(
          JSON.stringify({
            enabled: true,
            rateLimits: [
              {
                operationId: 'mallRegisterMember',
                label: '会员注册',
                windowSeconds: 60,
                ipLimit: 10,
                accountLimit: 5,
                accountDimension: 'mobile',
              },
            ],
            stats: {
              rateLimitBlockedTotal: 4,
              blacklistBlockedTotal: 2,
              captchaIssuedTotal: 9,
              captchaFailedTotal: 1,
              byOperation: { mallRegisterMember: 4 },
              byDimension: { IP: 2 },
            },
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/admin/risk/blacklist') && method === 'GET') {
        return new Response(
          JSON.stringify({
            items: [
              {
                id: '101',
                tenantId: 'default',
                dimension: 'IP',
                targetValue: '203.0.113.55',
                reason: '刷单脚本',
                status: 'ACTIVE',
                effectiveAt: '2026-12-08T00:00:00.000Z',
                expiresAt: null,
                createdBy: '1',
                createdAt: '2026-12-08T00:00:00.000Z',
                updatedAt: '2026-12-08T00:00:00.000Z',
              },
            ],
            total: 1,
            page: 1,
            pageSize: 20,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      return new Response(JSON.stringify({}), { status: 404 })
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    const api = createAdminApi({ baseUrl: 'http://127.0.0.1:8080', fetch: fetchMock, storage })
    api.tokenStore.setSession({ accessToken: 'tok-admin', sessionId: 'sess-1' })
    configureAdminApi(api)

    const auth = useAuthStore()
    auth.user = {
      profile: {
        id: '1',
        username: 'admin',
        displayName: 'Admin',
        status: 'ACTIVE',
        isSuperAdmin: true,
      },
      roles: ['SUPER_ADMIN'],
      permissions: ['mall:risk:read', 'mall:risk:write'],
    } as never

    const wrapper = mount(RiskControlView, {
      global: { plugins: [pinia] },
    })
    await flushPromises()

    expect(wrapper.get('[data-testid="risk-stat-rate-limit"]').text()).toBe('4')
    expect(wrapper.get('[data-testid="risk-stat-blacklist"]').text()).toBe('2')
    expect(wrapper.text()).toContain('mallRegisterMember')
    expect(wrapper.text()).toContain('203.0.113.55')

    await wrapper.get('[data-testid="risk-toggle-register-captcha"]').setValue(true)
    await wrapper.get('[data-testid="risk-save-config-btn"]').trigger('click')
    await flushPromises()
    expect(configSaved).toBe(true)
  })

  it('Storefront CaptchaModal issues SVG captcha and emits confirm payload', async () => {
    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const url = typeof input === 'string' ? input : (input as Request).url
      if (url.endsWith('/api/v1/mall/captcha')) {
        return new Response(
          JSON.stringify({
            captchaId: 'cap_123',
            imageDataUrl: 'data:image/svg+xml;base64,PHN2Zz48L3N2Zz4=',
            expiresInSeconds: 300,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      return new Response(JSON.stringify({}), { status: 404 })
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    configureStorefrontApi(createStorefrontApi({ baseUrl: 'http://127.0.0.1:8080', fetch: fetchMock, storage }))

    const wrapper = mount(CaptchaModal, {
      props: { open: true },
      global: {
        plugins: [pinia],
        stubs: {
          Dialog: { template: '<div><slot /></div>' },
          DialogContent: { template: '<div><slot /></div>' },
          DialogHeader: { template: '<div><slot /></div>' },
          DialogTitle: { template: '<div><slot /></div>' },
          DialogDescription: { template: '<div><slot /></div>' },
        },
      },
    })
    await flushPromises()

    expect(wrapper.get('[data-testid="captcha-image"]').attributes('src')).toContain('data:image/svg+xml;base64,')
    await wrapper.get('[data-testid="captcha-code-input"]').setValue('ABCD')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    const emitted = wrapper.emitted('confirm')
    expect(emitted).toBeTruthy()
    expect(emitted?.[0]?.[0]).toEqual({ captchaId: 'cap_123', captchaCode: 'ABCD' })
  })
})
