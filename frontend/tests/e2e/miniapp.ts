import { expect, vi } from 'vitest'
import { miniappApi } from '../../apps/miniapp/src/api/uniClient'
import { installUni, mountDiscovery, mountPage, type UniRequest } from '../miniappHarness'
import Checkout from '../../apps/miniapp/src/pages/checkout/index.vue'
import Index from '../../apps/miniapp/src/pages/index/index.vue'
import ShopPage from '../../apps/miniapp/src/pages/shop/index.vue'
import Articles from '../../apps/miniapp/src/pages/articles/index.vue'
import Addresses from '../../apps/miniapp/src/pages/member/addresses.vue'
import Coupons from '../../apps/miniapp/src/pages/member/coupons.vue'
import OrderDetail from '../../apps/miniapp/src/pages/orders/detail.vue'
import { formatCents } from '@ledgermall/api'
import { nodeHttpFetch, type E2eHarness } from './harness'
import { capturePickupCanvas } from '../pickupCanvas'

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

export async function smokeArticles(harness: E2eHarness, id: string, spuId: string) {
  const { uni } = installUni(transport(harness))
  const page = mountPage(Articles, { kind: 'NOTICE' })
  try {
    await harness.waitUntil(() => page.wrapper.text().includes('G2 新品'), 'miniapp notice list')
    await page.wrapper.get('.row').trigger('tap')
    expect(uni.navigateTo).toHaveBeenCalledWith({ url: `/pages/articles/index?id=${id}&kind=NOTICE` })
    const detail = mountPage(Articles, { id, kind: 'NOTICE' })
    await harness.waitUntil(() => detail.wrapper.find('.product').exists(), 'miniapp article detail')
    expect(detail.wrapper.text()).toContain('新品上市')
    await detail.wrapper.get('.product').trigger('tap')
    expect(uni.navigateTo).toHaveBeenLastCalledWith({ url: `/pages/product/detail?id=${spuId}` })
    detail.events.hide()
    await vi.waitFor(() => expect(detail.wrapper.text()).not.toContain('新品上市'))
    detail.wrapper.unmount()
  } finally {
    page.wrapper.unmount()
    vi.unstubAllGlobals()
  }
}

export async function smokeHomeLayout(harness: E2eHarness, couponName: string) {
  const { uni } = installUni(transport(harness))
  const token = harness.storage.getItem('lm_member_access_token')
  if (token) miniappApi.tokenStore.setSession({ accessToken: token })
  const { wrapper, events } = mountPage(Index)
  try {
    await harness.waitUntil(() => wrapper.find('[data-testid="mini-layout-nav-0"]').exists(), 'miniapp home layout nav')
    await harness.waitUntil(() => wrapper.text().includes('库存'), 'miniapp layout live product stock')
    expect(wrapper.text()).toContain(couponName)
    await wrapper.get('[data-testid="mini-layout-nav-0"]').trigger('tap')
    expect(uni.navigateTo).toHaveBeenCalledWith({ url: '/pages/member/coupons' })
  } finally {
    events.unload()
    wrapper.unmount()
    vi.unstubAllGlobals()
  }
}

export async function smokeShopLayout(harness: E2eHarness, merchantId: string, shopCategoryId: string) {
  const { uni } = installUni(transport(harness))
  const token = harness.storage.getItem('lm_member_access_token')
  if (token) miniappApi.tokenStore.setSession({ accessToken: token })
  const { wrapper, events } = mountPage(ShopPage, { merchantId })
  try {
    await harness.waitUntil(
      () => wrapper.find('[data-testid="mini-shop-nav-0"]').exists(),
      'miniapp shop layout nav',
    )
    await harness.waitUntil(() => wrapper.text().includes('库存'), 'miniapp shop layout live stock')
    // Category nav entry routes back into the shop page with the shop-category filter
    await wrapper.get('[data-testid="mini-shop-nav-0"]').trigger('tap')
    expect(uni.redirectTo).toHaveBeenCalledWith({
      url: `/pages/shop/index?merchantId=${merchantId}&categoryId=${shopCategoryId}`,
    })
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

export async function smokePickupCredential(harness: E2eHarness, orderNo: string) {
  const { uni } = installUni(transport(harness))
  const canvas = capturePickupCanvas(uni)
  const token = harness.storage.getItem('lm_member_access_token')
  if (!token) throw new Error('Missing member session')
  miniappApi.tokenStore.setSession({ accessToken: token })
  const { wrapper, events } = mountPage(OrderDetail, { orderNo })
  try {
    await harness.waitUntil(() => canvas.draws() === 1, 'miniapp pickup QR drawn')
    const first = canvas.decode()
    if (!first) throw new Error('Initial pickup QR could not be decoded')
    await wrapper.get('.pickup-refresh').trigger('tap')
    await harness.waitUntil(() => canvas.draws() === 2, 'miniapp pickup QR rotated')
    const current = canvas.decode()
    const shortCode = wrapper.get('.pickup-code').text().match(/\d{6}/)?.[0]
    if (!current || current === first || !shortCode) throw new Error('Pickup rotation failed')
    expect(wrapper.find('[data-testid="mini-pickup-countdown"]').exists()).toBe(true)
    return { first, current, shortCode }
  } finally {
    events.unload()
    wrapper.unmount()
    vi.unstubAllGlobals()
  }
}

export async function smokeMemberOrderJourney(harness: E2eHarness, orderNo: string, trackingNo?: string) {
  const { uni } = installUni(transport(harness))
  const token = harness.storage.getItem('lm_member_access_token')
  if (!token) throw new Error('Missing member session')
  miniappApi.tokenStore.setSession({ accessToken: token })
  Object.assign(uni, {
    chooseImage: (opts: { success: (r: { tempFilePaths: string[]; tempFiles: Array<{ path: string; name: string }> }) => void }) =>
      opts.success({ tempFilePaths: ['/tmp/proof.png'], tempFiles: [{ path: '/tmp/proof.png', name: 'proof.png' }] }),
    getFileSystemManager: () => ({
      readFile: (opts: { success: (r: { data: ArrayBuffer }) => void }) =>
        opts.success({ data: new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13]).buffer }),
    }),
  })
  const { wrapper, events } = mountPage(OrderDetail, { orderNo })
  try {
    await harness.waitUntil(() => wrapper.find('.item-row').exists() && wrapper.find('.shipment').exists(), 'miniapp order detail')
    if (trackingNo) expect(wrapper.text()).toContain(trackingNo)
    await wrapper.get('.shipment .track-btn').trigger('tap')
    await harness.waitUntil(() => wrapper.find('.tracks').exists(), 'miniapp shipment tracks')
    await wrapper.get('.apply-open').trigger('tap')
    await harness.waitUntil(() => wrapper.find('.apply-qty').exists(), 'miniapp apply after-sale form')
    await wrapper.findAll('.apply-qty')[0]!.setValue('1')
    await wrapper.get('.evidence-pick').trigger('tap')
    await harness.waitUntil(() => wrapper.find('.evidence-item').exists(), 'miniapp evidence uploaded')
    await wrapper.get('.apply-submit').trigger('tap')
    await harness.waitUntil(() => wrapper.findAll('.after-sale').length > 0, 'miniapp after-sale created')
    const created = wrapper.findAll('.after-sale')[0]!
    await created.get('.cancel-btn').trigger('tap')
    await harness.waitUntil(() => wrapper.findAll('.after-sale')[0]?.text().includes('CANCELLED') ?? false, 'miniapp after-sale cancelled')
    await harness.waitUntil(() => wrapper.find('.review-open').exists(), 'miniapp review action')
    await wrapper.get('.review-open').trigger('tap')
    await wrapper.get('.review-content').setValue('小程序真实全栈评价')
    await wrapper.get('.review-submit').trigger('tap')
    await harness.waitUntil(() => wrapper.find('.mine-review').exists() && wrapper.text().includes('小程序真实全栈评价'), 'miniapp review submitted')
  } finally {
    events.unload()
    wrapper.unmount()
    vi.unstubAllGlobals()
  }
}
