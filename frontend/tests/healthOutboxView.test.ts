import { describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { createAdminApi, type StorageLike } from '../apps/admin/src/api/adminClient'
import { configureAdminApi, useAuthStore } from '../apps/admin/src/stores/auth'
import HealthOutboxView from '../apps/admin/src/views/ops/HealthOutboxView.vue'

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

describe('HealthOutboxView', () => {
  it('renders health metrics cards, lists dead-letter outbox events, and triggers single/batch retry', async () => {
    const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
      const url = typeof input === 'string' ? input : (input as Request).url
      const method = (input instanceof Request ? input.method : init?.method) ?? 'GET'
      if (url.endsWith('/api/v1/mall/admin/ops/health-summary') && method === 'GET') {
        return new Response(
          JSON.stringify({
            httpRequestsTotal: 120,
            httpLatencyP95Ms: 12.5,
            httpLatencyP99Ms: 28.4,
            ordersCreatedTotal: 15,
            paymentSuccessTotal: 12,
            paymentFailedTotal: 1,
            seckillHitTotal: 4,
            seckillRateLimitedTotal: 2,
            afterSalesCreatedTotal: 3,
            afterSalesArbitrationAdvanceTotal: 1,
            outboxPendingCount: 5,
            outboxRetryingCount: 2,
            outboxDeadCount: 1,
            reconcileLastDiscrepancyCount: 0,
            paymentCompensatePendingCount: 1,
            capturedAt: '2026-12-08T00:00:00Z',
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.includes('/api/v1/mall/admin/ops/outbox-events?') && method === 'GET') {
        return new Response(
          JSON.stringify({
            items: [
              {
                id: '9001',
                topic: 'mall.order.timeout_close',
                bizKey: 'ORDER_TIMEOUT:PAY123',
                payload: { payOrderNo: 'PAY123' },
                status: 'DEAD',
                retryCount: 8,
                maxRetries: 8,
                availableAt: '2026-12-08T00:00:00Z',
                lockedUntil: null,
                lockOwner: null,
                lastError: 'java.lang.IllegalStateException: simulated dead letter',
                traceId: 'trace-1',
                createdAt: '2026-12-08T00:00:00Z',
                updatedAt: '2026-12-08T00:01:00Z',
              },
            ],
            total: 1,
            page: 1,
            pageSize: 20,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      if (url.endsWith('/api/v1/mall/admin/ops/outbox-events/9001/retry') && method === 'POST') {
        return new Response(
          JSON.stringify({
            id: '9001',
            topic: 'mall.order.timeout_close',
            bizKey: 'ORDER_TIMEOUT:PAY123',
            payload: { payOrderNo: 'PAY123' },
            status: 'PENDING',
            retryCount: 0,
            maxRetries: 8,
            availableAt: '2026-12-08T00:02:00Z',
            lockedUntil: null,
            lockOwner: null,
            lastError: null,
            traceId: 'trace-1',
            createdAt: '2026-12-08T00:00:00Z',
            updatedAt: '2026-12-08T00:02:00Z',
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }
      throw new Error(`Unexpected call: ${method} ${url}`)
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createAdminApi({
      baseUrl: 'http://localhost',
      storage: createMemoryStorage(),
      fetch: fetchMock,
    })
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
      permissions: ['mall:ops:read', 'mall:ops:write'],
    } as never

    const wrapper = mount(HealthOutboxView, {
      global: { plugins: [pinia] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('120')
    expect(wrapper.text()).toContain('12.5 ms')
    expect(wrapper.text()).toContain('28.4 ms')
    expect(wrapper.text()).toContain('1 死信')
    expect(wrapper.text()).toContain('ORDER_TIMEOUT:PAY123')
    expect(wrapper.text()).toContain('simulated dead letter')

    const retryBtn = wrapper.findAll('button').find((b) => b.text().includes('一键重试'))
    expect(retryBtn).toBeTruthy()
    await retryBtn!.trigger('click')
    await flushPromises()

    expect(
      fetchMock.mock.calls.some(([u, init]) => {
        const url = typeof u === 'string' ? u : (u as Request).url
        const method = (u instanceof Request ? u.method : init?.method) ?? 'GET'
        return url.endsWith('/api/v1/mall/admin/ops/outbox-events/9001/retry') && method === 'POST'
      }),
    ).toBe(true)
  })
})
