import { describe, expect, it, vi } from 'vitest'
import {
  ApiError,
  createIdempotencyKey,
  createRealmClient,
  createRealmTokenStore,
  REALM_STORAGE_PREFIX,
  unwrapData,
  type B2b2cPaths,
  type StorageLike,
} from '@ledgermall/api'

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

describe('Realm token isolation & 401 single-realm eviction', () => {
  it('stores tokens under isolated realm namespaces and clears only target realm', () => {
    const sharedStorage = createMemoryStorage()
    const adminStore = createRealmTokenStore('admin', sharedStorage)
    const merchantStore = createRealmTokenStore('merchant', sharedStorage)
    const memberStore = createRealmTokenStore('member', sharedStorage)

    expect(adminStore.prefix).toBe('lm_admin_')
    expect(merchantStore.prefix).toBe('lm_merchant_')
    expect(memberStore.prefix).toBe('lm_member_')
    expect(Object.values(REALM_STORAGE_PREFIX)).toEqual(['lm_admin_', 'lm_merchant_', 'lm_member_'])

    adminStore.setSession({ accessToken: 'admin-tok', refreshToken: 'admin-ref', sessionId: 's-a' })
    merchantStore.setSession({ accessToken: 'merchant-tok', sessionId: 's-m' })
    memberStore.setSession({ accessToken: 'member-tok', sessionId: 's-u' })

    expect(adminStore.getAccessToken()).toBe('admin-tok')
    expect(merchantStore.getAccessToken()).toBe('merchant-tok')
    expect(memberStore.getAccessToken()).toBe('member-tok')

    // Clearing admin must NOT touch merchant or member tokens
    adminStore.clear()

    expect(adminStore.getAccessToken()).toBeNull()
    expect(adminStore.getSession()).toBeNull()
    expect(merchantStore.getAccessToken()).toBe('merchant-tok')
    expect(memberStore.getAccessToken()).toBe('member-tok')
  })

  it('injects Authorization header, parses ApiError, and evicts ONLY current realm on 401', async () => {
    const sharedStorage = createMemoryStorage()
    const adminStore = createRealmTokenStore('admin', sharedStorage)
    const merchantStore = createRealmTokenStore('merchant', sharedStorage)
    const memberStore = createRealmTokenStore('member', sharedStorage)

    adminStore.setSession({ accessToken: 'expired-admin-jwt', sessionId: 's1' })
    merchantStore.setSession({ accessToken: 'valid-merchant-jwt', sessionId: 's2' })
    memberStore.setSession({ accessToken: 'valid-member-jwt', sessionId: 's3' })

    const onUnauthorized = vi.fn()
    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const req = input as Request
      expect(req.headers.get('Authorization')).toBe('Bearer expired-admin-jwt')
      return new Response(
        JSON.stringify({
          status: 401,
          errorCode: 'TOKEN_EXPIRED',
          message: '访问令牌已过期',
          requestId: 'req-401-xyz',
        }),
        { status: 401, headers: { 'Content-Type': 'application/json' } },
      )
    })

    const adminClient = createRealmClient<B2b2cPaths>({
      realm: 'admin',
      baseUrl: 'http://localhost',
      tokenStore: adminStore,
      onUnauthorized,
      fetch: fetchMock,
    })

    const result = await adminClient.GET('/api/v1/system/modules')

    expect(onUnauthorized).toHaveBeenCalledTimes(1)
    expect(onUnauthorized).toHaveBeenCalledWith({
      realm: 'admin',
      status: 401,
      url: 'http://localhost/api/v1/system/modules',
    })
    expect(adminStore.getAccessToken()).toBeNull()
    expect(merchantStore.getAccessToken()).toBe('valid-merchant-jwt')
    expect(memberStore.getAccessToken()).toBe('valid-member-jwt')

    expect(() => unwrapData(result)).toThrowError(ApiError)
    try {
      unwrapData(result)
    } catch (err) {
      expect(err).toBeInstanceOf(ApiError)
      const apiErr = err as ApiError
      expect(apiErr.status).toBe(401)
      expect(apiErr.code).toBe('TOKEN_EXPIRED')
      expect(apiErr.errorCode).toBe('TOKEN_EXPIRED')
      expect(apiErr.requestId).toBe('req-401-xyz')
      expect(apiErr.traceId).toBe('req-401-xyz')
      expect(apiErr.message).toBe('访问令牌已过期')
    }
  })

  it('does not trigger onUnauthorized on credential login 401 failure', async () => {
    const sharedStorage = createMemoryStorage()
    const adminStore = createRealmTokenStore('admin', sharedStorage)
    const onUnauthorized = vi.fn()

    const fetchMock = vi.fn<typeof fetch>(async (input) => {
      const req = input as Request
      expect(req.headers.get('Authorization')).toBeNull()
      return new Response(
        JSON.stringify({
          status: 401,
          errorCode: 'INVALID_CREDENTIALS',
          message: '用户名或密码错误',
          requestId: 'req-login-401',
        }),
        { status: 401, headers: { 'Content-Type': 'application/json' } },
      )
    })

    const adminClient = createRealmClient<B2b2cPaths>({
      realm: 'admin',
      baseUrl: 'http://localhost',
      tokenStore: adminStore,
      onUnauthorized,
      fetch: fetchMock,
    })

    const res = await adminClient.POST('/api/v1/auth/login', {
      body: { username: 'admin', password: 'wrong' },
    })

    expect(onUnauthorized).not.toHaveBeenCalled()
    expect(() => unwrapData(res)).toThrowError(ApiError)
  })

  it('generates unique idempotency keys with prefix', () => {
    const k1 = createIdempotencyKey('reconcile')
    const k2 = createIdempotencyKey('reconcile')
    expect(k1.startsWith('reconcile_')).toBe(true)
    expect(k1).not.toBe(k2)
  })
})
