import { expect, vi } from 'vitest'
import { miniappApi } from '../../apps/miniapp/src/api/uniClient'
import { installUni, mountDiscovery, mountPage, type UniRequest } from '../miniappHarness'
import Checkout from '../../apps/miniapp/src/pages/checkout/index.vue'
import Addresses from '../../apps/miniapp/src/pages/member/addresses.vue'
import Coupons from '../../apps/miniapp/src/pages/member/coupons.vue'
import { formatCents } from '@ledgermall/api'
import { nodeHttpFetch, type E2eHarness } from './harness'

// Only adapt the host APIs: the pages, generated client, HTTP service and DB are real.
function transport(harness: E2eHarness) {
  return async (req: UniRequest) => {
    const url = new URL(req.url)
    try {
      const result = await nodeHttpFetch(harness.env.apiUrl + url.pathname + url.search, {
        method: req.method, headers: req.header, body: req.data,
      })
      req.success({ statusCode: result.status, data: await result.text() })
    } catch (err) {
      req.fail({ errMsg: String(err) })
    }
  }
}

export async function smokeMemberCheckout(harness: E2eHarness, skuId: string, templateId: string, discount: number) {
  const { uni } = installUni(transport(harness))
  const token = harness.storage.getItem('lm_member_access_token')
  if (!token) throw new Error('Missing member session')
  miniappApi.tokenStore.setSession({ accessToken: token })
  const { wrapper, events } = mountPage(Checkout, { skuId, quantity: '1' })
  try {
    await harness.waitUntil(() => wrapper.find('.shipping').exists(), 'miniapp initial preview')
    await wrapper.get('.addresses').trigger('tap')
    const book = mountPage(Addresses, { select: '1' }).wrapper
    await harness.waitUntil(() => book.find('.primary').exists() && !book.get('.primary').attributes('disabled') && book.text().includes('默认'), 'miniapp address book')
    await book.get('.primary').trigger('tap')
    await book.findAll('input')[0]!.setValue('小程序会员')
    await book.findAll('input')[1]!.setValue('13900001111')
    for (const picker of book.findAll('picker')) {
      picker.element.dispatchEvent(new CustomEvent('change', { detail: { value: '0' } }))
    }
    await book.findAll('input')[2]!.setValue('小程序测试路 22 号')
    await book.get('.primary').trigger('tap')
    await harness.waitUntil(() => uni.navigateBack.mock.calls.length === 1 || book.find('.error').exists() || uni.showToast.mock.calls.length > 0, 'miniapp new address')
    expect(uni.navigateBack, book.find('.error').exists() ? book.get('.error').text() : uni.showToast.mock.lastCall?.[0]?.title).toHaveBeenCalledOnce()
    book.unmount()
    await events.show()
    expect(wrapper.text()).toContain('小程序测试路 22 号')
    await wrapper.get('.coupons').trigger('tap')
    const coupons = mountPage(Coupons, { select: '1' }).wrapper
    const selector = `[data-template="${templateId}"] .claim`
    await harness.waitUntil(() => coupons.find(selector).exists(), 'miniapp coupon center')
    await coupons.get(selector).trigger('tap')
    await harness.waitUntil(() => coupons.text().includes('用于结算'), 'miniapp claim coupon')
    await coupons.findAll('button').find(b => b.text() === '用于结算')!.trigger('tap')
    expect(uni.navigateBack).toHaveBeenCalledTimes(2)
    coupons.unmount()
    await events.show()
    const address = (await miniappApi.listAddresses()).items.find(a => a.detailAddress === '小程序测试路 22 号')!
    const coupon = (await miniappApi.coupons()).items.find(c => c.templateId === templateId)!
    const preview = await miniappApi.previewOrder({ items: [{ skuId, quantity: 1 }], addressId: address.id, couponNo: coupon.couponNo })
    expect(preview.totalDiscountCents).toBe(discount)
    expect(wrapper.get('.shipping').text()).toBe(`运费 ${formatCents(preview.shippingAmountCents)}`)
    expect(wrapper.get('.discount').text()).toBe(`优惠 ${formatCents(discount)}`)
    expect(wrapper.text()).toContain(`应付 ${formatCents(preview.payAmountCents)}`)
  } finally {
    events.unload()
    wrapper.unmount()
    vi.unstubAllGlobals()
  }
}

export async function smokeDiscovery(harness: E2eHarness) {
  const { list, uni, events, detail } = mountDiscovery(transport(harness))
  try {
    await harness.waitUntil(() => list.find('.card').exists(), 'miniapp guest catalog')
    await list.get('.query').setValue('耳机')
    await harness.waitUntil(() => list.text().includes('耳机') && list.find('.suggestion').exists(), 'miniapp suggestions')
    await list.get('.primary').trigger('tap')
    await harness.waitUntil(() => list.findAll('.card').length === 1 && list.get('.card').text().includes('耳机'), 'miniapp search')
    await list.get('.card').trigger('tap')
    const product = detail()
    await harness.waitUntil(() => product.find('.sku-chip').exists(), 'miniapp guest detail')
    const token = harness.storage.getItem('lm_member_access_token')
    if (!token) throw new Error('Missing registered test member')
    miniappApi.tokenStore.setSession({ accessToken: token })
    const choices = product.findAll('.sku-chip')
    const selected = choices[choices.length - 1]!
    await selected.trigger('tap')
    await product.get('.btn-secondary').trigger('tap')
    await harness.waitUntil(() => uni.showToast.mock.calls.length > 0, 'miniapp cart response')
    expect(uni.showToast).toHaveBeenCalledWith(expect.objectContaining({ icon: 'success' }))
    const cart = await miniappApi.getCart()
    expect(cart.items).toHaveLength(1)
    expect(selected.text()).toContain(cart.items[0]!.skuName)
    expect(cart.items[0]!.quantity).toBe(1)
    expect((await miniappApi.removeCartItem(cart.items[0]!.skuId)).items).toHaveLength(0)
    product.unmount()
    events.show()
    expect(list.get('.card').text()).toContain('耳机')
    expect(uni.pageScrollTo).toHaveBeenCalledTimes(1)
  } finally {
    events.unload()
    list.unmount()
    vi.unstubAllGlobals()
  }
}
