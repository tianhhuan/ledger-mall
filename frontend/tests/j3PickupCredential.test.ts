import { flushPromises } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { buildQrMatrix } from '@ledgermall/api'
import { installUni, mountPage, type UniRequest } from './miniappHarness'
import { capturePickupCanvas } from './pickupCanvas'
import { miniappApi } from '../apps/miniapp/src/api/uniClient'
import Detail from '../apps/miniapp/src/pages/orders/detail.vue'

const base = {
  orderNo: 'J3', fulfillmentType: 'PICKUP', status: 'PICKUP_PENDING_VERIFY',
  createdAt: '2026-12-01T00:00:00.000Z', payableAmountCents: 2000, refundedAmountCents: 0,
  pickupStore: { storeId: '11', businessHours: [], name: '测试店' },
}
const credential = {
  orderNo: 'J3', storeId: '11', storeName: '测试店', storeAddress: '测试路',
  shortCode: '001234', credentialToken: '0123456789abcdef'.repeat(4), maxAttempts: 5,
  serverTime: '2026-12-01T01:00:00.000Z', expiresAt: '2026-12-01T01:00:02.500Z',
}
const next = { ...credential, shortCode: '654321', credentialToken: 'f'.repeat(64) }

async function setup(order = { ...base }) {
  vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] })
  vi.setSystemTime(new Date('2035-07-05T12:00:00Z'))
  const issues: UniRequest[] = []
  const requests: string[] = []
  const { uni, storage } = installUni(req => {
    requests.push(req.url)
    const path = new URL(req.url).pathname
    if (path.endsWith('/pickup-credential')) { issues.push(req); return }
    req.success({ statusCode: 200, data: path.endsWith('/orders/J3') ? { order: { ...order }, items: [] } : { items: [] } })
  })
  const canvas = capturePickupCanvas(uni)
  miniappApi.tokenStore.setSession({ accessToken: 'test-member' })
  const { wrapper, events } = mountPage(Detail, { orderNo: 'J3' })
  await flushPromises()
  const respond = async (index: number, data = credential) => {
    issues[index].success({ statusCode: 200, data })
    await flushPromises()
  }
  return { wrapper, events, canvas, requests, issues, storage, respond, order }
}

afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals() })

describe('J3 小程序本地自提凭证', () => {
  it('解码原生绘图指令，按服务端时钟过期，刷新只发一次且旧码立即消失', async () => {
    const { wrapper, canvas, requests, issues, storage, respond, events } = await setup()
    await respond(0)
    expect(canvas.decode() === credential.credentialToken).toBe(true)
    expect(wrapper.text()).toContain('001234')
    expect(wrapper.text()).toContain('00:00:03')
    expect(wrapper.html().includes(credential.credentialToken)).toBe(false)
    expect(requests.every(url => new URL(url).origin === 'http://127.0.0.1:8080')).toBe(true)
    expect(JSON.stringify([...storage.values()]).includes(credential.credentialToken)).toBe(false)
    await vi.advanceTimersByTimeAsync(1500)
    expect(wrapper.text()).toContain('00:00:01')
    await vi.advanceTimersByTimeAsync(1000)
    expect(wrapper.text()).toContain('已过期')
    expect(wrapper.find('canvas').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('001234')
    await wrapper.get('.pickup-refresh').trigger('tap')
    await wrapper.get('.pickup-refresh').trigger('tap')
    await flushPromises()
    expect(issues).toHaveLength(2)
    await respond(1, next)
    expect(canvas.decode() === next.credentialToken).toBe(true)
    await wrapper.get('.pickup-refresh').trigger('tap')
    await flushPromises()
    expect(wrapper.find('canvas').exists()).toBe(false)
    issues[2].fail({ errMsg: 'request failed' })
    await flushPromises()
    expect(wrapper.text()).toContain('无法获取自提凭证')
    expect(wrapper.text()).not.toContain('654321')
    events.unload()
    wrapper.unmount()
  })

  it('后台清屏，恢复时串行换码，卸载后丢弃迟到响应并停止计时', async () => {
    const { wrapper, events, respond, issues, canvas } = await setup()
    events.hide()
    events.show()
    await flushPromises()
    expect(issues).toHaveLength(1)
    await respond(0)
    expect(canvas.draws()).toBe(0)
    await respond(1, next)
    expect(canvas.decode() === next.credentialToken).toBe(true)
    events.hide()
    await flushPromises()
    expect(wrapper.find('canvas').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('654321')
    events.show()
    await flushPromises()
    events.unload()
    await respond(2)
    expect(canvas.draws()).toBe(1)
    expect(vi.getTimerCount()).toBe(0)
    wrapper.unmount()
  })

  it('恢复时重新查询订单，已完成、配送、全退不再请求或显示凭证', async () => {
    const { wrapper, events, order, respond, issues } = await setup()
    await respond(0)
    for (const patch of [{ status: 'COMPLETED' }, { fulfillmentType: 'DELIVERY' }, { refundedAmountCents: 2000 }]) {
      events.hide()
      Object.assign(order, base, patch)
      events.show()
      await flushPromises()
      expect(wrapper.find('[data-testid="mini-pickup-credential-card"]').exists()).toBe(false)
      expect(issues).toHaveLength(1)
    }
    events.unload()
    wrapper.unmount()
  })

  it('拒绝已过期、错订单、错门店及无效服务端时间，不绘制旧凭证', async () => {
    const { wrapper, events, respond, canvas } = await setup()
    const invalid = [{ expiresAt: credential.serverTime }, { orderNo: 'OTHER' }, { storeId: '12' }, { serverTime: '' }]
    for (const [index, patch] of invalid.entries()) {
      if (index) { await wrapper.get('.pickup-refresh').trigger('tap'); await flushPromises() }
      await respond(index, { ...credential, ...patch })
      expect(wrapper.find('.pickup-code').exists()).toBe(false)
      expect(canvas.draws()).toBe(0)
    }
    events.unload()
    wrapper.unmount()
  })

  it('微信运行时缺少 TextEncoder 时可生成相同矩阵，超限不截断', () => {
    const expected = buildQrMatrix(credential.credentialToken)
    vi.stubGlobal('TextEncoder', undefined)
    expect(buildQrMatrix(credential.credentialToken)).toEqual(expected)
    expect(() => buildQrMatrix('a'.repeat(272))).toThrow(RangeError)
  })
})
