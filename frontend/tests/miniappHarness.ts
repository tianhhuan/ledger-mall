import { h, type Component } from 'vue'
import { mount } from '@vue/test-utils'
import { vi } from 'vitest'
import Discover from '../apps/miniapp/src/pages/discover/index.vue'
import Detail from '../apps/miniapp/src/pages/product/detail.vue'

const hooks = vi.hoisted(() => ({
  load: (_params: Record<string, string>) => {}, show: () => {}, hide: () => {}, bottom: () => {}, unload: () => {},
  share: () => ({}),
}))
vi.mock('@dcloudio/uni-app', () => ({
  onLoad: (fn: typeof hooks.load) => { hooks.load = fn },
  onShow: (fn: typeof hooks.show) => { hooks.show = fn },
  onHide: (fn: typeof hooks.hide) => { hooks.hide = fn },
  onReachBottom: (fn: typeof hooks.bottom) => { hooks.bottom = fn },
  onUnload: (fn: typeof hooks.unload) => { hooks.unload = fn },
  onShareAppMessage: (fn: typeof hooks.share) => { hooks.share = fn },
}))

export interface UniRequest {
  url: string
  method: string
  header: Record<string, string>
  data?: string | ArrayBuffer
  success: (res: { statusCode: number; data: unknown }) => void
  fail: (error: { errMsg: string }) => void
}
export function installUni(request: (req: UniRequest) => void) {
  const storage = new Map<string, unknown>()
  const uni = {
    request,
    getStorageSync: (key: string) => storage.get(key),
    setStorageSync: (key: string, data: unknown) => storage.set(key, data),
    removeStorageSync: (key: string) => storage.delete(key),
    getStorageInfoSync: () => ({ keys: [...storage.keys()] }),
    showToast: vi.fn(), pageScrollTo: vi.fn(), navigateTo: vi.fn(), navigateBack: vi.fn(), switchTab: vi.fn(), redirectTo: vi.fn(),
    setClipboardData: vi.fn((opts?: { success?: () => void }) => { opts?.success?.() }),
  }
  vi.stubGlobal('uni', uni)
  return { uni, storage }
}

export function mountPage(component: Component, query: Record<string, string> = {}) {
  hooks.load = () => {}
  hooks.show = () => {}
  hooks.hide = () => {}
  hooks.unload = () => {}
  hooks.bottom = () => {}
  hooks.share = () => ({})
  const wrapper = mount(component, {
    global: { components: { picker: { render() { return h('picker', this.$slots.default?.()) } } } },
  })
  const events = { ...hooks, shareMessage: () => hooks.share() }
  events.load(query)
  events.show()
  return { wrapper, events }
}

export function mountDiscovery(request: (req: UniRequest) => void) {
  const { uni, storage } = installUni(request)
  const { wrapper: list, events } = mountPage(Discover)
  function detail() {
    const { url } = uni.navigateTo.mock.lastCall![0]
    if (!url.startsWith('/pages/product/detail?id=')) throw new Error('未跳转到商品详情')
    return mountPage(Detail, { id: decodeURIComponent(url.split('=')[1]) }).wrapper
  }
  return { list, events, uni, detail, storage }
}
