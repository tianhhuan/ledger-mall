import { describe, expect, it, vi } from 'vitest'
import { createRealmTokenStore } from '@ledgermall/api'
import { createMiniappClient } from '../apps/miniapp/src/api/uniClient'

describe('miniapp uni.request client', () => {
  it('attaches Authorization Bearer token and X-Tenant-Id header via uni.request', async () => {
    const requests: Array<{ url: string; method: string; header: Record<string, string> }> = []
    ;(globalThis as unknown as { uni: unknown }).uni = {
      request(opts: {
        url: string
        method: string
        header: Record<string, string>
        success: (res: { statusCode: number; data: string; header: Record<string, string> }) => void
      }) {
        requests.push({ url: opts.url, method: opts.method, header: opts.header })
        opts.success({
          statusCode: 200,
          data: JSON.stringify({ items: [], total: 0, page: 1, pageSize: 20 }),
          header: { 'content-type': 'application/json' },
        })
      },
      getStorageSync: () => '',
      setStorageSync: () => {},
      removeStorageSync: () => {},
      getStorageInfoSync: () => ({ keys: [] }),
    }

    const tokenStore = createRealmTokenStore('member')
    tokenStore.setSession({ accessToken: 'miniapp_jwt_token_123' })

    const api = createMiniappClient({
      baseUrl: 'https://mall.example.com',
      tenantId: 'tenant-miniapp',
      tokenStore,
    })

    const res = await api.listOrders({ page: 1, pageSize: 10 })
    expect(res.items).toEqual([])
    expect(requests).toHaveLength(1)
    expect(requests[0].url).toBe('https://mall.example.com/api/v1/mall/orders?page=1&pageSize=10')
    expect(requests[0].method).toBe('GET')
    expect(requests[0].header.authorization ?? requests[0].header.Authorization).toBe(
      'Bearer miniapp_jwt_token_123',
    )
    expect(requests[0].header['x-tenant-id'] ?? requests[0].header['X-Tenant-Id']).toBe(
      'tenant-miniapp',
    )

    vi.restoreAllMocks()
  })
})
