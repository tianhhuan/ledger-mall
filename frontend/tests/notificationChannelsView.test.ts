import { describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { createAdminApi, type StorageLike } from '../apps/admin/src/api/adminClient'
import { configureAdminApi, useAuthStore } from '../apps/admin/src/stores/auth'
import NotificationChannelsView from '../apps/admin/src/views/ops/NotificationChannelsView.vue'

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

describe('NotificationChannelsView', () => {
  it('renders masked channel status, templates, and retries failed delivery log', async () => {
    let retried = false
    const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
      const url = typeof input === 'string' ? input : (input as Request).url
      const method = (input instanceof Request ? input.method : init?.method) ?? 'GET'

      if (url.endsWith('/api/v1/mall/admin/notifications/channels') && method === 'GET') {
        return new Response(
          JSON.stringify({
            items: [
              {
                channel: 'IN_APP',
                provider: 'INTERNAL',
                configured: true,
                sandboxMode: false,
                maskedEndpoint: null,
              },
              {
                channel: 'SMS',
                provider: 'MOCK',
                configured: true,
                sandboxMode: true,
                maskedEndpoint: 'mock://sms-sandbox',
              },
              {
                channel: 'EMAIL',
                provider: 'MOCK',
                configured: true,
                sandboxMode: true,
                maskedEndpoint: 'mock://email-sandbox',
              },
              {
                channel: 'WEBHOOK',
                provider: 'DINGTALK',
                configured: true,
                sandboxMode: false,
                maskedEndpoint: 'https://oapi.dingtalk.com/***',
              },
            ],
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }

      if (url.includes('/api/v1/mall/admin/notifications/templates') && method === 'GET') {
        return new Response(
          JSON.stringify({
            items: [
              {
                id: '1',
                eventType: 'ORDER_PAID',
                channel: 'SMS',
                enabled: false,
                titleTemplate: '订单支付成功',
                contentTemplate: '您的订单 {{bizNo}} 已支付成功',
                smsTemplateCode: 'SMS_ORDER_PAID',
                signName: 'LedgerMall',
                webhookTarget: null,
                remark: '买家短信',
                createdAt: '2026-12-08T00:00:00Z',
                updatedAt: '2026-12-08T00:00:00Z',
              },
            ],
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }

      if (url.includes('/api/v1/mall/admin/notifications/delivery-logs') && method === 'GET') {
        return new Response(
          JSON.stringify({
            items: [
              {
                id: '10',
                eventType: 'LEDGER_RECONCILE_ALERT',
                channel: 'WEBHOOK',
                recipientRealm: 'admin',
                recipientId: '1',
                recipientTarget: 'DINGTALK:https://oapi.dingtalk.com/***',
                bizNo: 'REC-001',
                title: '账本对账差异告警',
                content: '发现 2 项差异',
                status: retried ? 'SENT' : 'FAILED',
                provider: 'DINGTALK',
                latencyMs: 120,
                errorCode: retried ? null : 'HTTP_503',
                errorMessage: retried ? null : 'Service Unavailable',
                retryCount: retried ? 1 : 0,
                maxRetries: 3,
                nextRetryAt: retried ? null : '2026-12-08T00:05:00Z',
                sentAt: retried ? '2026-12-08T00:01:00Z' : null,
                createdAt: '2026-12-08T00:00:00Z',
                updatedAt: '2026-12-08T00:00:00Z',
              },
            ],
            total: 1,
            page: 1,
            pageSize: 20,
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }

      if (url.endsWith('/api/v1/mall/admin/notifications/delivery-logs/10/retry') && method === 'POST') {
        retried = true
        return new Response(
          JSON.stringify({
            id: '10',
            eventType: 'LEDGER_RECONCILE_ALERT',
            channel: 'WEBHOOK',
            recipientRealm: 'admin',
            recipientId: '1',
            recipientTarget: 'DINGTALK:https://oapi.dingtalk.com/***',
            bizNo: 'REC-001',
            title: '账本对账差异告警',
            content: '发现 2 项差异',
            status: 'SENT',
            provider: 'DINGTALK',
            latencyMs: 42,
            errorCode: null,
            errorMessage: null,
            retryCount: 1,
            maxRetries: 3,
            nextRetryAt: null,
            sentAt: '2026-12-08T00:01:00Z',
            createdAt: '2026-12-08T00:00:00Z',
            updatedAt: '2026-12-08T00:01:00Z',
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      }

      return new Response('{}', { status: 404 })
    })

    const pinia = createPinia()
    setActivePinia(pinia)
    const storage = createMemoryStorage()
    const api = createAdminApi({
      baseUrl: 'http://127.0.0.1:8080',
      storage,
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
      permissions: ['mall:notification:read', 'mall:notification:write'],
    } as never

    const wrapper = mount(NotificationChannelsView, {
      global: { plugins: [pinia] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('https://oapi.dingtalk.com/***')
    expect(wrapper.text()).toContain('ORDER_PAID')
    expect(wrapper.text()).toContain('SMS_ORDER_PAID')
    expect(wrapper.text()).toContain('HTTP_503')

    const retryBtn = wrapper.findAll('button').find((b) => b.text().includes('重发'))
    expect(retryBtn).toBeTruthy()
    await retryBtn!.trigger('click')
    await flushPromises()

    expect(retried).toBe(true)
    expect(wrapper.text()).toContain('SENT')
  })
})
