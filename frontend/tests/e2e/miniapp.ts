import { expect, vi } from 'vitest'
import { miniappApi } from '../../apps/miniapp/src/api/uniClient'
import { mountDiscovery } from '../miniappHarness'
import { nodeHttpFetch, type E2eHarness } from './harness'

// Only adapt the host APIs: the pages, generated client, HTTP service and DB are real.
export async function smokeDiscovery(harness: E2eHarness) {
  const { list, uni, events, detail } = mountDiscovery(async req => {
    const url = new URL(req.url)
    try {
      const result = await nodeHttpFetch(harness.env.apiUrl + url.pathname + url.search, {
        method: req.method, headers: req.header, body: req.data,
      })
      req.success({ statusCode: result.status, data: await result.text() })
    } catch (err) {
      req.fail({ errMsg: String(err) })
    }
  })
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
