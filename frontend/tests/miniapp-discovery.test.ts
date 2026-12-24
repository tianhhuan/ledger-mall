import { flushPromises } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { miniappApi } from '../apps/miniapp/src/api/uniClient'
import { mountDiscovery, type UniRequest } from './miniappHarness'

function setup() {
  const requests: UniRequest[] = []
  const page = mountDiscovery(req => requests.push(req))
  async function next(path: string) {
    await flushPromises()
    const index = requests.findIndex(r => new URL(r.url).pathname.endsWith(path))
    if (index < 0) throw new Error(`未收到请求 ${path}`)
    return requests.splice(index, 1)[0]!
  }
  async function respond(req: UniRequest, data: unknown, statusCode = 200) {
    req.success({ statusCode, data })
    await flushPromises()
  }
  async function submit(word: string) {
    await page.list.get('.query').setValue(word)
    await page.list.get('.primary').trigger('tap')
    return next('/search')
  }
  return { ...page, requests, next, respond, submit }
}
function results(ids: string[], page = 1, total = ids.length) {
  return { items: ids.map(id => ({ id, title: id, minPriceCents: 123 })), page, total, pageSize: 20 }
}

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

describe('小程序商品发现', () => {
  it('忽略过期建议、过期搜索和失败响应，允许游客从热搜进入空结果', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    const { list, next, respond, submit, events } = setup()
    const initial = await next('/search')
    expect(initial.header.authorization).toBeUndefined()
    const hot = await next('/ops/slots')
    expect(hot.url).toContain('slotType=HOT_SEARCH')
    await respond(hot, { items: [{ title: '茶' }] })
    await list.get('.query').setValue('耳')
    await vi.advanceTimersByTimeAsync(230)
    const first = await next('/suggest')
    await list.get('.query').setValue('耳机')
    await vi.advanceTimersByTimeAsync(230)
    await respond(await next('/suggest'), { items: [{ spuId: '2', title: '耳机新款' }] })
    await respond(first, { items: [{ spuId: '1', title: '耳塞旧款' }] })
    expect(list.get('.suggestion').text()).toContain('耳机新款')
    const stale = await submit('耳机')
    await list.get('.chip').trigger('tap')
    const latest = await next('/search')
    expect(new URL(latest.url).searchParams.get('keyword')).toBe('茶')
    await respond(latest, results([]))
    await respond(stale, results(['旧商品']))
    await respond(initial, {}, 503)
    expect(list.text()).toContain('没有找到商品')
    expect(list.find('.suggestion').exists()).toBe(false)
    expect(list.find('.card').exists()).toBe(false)
    events.unload()
  })

  it('分类、分价筛选和排序跨页保留，失败重试同一页并去重，返回不重载或滚动', async () => {
    const { list, next, respond, events, uni, requests } = setup()
    await respond(await next('/categories'), { items: [{ id: '1', name: '数码', children: [{ id: '2', name: '耳机', children: [] }] }] })
    await respond(await next('/ops/slots'), { items: [] })
    await respond(await next('/search'), results([]))
    list.get('picker').element.dispatchEvent(new CustomEvent('change', { detail: { value: '2' } }))
    await respond(await next('/search'), results(['a']))
    await list.findAll('.sort')[4]!.trigger('tap')
    await respond(await next('/search'), results(['a']))
    await list.findAll('.amount')[0]!.setValue('1.005')
    await list.findAll('button')[1]!.trigger('tap')
    expect(uni.showToast).toHaveBeenCalledOnce()
    await list.get('.amount').setValue('1.05')
    await list.findAll('button')[1]!.trigger('tap')
    await respond(await next('/search'), results(['a', 'a'], 1, 22))
    events.bottom(); events.bottom()
    const second = await next('/search')
    expect(Object.fromEntries(new URL(second.url).searchParams)).toMatchObject({ categoryId: '2', page: '2', minPriceCents: '105', sort: 'PRICE_ASC' })
    expect(requests).toHaveLength(0)
    await respond(second, {}, 503)
    await list.findAll('button').at(-1)!.trigger('tap')
    const retry = await next('/search')
    expect(retry.url).toBe(second.url)
    await respond(retry, results(['a', 'b'], 2, 22))
    expect(list.findAll('.card')).toHaveLength(2)
    uni.pageScrollTo.mockClear()
    await list.get('.card').trigger('tap')
    expect(uni.navigateTo).toHaveBeenCalledWith({ url: '/pages/product/detail?id=a' })
    events.show(); events.bottom()
    await flushPromises()
    expect(uni.pageScrollTo).not.toHaveBeenCalled()
    expect(list.get('.category').text()).toContain('数码 / 耳机')
    expect(list.get('.active').text()).toBe('价格↑')
    expect(requests).toHaveLength(0)
  })

  it('游客与两名会员分开存储，身份响应乱序不串号，支持单删与清空', async () => {
    const { list, events, submit, next, respond, storage } = setup()
    await next('/search')
    await submit('游客词')
    function login(accessToken: string) {
      miniappApi.tokenStore.setSession({ accessToken })
      events.show()
      return next('/members/me')
    }
    const stale = await login('token-a')
    await respond(await login('token-b'), { id: '2' })
    await respond(stale, {}, 401)
    expect(miniappApi.tokenStore.getAccessToken()).toBe('token-b')
    await submit('乙一'); await submit('乙二'); await submit('乙二')
    expect(list.findAll('.delete')).toHaveLength(2)
    await list.get('.delete').trigger('tap')
    expect(storage.get('lm_search:default:member:2')).toEqual(['乙一'])
    await respond(await login('token-a'), { id: '1' })
    expect(list.find('.delete').exists()).toBe(false)
    await submit('甲')
    await list.get('.clear').trigger('tap')
    expect(storage.has('lm_search:default:member:1')).toBe(false)
    miniappApi.tokenStore.clear()
    events.show()
    await flushPromises()
    expect(list.get('.chip').text()).toContain('游客词')
    expect(storage.get('lm_search:default:member:2')).toEqual(['乙一'])
  })

  it('选择有货 SKU，拦截重复加购，并累加购物车已有数量', async () => {
    const { list, detail, next, respond, requests, uni } = setup()
    await respond(await next('/search'), results(['spu']))
    await list.get('.card').trigger('tap')
    const product = detail()
    await respond(await next('/spus/spu'), { spu: { title: '商品' }, skus: [0, 1, 2].map(id => ({
      id: String(id), skuName: '款式' + id, status: 'ACTIVE', availableQty: id * 3, salePriceCents: 500,
    })) })
    expect(product.get('.active').text()).toContain('款式1')
    await product.findAll('.sku-chip')[2]!.trigger('tap')
    miniappApi.tokenStore.setSession({ accessToken: 'token' })
    await product.get('.btn-secondary').trigger('tap')
    await product.get('.btn-secondary').trigger('tap')
    await respond(await next('/cart'), { items: [{ skuId: '2', quantity: 2, availableQty: 6 }] })
    const put = await next('/cart/items')
    expect(put.method).toBe('PUT')
    expect(JSON.parse(put.data!)).toEqual({ skuId: '2', quantity: 3, selected: true })
    await respond(put, { items: [] })
    expect(uni.showToast).toHaveBeenCalledOnce()
    expect(requests.filter(r => r.url.includes('/cart'))).toHaveLength(0)
  })
})
