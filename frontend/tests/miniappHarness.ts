import { h } from 'vue'
import { mount } from '@vue/test-utils'
import { vi } from 'vitest'
import Discover from '../apps/miniapp/src/pages/discover/index.vue'
import Detail from '../apps/miniapp/src/pages/product/detail.vue'

const hooks = vi.hoisted(() => ({
  load: (_params: { id?: string }) => {}, show: () => {}, bottom: () => {}, unload: () => {},
}))
vi.mock('@dcloudio/uni-app', () => ({
  onLoad: (fn: typeof hooks.load) => { hooks.load = fn },
  onShow: (fn: typeof hooks.show) => { hooks.show = fn },
  onReachBottom: (fn: typeof hooks.bottom) => { hooks.bottom = fn },
  onUnload: (fn: typeof hooks.unload) => { hooks.unload = fn },
}))

export interface UniRequest {
  url: string
  method: string
  header: Record<string, string>
  data?: string
  success: (res: { statusCode: number; data: unknown }) => void
  fail: (error: { errMsg: string }) => void
}
export function mountDiscovery(request: (req: UniRequest) => void) {
  const storage = new Map<string, unknown>()
  const uni = {
    request,
    getStorageSync: (key: string) => storage.get(key),
    setStorageSync: (key: string, data: unknown) => storage.set(key, data),
    removeStorageSync: (key: string) => storage.delete(key),
    getStorageInfoSync: () => ({ keys: [...storage.keys()] }),
    showToast: vi.fn(), pageScrollTo: vi.fn(), navigateTo: vi.fn(),
  }
  vi.stubGlobal('uni', uni)
  const list = mount(Discover, {
    global: { components: { picker: { render() { return h('picker', this.$slots.default?.()) } } } },
  })
  const events = { ...hooks }
  events.load({})
  events.show()
  function detail() {
    const { url } = uni.navigateTo.mock.lastCall![0]
    if (!url.startsWith('/pages/product/detail?id=')) throw new Error('未跳转到商品详情')
    const page = mount(Detail)
    hooks.load({ id: decodeURIComponent(url.split('=')[1]) })
    return page
  }
  return { list, events, uni, detail, storage }
}
