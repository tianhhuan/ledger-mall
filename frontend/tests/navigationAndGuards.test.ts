import { describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { detectDeploymentPath, hasModule, type StorageLike } from '@ledgermall/api'
import { createAdminApi, type CurrentUserResponse, type SystemModule } from '@/api/adminClient'
import { createAdminRouter, createTestRouterHistory } from '@/router'
import { ADMIN_NAVIGATION, filterNavigation } from '@/router/navigation'
import { configureAdminApi, useAuthStore } from '@/stores/auth'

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

const b2cModules: SystemModule[] = [
  { key: 'core', name: 'Core', version: '1.8.0', description: '', enabled: true, builtin: true, enableFlag: null, dependencies: [] },
  { key: 'mall', name: 'Mall Core', version: '0.1.0', description: '', enabled: true, builtin: false, enableFlag: null, dependencies: ['core'] },
  { key: 'mall-b2c', name: 'Mall B2C', version: '0.1.0', description: '', enabled: true, builtin: false, enableFlag: null, dependencies: ['mall'] },
]

const b2b2cModules: SystemModule[] = [
  { key: 'core', name: 'Core', version: '1.8.0', description: '', enabled: true, builtin: true, enableFlag: null, dependencies: [] },
  { key: 'mall', name: 'Mall Core', version: '0.1.0', description: '', enabled: true, builtin: false, enableFlag: null, dependencies: ['core'] },
  { key: 'mall-b2b2c', name: 'Mall B2B2C', version: '0.1.0', description: '', enabled: true, builtin: false, enableFlag: null, dependencies: ['mall'] },
]

function makeUser(permissions: string[], isSuperAdmin = false): CurrentUserResponse {
  return {
    sessionId: 'sess-1',
    roles: [],
    permissions,
    profile: {
      id: '1',
      username: 'tester',
      nickname: 'Tester',
      email: null,
      phone: null,
      gender: 'UNKNOWN',
      deptId: null,
      avatarUrl: null,
      isSuperAdmin,
      pwdResetAt: null,
      updatedAt: '2026-01-01T00:00:00.000Z',
    },
  }
}

describe('Dynamic module discovery & route guard matrix', () => {
  it('detects deployment path and filters full navigation table for B2C vs B2B2C', () => {
    expect(hasModule(b2cModules, 'mall-b2c')).toBe(true)
    expect(hasModule(b2cModules, 'mall-b2b2c')).toBe(false)
    expect(detectDeploymentPath(b2cModules)).toBe('b2c')
    expect(detectDeploymentPath(b2b2cModules)).toBe('b2b2c')
    expect(detectDeploymentPath([])).toBe('unknown')

    const b2cGroups = filterNavigation(ADMIN_NAVIGATION, {
      modules: b2cModules,
      permissions: [],
      isSuperAdmin: true,
    })
    const b2cPaths = b2cGroups.flatMap((g) => g.items.map((i) => i.path))
    expect(b2cPaths).toEqual([
      '/',
      '/analytics',
      '/pickup',
      '/pickup/verify',
      '/ops/reconcile',
      '/ops/health-outbox',
      '/ops/payment-channels',
      '/ops/notification-channels',
      '/ops/articles',
      '/ops/home-layout',
      '/ops/slots-agreements',
      '/ops/risk-control',
      '/members',
      '/catalog/categories',
      '/catalog/products',
      '/trade/orders',
      '/trade/after-sales',
      '/trade/invoices',
      '/reviews',
      '/marketing/coupons',
      '/marketing/seckill',
      '/marketing/group-buy',
      '/marketing/distribution',
      '/fulfillment/shipping-templates',
      '/b2c/tiers',
      '/b2c/loyalty',
    ])

    const b2b2cGroups = filterNavigation(ADMIN_NAVIGATION, {
      modules: b2b2cModules,
      permissions: [],
      isSuperAdmin: true,
    })
    const b2b2cPaths = b2b2cGroups.flatMap((g) => g.items.map((i) => i.path))
    expect(b2b2cPaths).toEqual([
      '/',
      '/analytics',
      '/pickup',
      '/pickup/verify',
      '/ops/reconcile',
      '/ops/health-outbox',
      '/ops/payment-channels',
      '/ops/notification-channels',
      '/ops/articles',
      '/ops/home-layout',
      '/ops/slots-agreements',
      '/ops/risk-control',
      '/members',
      '/catalog/categories',
      '/catalog/products',
      '/trade/orders',
      '/trade/after-sales',
      '/trade/invoices',
      '/reviews',
      '/marketing/coupons',
      '/marketing/seckill',
      '/marketing/group-buy',
      '/marketing/distribution',
      '/fulfillment/shipping-templates',
      '/b2b2c/merchants',
      '/b2b2c/commissions',
      '/b2b2c/settlements',
      '/b2b2c/withdrawals',
    ])
  })

  it('blocks all /b2b2c/* routes in B2C mode and redirects to /403-module-disabled without any business API call', async () => {
    const fetchSpy = vi.fn<typeof fetch>(async (input) => {
      const url = typeof input === 'string' ? input : (input as Request).url
      if (url.endsWith('/api/v1/auth/me')) {
        return new Response(JSON.stringify(makeUser(['mall:ops:read', 'mall:category:read', 'mall:b2c-loyalty:read'], true)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }
      if (url.endsWith('/api/v1/system/modules')) {
        return new Response(JSON.stringify({ items: b2cModules }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }
      throw new Error(`Unexpected API call: ${url}`)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createAdminApi({ baseUrl: 'http://localhost', storage: createMemoryStorage(), fetch: fetchSpy })
    api.tokenStore.setSession({ accessToken: 'tok-b2c', sessionId: 'sess-1' })
    configureAdminApi(api)

    const router = createAdminRouter(pinia, { history: createTestRouterHistory() })
    for (const target of ['/b2b2c/merchants', '/b2b2c/commissions', '/b2b2c/settlements', '/b2b2c/withdrawals']) {
      await router.push(target)
      await router.isReady()
      expect(router.currentRoute.value.path).toBe('/403-module-disabled')
      expect(router.currentRoute.value.query.module).toBe('mall-b2b2c')
    }

    for (const allowed of ['/b2c/tiers', '/b2c/loyalty', '/marketing/coupons', '/fulfillment/shipping-templates']) {
      await router.push(allowed)
      expect(router.currentRoute.value.path).toBe(allowed)
    }

    const calledUrls = fetchSpy.mock.calls.map(([input]) => (input as Request).url)
    expect(calledUrls.some((u) => u.includes('/merchants') || u.includes('/settlements') || u.includes('/withdrawals'))).toBe(false)
  })

  it('blocks all /b2c/* routes in B2B2C mode and enforces per-route permissions', async () => {
    const fetchSpy = vi.fn<typeof fetch>(async (input) => {
      const url = (input as Request).url
      if (url.endsWith('/api/v1/auth/me')) {
        return new Response(JSON.stringify(makeUser(['mall:ops:read', 'mall:merchant:read'], false)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }
      if (url.endsWith('/api/v1/system/modules')) {
        return new Response(JSON.stringify({ items: b2b2cModules }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }
      throw new Error(`Unexpected API call: ${url}`)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createAdminApi({ baseUrl: 'http://localhost', storage: createMemoryStorage(), fetch: fetchSpy })
    api.tokenStore.setSession({ accessToken: 'tok-b2b2c', sessionId: 'sess-1' })
    configureAdminApi(api)

    const router = createAdminRouter(pinia, { history: createTestRouterHistory() })
    for (const b2cTarget of ['/b2c/tiers', '/b2c/loyalty']) {
      await router.push(b2cTarget)
      expect(router.currentRoute.value.path).toBe('/403-module-disabled')
      expect(router.currentRoute.value.query.module).toBe('mall-b2c')
    }

    await router.push('/catalog/categories')
    expect(router.currentRoute.value.path).toBe('/403')
    expect(router.currentRoute.value.query.permission).toBe('mall:category:read')

    await router.push('/b2b2c/settlements')
    expect(router.currentRoute.value.path).toBe('/403')
    expect(router.currentRoute.value.query.permission).toBe('mall:settlement:read')

    await router.push('/b2b2c/merchants')
    expect(router.currentRoute.value.path).toBe('/b2b2c/merchants')

    await router.push('/b2b2c/commissions')
    expect(router.currentRoute.value.path).toBe('/b2b2c/commissions')

    await router.push('/ops/reconcile')
    expect(router.currentRoute.value.path).toBe('/ops/reconcile')

    await router.push('/ops/payment-channels')
    expect(router.currentRoute.value.path).toBe('/ops/payment-channels')

    await router.push('/members')
    expect(router.currentRoute.value.path).toBe('/403')
    expect(router.currentRoute.value.query.permission).toBe('mall:member:read')

    const calledUrls = fetchSpy.mock.calls.map(([input]) => (input as Request).url)
    expect(calledUrls.some((u) => u.includes('/b2c/'))).toBe(false)

    const auth = useAuthStore(pinia)
    expect(auth.deploymentPath).toBe('b2b2c')
  })
})
