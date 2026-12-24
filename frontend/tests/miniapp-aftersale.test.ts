import { flushPromises } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { miniappApi as api } from '../apps/miniapp/src/api/uniClient'
import { installUni, mountPage, type UniRequest } from './miniappHarness'
import Detail from '../apps/miniapp/src/pages/orders/detail.vue'
import Reviews from '../apps/miniapp/src/pages/member/reviews.vue'

const orderBase = {
  orderNo: 'ORD-1', status: 'SHIPPED', payableAmountCents: 2000, createdAt: '2026-12-24T00:00:00.000Z',
  receiverName: '张三', receiverMobile: '13900001111', receiverAddress: '测试路 1 号',
}
const itemA = {
  id: '11', spuTitle: '蓝牙耳机', skuName: '黑色', quantity: 2, refundedQty: 0, shippedQty: 2,
  payableAmountCents: 1000, createdAt: '2026-12-24T00:00:00.000Z',
}
const itemB = {
  id: '12', spuTitle: '蓝牙音箱', skuName: '白色', quantity: 1, refundedQty: 0, shippedQty: 1,
  payableAmountCents: 1000, createdAt: '2026-12-24T00:00:00.000Z',
}
const afterSaleBase = {
  afterSaleNo: 'AS-1', orderNo: 'ORD-1', afterSaleType: 'RETURN_REFUND', status: 'WAIT_BUYER_RETURN',
  reasonCode: 'QUALITY_ISSUE', refundBuyerCents: 1000, evidenceUrls: ['https://cdn.example/proof.png'],
  refundedAt: null, refundFailedReason: null, returnCarrierCode: null, returnTrackingNo: null,
  createdAt: '2026-12-24T00:00:00.000Z', updatedAt: '2026-12-24T00:00:00.000Z',
}
const reviewB = {
  id: '2', reviewNo: 'RV-2', orderItemId: '12', skuName: '白色', spuTitle: '蓝牙音箱', rating: 5,
  content: '已评价音箱', images: [], isAnonymous: false, status: 'PUBLISHED', merchantReply: null,
  createdAt: '2026-12-24T00:00:00.000Z', updatedAt: '2026-12-24T00:00:00.000Z',
}
const PNG = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13])

type Match = string | ((url: URL, req: UniRequest) => boolean)
function setup() {
  const requests: UniRequest[] = []
  const { uni } = installUni(r => requests.push(r))
  api.tokenStore.setSession({ accessToken: 'member-a' })
  function match(req: UniRequest, matcher: Match) {
    const url = new URL(req.url)
    return typeof matcher === 'string'
      ? url.pathname.endsWith(matcher)
      : matcher(url, req)
  }
  async function waitRequest(matcher: Match, method?: string) {
    for (let i = 0; i < 30; i++) {
      await flushPromises()
      const found = requests.find(r => match(r, matcher) && (!method || r.method === method))
      if (found) return found
    }
    throw new Error(`未收到请求 ${String(matcher)}`)
  }
  async function respond(matcher: Match, data: unknown, statusCode = 200, method?: string) {
    const req = await waitRequest(matcher, method)
    requests.splice(requests.indexOf(req), 1)
    req.success({ statusCode, data })
    await flushPromises()
    return req
  }
  async function initial(options: { order?: Record<string, unknown>; shipments?: unknown[]; afterSales?: unknown[]; reviews?: unknown[] } = {}) {
    await respond('/orders/ORD-1', { order: { ...orderBase, ...(options.order ?? {}) }, items: [itemA, itemB], promoAllocations: [] })
    await respond('/shipments', { items: options.shipments ?? [] })
    await respond(url => url.pathname.endsWith('/after-sales'), { items: options.afterSales ?? [] })
    await respond('/reviews/me', { items: options.reviews ?? [], total: options.reviews?.length ?? 0, page: 1, pageSize: 50 })
  }
  return { uni, requests, respond, initial }
}
afterEach(() => vi.unstubAllGlobals())

describe('小程序订单履约、售后与评价', () => {
  it('多包裹正确关联订单行，并可按包裹查询轨迹', async () => {
    const { respond, initial } = setup()
    const shipments = [
      { shipment: { shipmentNo: 'S1', carrierName: '顺丰', carrierCode: 'SF', trackingNo: 'T1', status: 'SHIPPED', shippedAt: orderBase.createdAt }, items: [{ id: '1', orderItemId: '11', quantity: 1 }] },
      { shipment: { shipmentNo: 'S2', carrierName: '圆通', carrierCode: 'YT', trackingNo: 'T2', status: 'SHIPPED', shippedAt: orderBase.createdAt }, items: [{ id: '2', orderItemId: '12', quantity: 1 }] },
    ]
    const { wrapper, events } = mountPage(Detail, { orderNo: 'ORD-1' })
    await initial({ shipments })
    const parcels = wrapper.findAll('.shipment')
    expect(parcels).toHaveLength(2)
    expect(parcels[0]!.text()).toContain('蓝牙耳机')
    expect(parcels[0]!.text()).not.toContain('蓝牙音箱')
    expect(parcels[1]!.text()).toContain('蓝牙音箱')
    await parcels[0]!.get('.track-btn').trigger('tap')
    await respond(u => u.pathname === '/api/v1/mall/orders/ORD-1/shipments/S1/tracks', {
      shipmentNo: 'S1', orderNo: 'ORD-1', carrierCode: 'SF', carrierName: '顺丰', trackingNo: 'T1',
      shipmentStatus: 'DELIVERED', trackingState: 'DELIVERED', delivered: true, cacheHit: false,
      cacheKey: 'k', tracks: [{ occurredAt: '2026-12-24T02:00:00.000Z', context: '已签收', statusCode: 'DELIVERED' }],
    })
    await flushPromises()
    expect(wrapper.get('.shipment .tracks').text()).toContain('已签收')
    expect(wrapper.get('.shipment .status-small').text()).toBe('DELIVERED')
    events.unload()
    wrapper.unmount()
  })

  it('上传凭证失败不落入列表，成功后提交售后且重复点击只提交一次、不推导金额', async () => {
    const { uni, requests, respond, initial } = setup()
    Object.assign(uni, {
      chooseImage: (opts: { success: (r: { tempFilePaths: string[]; tempFiles: Array<{ path: string; name: string }> }) => void }) =>
        opts.success({ tempFilePaths: ['/tmp/proof.png'], tempFiles: [{ path: '/tmp/proof.png', name: 'proof.png' }] }),
      getFileSystemManager: () => ({
        readFile: (opts: { success: (r: { data: ArrayBuffer }) => void }) =>
          opts.success({ data: PNG.buffer.slice(0) }),
      }),
      showToast: vi.fn(),
    })
    const { wrapper, events } = mountPage(Detail, { orderNo: 'ORD-1' })
    await initial({ order: { status: 'PAID' } })
    await wrapper.get('.apply-open').trigger('tap')
    await wrapper.get('.apply-qty').setValue('1')
    await wrapper.get('.evidence-pick').trigger('tap')
    const failedUpload = await respond('/media/stream-upload', { message: '模拟上传失败' }, 500, 'POST')
    expect(failedUpload.header['Content-Type']).toBe('image/png')
    expect(wrapper.find('.evidence-item').exists()).toBe(false)
    expect(wrapper.text()).toContain('上传失败')
    await wrapper.get('.evidence-pick').trigger('tap')
    await respond('/media/stream-upload', {
      id: '1', assetNo: 'A1', ownerType: 'MEMBER', ownerId: '1', objectKey: 'k', fileName: 'proof.png',
      contentType: 'image/png', sizeBytes: 12, url: 'https://cdn.example/proof.png', storageProvider: 'IN_MEMORY',
      status: 'ACTIVE', createdAt: orderBase.createdAt,
    }, 201, 'POST')
    expect(wrapper.findAll('.evidence-item')).toHaveLength(1)
    await wrapper.get('.apply-submit').trigger('tap')
    await wrapper.get('.apply-submit').trigger('tap')
    const applyReq = await respond('/after-sales', {
      afterSale: { ...afterSaleBase, status: 'MERCHANT_REVIEWING' }, items: [], logs: [], idempotentReplay: false,
    }, 201, 'POST')
    const body = JSON.parse(applyReq.data!)
    expect(body.items).toEqual([{ orderItemId: '11', quantity: 1 }])
    expect(body.evidenceUrls).toEqual(['https://cdn.example/proof.png'])
    expect(body.refundShippingCents).toBe(0)
    expect(body).not.toHaveProperty('refundBuyerCents')
    expect(body).not.toHaveProperty('refundGoodsCents')
    expect(applyReq.header['Idempotency-Key'] ?? applyReq.header['idempotency-key']).toBeUndefined()
    expect(requests.filter(r => r.method === 'POST' && new URL(r.url).pathname.endsWith('/after-sales'))).toHaveLength(0)
    await initial({ order: { status: 'PAID' }, afterSales: [{ ...afterSaleBase, status: 'MERCHANT_REVIEWING' }] })
    await flushPromises()
    expect(wrapper.text()).toContain('AS-1')
    events.unload()
    wrapper.unmount()
  })

  it('撤销售后、查看进度并回填退货物流后刷新状态', async () => {
    const { respond, initial } = setup()
    const cancelable = { ...afterSaleBase, afterSaleNo: 'AS-1', status: 'MERCHANT_REVIEWING', afterSaleType: 'REFUND_ONLY' }
    const returnable = { ...afterSaleBase, afterSaleNo: 'AS-2', status: 'WAIT_BUYER_RETURN' }
    const { wrapper, events } = mountPage(Detail, { orderNo: 'ORD-1' })
    await initial({ afterSales: [cancelable, returnable] })
    await wrapper.get('[data-after-sale="AS-1"] .cancel-btn').trigger('tap')
    await respond('/after-sales/AS-1/cancel', { afterSale: { ...cancelable, status: 'CANCELLED' }, items: [], logs: [] }, 200, 'POST')
    await initial({ afterSales: [{ ...cancelable, status: 'CANCELLED' }, returnable] })
    expect(wrapper.get('[data-after-sale="AS-1"]').text()).toContain('CANCELLED')
    expect(wrapper.find('[data-after-sale="AS-1"] .cancel-btn').exists()).toBe(false)
    await wrapper.get('[data-after-sale="AS-2"] .return-btn').trigger('tap')
    await wrapper.get('.return-tracking').setValue('SF-RET-001')
    await wrapper.get('.return-submit').trigger('tap')
    await respond('/after-sales/AS-2/return-shipment', {
      afterSale: { ...returnable, status: 'BUYER_RETURNED', returnCarrierCode: 'SF', returnTrackingNo: 'SF-RET-001' }, items: [], logs: [],
    }, 200, 'POST')
    await initial({ afterSales: [{ ...cancelable, status: 'CANCELLED' }, { ...returnable, status: 'BUYER_RETURNED', returnCarrierCode: 'SF', returnTrackingNo: 'SF-RET-001' }] })
    expect(wrapper.get('[data-after-sale="AS-2"]').text()).toContain('SF-RET-001')
    await wrapper.get('[data-after-sale="AS-2"] .as-detail-btn').trigger('tap')
    await respond('/after-sales/AS-2', {
      afterSale: { ...returnable, status: 'REFUNDED', refundedAt: '2026-12-24T03:00:00.000Z', refundNo: 'RF-1' },
      items: [], logs: [{ id: '1', action: 'REFUND', toStatus: 'REFUNDED', createdAt: '2026-12-24T03:00:00.000Z' }],
    })
    await flushPromises()
    expect(wrapper.get('.drawer').text()).toContain('退款完成')
    expect(wrapper.get('.drawer').text()).toContain('REFUND')
    events.unload()
    wrapper.unmount()
  })

  it('已完成订单按行评价、重复点击仅提交一次并同步我的评价', async () => {
    const { respond, initial } = setup()
    const { wrapper, events } = mountPage(Detail, { orderNo: 'ORD-1' })
    await initial({ order: { status: 'COMPLETED' }, reviews: [reviewB] })
    expect(wrapper.findAll('.review-open')).toHaveLength(1)
    expect(wrapper.text()).toContain('已评价')
    await wrapper.get('.review-open').trigger('tap')
    await wrapper.get('.review-content').setValue('佩戴舒适，音质好')
    await wrapper.get('.review-submit').trigger('tap')
    await wrapper.get('.review-submit').trigger('tap')
    const req = await respond('/orders/ORD-1/reviews', {
      ...reviewB, id: '1', reviewNo: 'RV-1', orderItemId: '11', content: '佩戴舒适，音质好',
    }, 201, 'POST')
    expect(JSON.parse(req.data!)).toMatchObject({ orderItemId: '11', rating: 5, content: '佩戴舒适，音质好', isAnonymous: false })
    await initial({ order: { status: 'COMPLETED' }, reviews: [reviewB, { ...reviewB, id: '1', reviewNo: 'RV-1', orderItemId: '11', content: '佩戴舒适，音质好' }] })
    expect(wrapper.text()).toContain('佩戴舒适，音质好')
    expect(wrapper.find('.review-open').exists()).toBe(false)
    events.unload()
    wrapper.unmount()
  })

  it('他人订单不可读且错误不泄露订单内容', async () => {
    const { respond, requests } = setup()
    const { wrapper, events } = mountPage(Detail, { orderNo: 'ORD-1' })
    await respond('/orders/ORD-1', { message: '订单不存在' }, 404)
    await flushPromises()
    expect(wrapper.text()).toContain('订单不存在')
    expect(wrapper.find('.shipment').exists()).toBe(false)
    expect(wrapper.find('.after-sale').exists()).toBe(false)
    for (const req of requests.splice(0)) req.success({ statusCode: 404, data: { message: '订单不存在' } })
    events.unload()
    wrapper.unmount()
  })

  it('我的评价页展示评分内容与商家回复', async () => {
    const { respond } = setup()
    const { wrapper, events } = mountPage(Reviews)
    await respond('/reviews/me', { items: [{ ...reviewB, merchantReply: '感谢支持' }], total: 1, page: 1, pageSize: 20 })
    expect(wrapper.text()).toContain('蓝牙音箱')
    expect(wrapper.text()).toContain('已评价音箱')
    expect(wrapper.text()).toContain('感谢支持')
    events.unload()
    wrapper.unmount()
  })
})
