import 'whatwg-fetch'
import {
  createRealmClient,
  createRealmTokenStore,
  unwrapData,
  type B2b2cComponents,
  type B2b2cPaths,
  type RealmTokenStore,
  type StorageLike,
} from '@ledgermall/api'

export type { B2b2cComponents, B2b2cPaths }
export type SearchQuery = NonNullable<B2b2cPaths['/api/v1/mall/spus/search']['get']['parameters']['query']>

// openapi-fetch checks `instanceof FormData` even for JSON PUTs in WeChat.
if (typeof FormData === 'undefined') {
  Object.defineProperty(globalThis, 'FormData', {
    configurable: true,
    value: class {
      constructor() { throw new Error('请使用 uni.uploadFile 上传文件') }
    },
  })
}

function createUniStorage(): StorageLike {
  return {
    get length(): number {
      try {
        return uni.getStorageInfoSync().keys.length
      } catch {
        return 0
      }
    },
    key(index: number): string | null {
      try {
        return uni.getStorageInfoSync().keys[index] ?? null
      } catch {
        return null
      }
    },
    getItem(key: string): string | null {
      try {
        const val = uni.getStorageSync(key)
        return typeof val === 'string' && val.length > 0 ? val : null
      } catch {
        return null
      }
    },
    setItem(key: string, value: string): void {
      try {
        uni.setStorageSync(key, value)
      } catch {
        // ignore storage quota errors
      }
    },
    removeItem(key: string): void {
      try {
        uni.removeStorageSync(key)
      } catch {
        // ignore
      }
    },
  }
}

function normalizeHeaders(raw: HeadersInit | undefined): Record<string, string> {
  const result: Record<string, string> = {}
  if (!raw) {
    return result
  }
  if (typeof (raw as Headers).forEach === 'function' && !Array.isArray(raw)) {
    ;(raw as Headers).forEach((value, key) => {
      result[key] = value
    })
    return result
  }
  if (Array.isArray(raw)) {
    for (const [key, value] of raw) {
      result[key] = value
    }
    return result
  }
  for (const [key, value] of Object.entries(raw)) {
    if (value !== undefined) {
      result[key] = String(value)
    }
  }
  return result
}

export async function uniFetch(input: RequestInfo | URL, init?: RequestInit): Promise<Response> {
  let url = typeof input === 'string' ? input : 'url' in input ? input.url : input.toString()
  let method = init?.method ?? 'GET'
  let headers = normalizeHeaders(init?.headers)
  let body: string | undefined = typeof init?.body === 'string' ? init.body : undefined

  if (typeof Request !== 'undefined' && input instanceof Request) {
    url = input.url
    method = input.method
    headers = { ...normalizeHeaders(input.headers), ...headers }
    if (body === undefined && input.method !== 'GET' && input.method !== 'HEAD') {
      body = await input.clone().text()
    }
  }

  return new Promise<Response>((resolve, reject) => {
    uni.request({
      url,
      method: method.toUpperCase() as UniApp.RequestOptions['method'],
      header: headers,
      data: body,
      dataType: 'text',
      responseType: 'text',
      success(res) {
        const statusCode = res.statusCode ?? 200
        const rawText =
          typeof res.data === 'string'
            ? res.data
            : res.data !== undefined && res.data !== null
              ? JSON.stringify(res.data)
              : ''
        const headerEntries: Record<string, string> = {}
        const respHeaders = new Map<string, string>()
        if (res.header && typeof res.header === 'object') {
          for (const [k, v] of Object.entries(res.header)) {
            if (v !== undefined) {
              headerEntries[k] = String(v)
              respHeaders.set(k.toLowerCase(), String(v))
            }
          }
        }
        if (typeof Response === 'function') {
          resolve(
            new Response(statusCode === 204 || statusCode === 304 ? null : rawText, {
              status: statusCode,
              headers: headerEntries,
            }),
          )
          return
        }
        const fakeResponse = {
          ok: statusCode >= 200 && statusCode < 300,
          status: statusCode,
          statusText: String(statusCode),
          url,
          redirected: false,
          type: 'basic' as ResponseType,
          body: null,
          bodyUsed: false,
          headers: {
            get: (name: string) => respHeaders.get(name.toLowerCase()) ?? null,
            has: (name: string) => respHeaders.has(name.toLowerCase()),
            forEach: (cb: (value: string, key: string) => void) => {
              respHeaders.forEach((v, k) => cb(v, k))
            },
          },
          async text() {
            return rawText
          },
          async json() {
            return rawText ? JSON.parse(rawText) : null
          },
          clone() {
            return fakeResponse
          },
        }
        resolve(fakeResponse as unknown as Response)
      },
      fail(err) {
        reject(new Error(err.errMsg || 'uni.request failed'))
      },
    })
  })
}

export interface CreateMiniappClientOptions {
  baseUrl?: string
  tenantId?: string
  tokenStore?: RealmTokenStore
  onUnauthorized?: () => void
}

type OrderPreviewBody = NonNullable<
  B2b2cPaths['/api/v1/mall/orders/preview']['post']['requestBody']
>['content']['application/json']

type CreateOrderBody = NonNullable<
  B2b2cPaths['/api/v1/mall/orders']['post']['requestBody']
>['content']['application/json']

type QuickBindBody = NonNullable<
  B2b2cPaths['/api/v1/mall/auth/wechat/quick-bind']['post']['requestBody']
>['content']['application/json']

export function createMiniappClient(options: CreateMiniappClientOptions = {}) {
  const baseUrl =
    options.baseUrl ??
    ((import.meta as unknown as { env?: Record<string, string> }).env?.VITE_API_BASE_URL ||
      'http://127.0.0.1:8080')
  const tenantId = options.tenantId ?? 'default'
  const tokenStore = options.tokenStore ?? createRealmTokenStore('member', createUniStorage())

  const client = createRealmClient<B2b2cPaths>({
    realm: 'member',
    baseUrl,
    tokenStore,
    fetch: uniFetch,
    onUnauthorized: options.onUnauthorized,
  })

  client.use({
    async onRequest({ request }) {
      if (!request.headers.has('X-Tenant-Id')) {
        request.headers.set('X-Tenant-Id', tenantId)
      }
      return request
    },
    // Response middleware runs in reverse order. A stale 401 must not evict a new account.
    async onResponse({ request, response }) {
      const token = tokenStore.getAccessToken()
      if (response.status === 401 && token && request.headers.get('authorization') !== `Bearer ${token}`) {
        throw new Error('账号已切换，请重试')
      }
    },
  })

  return {
    tokenStore,
    tenantId,
    client,
    async currentMember() {
      return unwrapData(await client.GET('/api/v1/mall/members/me'))
    },
    async categories() {
      return unwrapData(await client.GET('/api/v1/mall/categories'))
    },
    async searchSpus(query: SearchQuery) {
      return unwrapData(await client.GET('/api/v1/mall/spus/search', { params: { query } }))
    },
    async suggestSpus(keyword: string) {
      return unwrapData(await client.GET('/api/v1/mall/spus/suggest', {
        params: { query: { keyword, limit: 6 } },
      }))
    },
    async loginWithWechatMiniapp(code: string) {
      return unwrapData(
        await client.POST('/api/v1/mall/auth/wechat/miniapp/login', {
          body: { code },
        }),
      )
    },
    async quickBindWechat(body: QuickBindBody) {
      return unwrapData(
        await client.POST('/api/v1/mall/auth/wechat/quick-bind', {
          body,
        }),
      )
    },
    async listOpsSlots(slotType?: 'BANNER' | 'KINGKONG' | 'FEATURED' | 'HOT_SEARCH') {
      return unwrapData(
        await client.GET('/api/v1/mall/ops/slots', {
          params: slotType ? { query: { slotType } } : undefined,
        }),
      )
    },
    async listSpus(query?: { page?: number; pageSize?: number; keyword?: string; categoryId?: string }) {
      return unwrapData(
        await client.GET('/api/v1/mall/spus', {
          params: query ? { query } : undefined,
        }),
      )
    },
    async getSpuDetail(id: string) {
      return unwrapData(
        await client.GET('/api/v1/mall/spus/{id}', {
          params: { path: { id } },
        }),
      )
    },
    async getCart() {
      return unwrapData(await client.GET('/api/v1/mall/cart'))
    },
    async upsertCartItem(skuId: string, quantity: number, selected = true) {
      return unwrapData(
        await client.PUT('/api/v1/mall/cart/items', {
          body: { skuId, quantity, selected },
        }),
      )
    },
    async removeCartItem(skuId: string) {
      return unwrapData(
        await client.DELETE('/api/v1/mall/cart/items/{skuId}', {
          params: { path: { skuId } },
        }),
      )
    },
    async listAddresses() {
      return unwrapData(await client.GET('/api/v1/mall/addresses'))
    },
    async regions() {
      return unwrapData(await client.GET('/api/v1/mall/regions/tree'))
    },
    async saveAddress(body: B2b2cComponents['schemas']['MallSaveMemberAddressRequest'], id?: string) {
      return id
        ? unwrapData(await client.PUT('/api/v1/mall/addresses/{id}', { params: { path: { id } }, body }))
        : unwrapData(await client.POST('/api/v1/mall/addresses', { body }))
    },
    async setDefault(id: string) {
      return unwrapData(await client.POST('/api/v1/mall/addresses/{id}/default', { params: { path: { id } } }))
    },
    async favorites(page: number) {
      return unwrapData(await client.GET('/api/v1/mall/favorites', { params: { query: { page, pageSize: 20 } } }))
    },
    async favorite(spuId: string, selected?: boolean) {
      const params = { path: { spuId } }
      if (selected === undefined) return unwrapData(await client.GET('/api/v1/mall/favorites/{spuId}', { params }))
      return selected
        ? unwrapData(await client.PUT('/api/v1/mall/favorites/{spuId}', { params }))
        : unwrapData(await client.DELETE('/api/v1/mall/favorites/{spuId}', { params }))
    },
    async templates(page: number) {
      return unwrapData(await client.GET('/api/v1/mall/coupons/templates', { params: { query: { page, pageSize: 20 } } }))
    },
    async coupons() {
      return unwrapData(await client.GET('/api/v1/mall/coupons/mine'))
    },
    async claim(templateId: string) {
      return unwrapData(await client.POST('/api/v1/mall/coupons/{templateId}/claim', { params: { path: { templateId } } }))
    },
    async logout() {
      return unwrapData(await client.POST('/api/v1/mall/auth/logout'))
    },
    async bindings() {
      return unwrapData(await client.GET('/api/v1/mall/members/me/oauth-bindings'))
    },
    async previewOrder(body: OrderPreviewBody) {
      return unwrapData(
        await client.POST('/api/v1/mall/orders/preview', {
          body,
        }),
      )
    },
    async createOrder(body: CreateOrderBody) {
      return unwrapData(
        await client.POST('/api/v1/mall/orders', {
          headers: { 'Idempotency-Key': body.idempotencyKey },
          body,
        }),
      )
    },
    async getPayOrder(payOrderNo: string) {
      return unwrapData(
        await client.GET('/api/v1/mall/pay-orders/{payOrderNo}', {
          params: { path: { payOrderNo } },
        }),
      )
    },
    async listOrders(
      query?: B2b2cPaths['/api/v1/mall/orders']['get']['parameters']['query'],
    ) {
      return unwrapData(
        await client.GET('/api/v1/mall/orders', {
          params: query ? { query } : undefined,
        }),
      )
    },
    async getOrderDetail(orderNo: string) {
      return unwrapData(
        await client.GET('/api/v1/mall/orders/{orderNo}', {
          params: { path: { orderNo } },
        }),
      )
    },
    async completeOrder(orderNo: string) {
      return unwrapData(
        await client.POST('/api/v1/mall/orders/{orderNo}/complete', {
          params: { path: { orderNo } },
        }),
      )
    },
  }
}

export const miniappApi = createMiniappClient()
