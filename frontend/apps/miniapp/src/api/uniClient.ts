import 'whatwg-fetch'
import {
  createRealmClient,
  createRealmTokenStore,
  parseApiError,
  unwrapData,
  type B2b2cComponents,
  type B2b2cPaths,
  type RealmTokenStore,
  type StorageLike,
} from '@ledgermall/api'

export type { B2b2cComponents, B2b2cPaths }
export type SearchQuery = NonNullable<B2b2cPaths['/api/v1/mall/spus/search']['get']['parameters']['query']>
export interface MiniappCheckinCalendarDay {
  businessDate: string
  checkedIn: boolean
  points: number
  cycleDay: number
  isToday: boolean
}
export interface MiniappCheckinRule {
  id: string
  timezone: string
  basePoints: number
  cycleDays: number
  cycleBonusPoints: number
  effectiveFrom: string
  status: 'ACTIVE' | 'DISABLED'
}
export interface MiniappCheckinStatus {
  configured: boolean
  todayBusinessDate: string
  timezone: string
  checkedInToday: boolean
  currentStreakDays: number
  nextCycleDay: number
  todayBasePoints: number
  todayBonusPoints: number
  calendar: MiniappCheckinCalendarDay[]
  currentRule?: MiniappCheckinRule
}
export interface MiniappCheckinRecord {
  id: string
  businessDate: string
  timezone: string
  ruleId: string
  cycleDay: number
  streakDays: number
  basePoints: number
  bonusPoints: number
  totalPoints: number
  createdAt: string
}
export interface MiniappCheckinResult {
  record: MiniappCheckinRecord
  status: MiniappCheckinStatus
  idempotentReplay: boolean
  account: { pointsBalance: number; lifetimePointsEarned: number; lifetimePointsSpent: number }
  ledgerEntry: { id: string; changeType: string; deltaPoints: number; balanceAfter: number }
}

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
  let body: string | ArrayBuffer | undefined =
    typeof init?.body === 'string'
      ? init.body
      : init?.body instanceof ArrayBuffer
        ? init.body
        : undefined

  if (typeof Request !== 'undefined' && input instanceof Request) {
    url = input.url
    method = input.method
    headers = { ...normalizeHeaders(input.headers), ...headers }
    if (body === undefined && input.method !== 'GET' && input.method !== 'HEAD') {
      const contentType = (headers['Content-Type'] ?? headers['content-type'] ?? '').toLowerCase()
      body = contentType.startsWith('image/') || contentType.includes('pdf')
        ? await input.clone().arrayBuffer()
        : await input.clone().text()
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

type ApplyAfterSaleBody = NonNullable<
  B2b2cPaths['/api/v1/mall/after-sales']['post']['requestBody']
>['content']['application/json']

type ReturnShipmentBody = NonNullable<
  B2b2cPaths['/api/v1/mall/after-sales/{afterSaleNo}/return-shipment']['post']['requestBody']
>['content']['application/json']

type CreateReviewBody = NonNullable<
  B2b2cPaths['/api/v1/mall/orders/{orderNo}/reviews']['post']['requestBody']
>['content']['application/json']

type PlaceGroupBuyOrderBody = NonNullable<
  B2b2cPaths['/api/v1/mall/group-buys/orders']['post']['requestBody']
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

  function handleDirect401(sentToken: string | null) {
    const currentToken = tokenStore.getAccessToken()
    if (currentToken && sentToken !== currentToken) {
      throw new Error('账号已切换，请重试')
    }
    tokenStore.clear()
    options.onUnauthorized?.()
  }

  async function memberB2cRequest<T>(path: string, method: 'GET' | 'POST' = 'GET'): Promise<T> {
    const token = tokenStore.getAccessToken()
    const headers: Record<string, string> = {
      Accept: 'application/json',
      'X-Tenant-Id': tenantId,
    }
    if (token) headers.Authorization = `Bearer ${token}`
    const url = `${baseUrl.replace(/\/+$/, '')}${path}`
    const res = await uniFetch(url, { method, headers })
    if (res.status === 401) {
      handleDirect401(token)
    }
    const text = await res.text()
    let parsed: unknown = null
    if (text) {
      try { parsed = JSON.parse(text) } catch { parsed = { message: text } }
    }
    if (!res.ok) throw parseApiError(res.status, parsed)
    return parsed as T
  }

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
    articleImage(url: string) {
      return url.startsWith('/') ? baseUrl.replace(/\/+$/, '') + url : url
    },
    async listArticles(query: { kind?: B2b2cComponents['schemas']['MallArticle']['kind']; categoryId?: string; page: number }) {
      return unwrapData(await client.GET('/api/v1/mall/articles', { params: { query } }))
    },
    async getArticle(id: string) {
      return unwrapData(await client.GET('/api/v1/mall/articles/{id}', { params: { path: { id } } }))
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
    async getHomeLayout(): Promise<B2b2cComponents['schemas']['MallLayoutView']> {
      return unwrapData(await client.GET('/api/v1/mall/home-layout'))
    },
    async getShop(merchantId: string) {
      return unwrapData(await client.GET('/api/v1/mall/shops/{merchantId}', { params: { path: { merchantId } } }))
    },
    async listShopSpus(merchantId: string, query?: { page?: number; pageSize?: number; keyword?: string; categoryId?: string }) {
      return unwrapData(
        await client.GET('/api/v1/mall/shops/{merchantId}/spus', {
          params: { path: { merchantId }, query },
        }),
      )
    },
    async getShopHomeLayout(merchantId: string): Promise<B2b2cComponents['schemas']['MallLayoutView']> {
      return unwrapData(
        await client.GET('/api/v1/mall/shops/{merchantId}/home-layout', {
          params: { path: { merchantId } },
        }),
      )
    },
    async listSeckillActivities(): Promise<B2b2cComponents['schemas']['MallSeckillActivityListResponse']> {
      return unwrapData(await client.GET('/api/v1/mall/seckill/activities'))
    },
    async recordAnalyticsEvent(body: B2b2cComponents['schemas']['MallRecordAnalyticsEventRequest']): Promise<B2b2cComponents['schemas']['MallRecordAnalyticsEventResponse']> {
      return unwrapData(await client.POST('/api/v1/mall/analytics/events', { body }))
    },
    async getPickupOptions(query?: { merchantId?: string; spuIds?: string }): Promise<B2b2cComponents['schemas']['MallPickupOptionsView']> {
      return unwrapData(await client.GET('/api/v1/mall/pickup/options', { params: query ? { query } : undefined }))
    },
    async issuePickupCredential(orderNo: string): Promise<B2b2cComponents['schemas']['MallPickupCredentialView']> {
      return unwrapData(await client.POST('/api/v1/mall/orders/{orderNo}/pickup-credential', {
        params: { path: { orderNo } },
      }))
    },
    async listStoreGroupBuyActivities(): Promise<B2b2cComponents['schemas']['MallGroupBuyActivityListResponse']> {
      return unwrapData(await client.GET('/api/v1/mall/group-buys/activities'))
    },
    async getStoreGroupBuyActivity(activityId: string): Promise<B2b2cComponents['schemas']['MallGroupBuyActivityDetail']> {
      return unwrapData(
        await client.GET('/api/v1/mall/group-buys/activities/{activityId}', {
          params: { path: { activityId } },
        }),
      )
    },
    async listStoreGroupBuyGroups(activityId: string, itemId?: string): Promise<B2b2cComponents['schemas']['MallGroupBuyPendingGroupPage']> {
      return unwrapData(
        await client.GET('/api/v1/mall/group-buys/activities/{activityId}/groups', {
          params: { path: { activityId }, query: itemId ? { itemId, page: 1, pageSize: 20 } : { page: 1, pageSize: 20 } },
        }),
      )
    },
    async getGroupBuyGroupShare(groupNo: string): Promise<B2b2cComponents['schemas']['MallGroupBuyShareView']> {
      return unwrapData(
        await client.GET('/api/v1/mall/group-buys/groups/{groupNo}/share', {
          params: { path: { groupNo } },
        }),
      )
    },
    async listMyGroupBuys(query?: { status?: B2b2cComponents['schemas']['MallGroupBuyParticipantStatus']; page?: number; pageSize?: number }): Promise<B2b2cComponents['schemas']['MallGroupBuyMinePage']> {
      return unwrapData(
        await client.GET('/api/v1/mall/group-buys/mine', {
          params: { query: { page: 1, pageSize: 20, ...query } },
        }),
      )
    },
    async placeGroupBuyOrder(body: PlaceGroupBuyOrderBody): Promise<B2b2cComponents['schemas']['MallPlaceGroupBuyOrderResponse']> {
      return unwrapData(
        await client.POST('/api/v1/mall/group-buys/orders', { body }),
      )
    },
    async getSeckillActivity(activityId: string): Promise<B2b2cComponents['schemas']['MallSeckillActivityDetail']> {
      return unwrapData(
        await client.GET('/api/v1/mall/seckill/activities/{activityId}', {
          params: { path: { activityId } },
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
    async checkinStatus(): Promise<MiniappCheckinStatus> {
      return memberB2cRequest<MiniappCheckinStatus>('/api/v1/mall/b2c/loyalty/checkin/status')
    },
    async checkin(): Promise<MiniappCheckinResult> {
      return memberB2cRequest<MiniappCheckinResult>('/api/v1/mall/b2c/loyalty/checkin', 'POST')
    },
    async checkinHistory(page = 1, pageSize = 10): Promise<{ items: MiniappCheckinRecord[]; total: number }> {
      return memberB2cRequest<{ items: MiniappCheckinRecord[]; total: number }>(
        `/api/v1/mall/b2c/loyalty/checkin/history?page=${page}&pageSize=${pageSize}`)
    },
    async bindings() {
      return unwrapData(await client.GET('/api/v1/mall/members/me/oauth-bindings'))
    },
    async listOrderShipments(orderNo: string) {
      return unwrapData(await client.GET('/api/v1/mall/orders/{orderNo}/shipments', {
        params: { path: { orderNo } },
      }))
    },
    async getShipmentTracks(orderNo: string, shipmentNo: string, refresh = false) {
      return unwrapData(await client.GET('/api/v1/mall/orders/{orderNo}/shipments/{shipmentNo}/tracks', {
        params: { path: { orderNo, shipmentNo }, query: refresh ? { refresh: true } : undefined },
      }))
    },
    async listAfterSales(query: { orderNo?: string; page?: number; pageSize?: number } = {}) {
      return unwrapData(await client.GET('/api/v1/mall/after-sales', {
        params: { query: { page: 1, pageSize: 20, ...query } },
      }))
    },
    async getAfterSale(afterSaleNo: string) {
      return unwrapData(await client.GET('/api/v1/mall/after-sales/{afterSaleNo}', {
        params: { path: { afterSaleNo } },
      }))
    },
    async applyAfterSale(body: ApplyAfterSaleBody) {
      return unwrapData(await client.POST('/api/v1/mall/after-sales', { body }))
    },
    async cancelAfterSale(afterSaleNo: string) {
      return unwrapData(await client.POST('/api/v1/mall/after-sales/{afterSaleNo}/cancel', {
        params: { path: { afterSaleNo } },
      }))
    },
    async submitReturnShipment(afterSaleNo: string, body: ReturnShipmentBody) {
      return unwrapData(await client.POST('/api/v1/mall/after-sales/{afterSaleNo}/return-shipment', {
        params: { path: { afterSaleNo } },
        body,
      }))
    },
    async listMyReviews(query: { orderNo?: string; page?: number; pageSize?: number } = {}) {
      return unwrapData(await client.GET('/api/v1/mall/reviews/me', {
        params: { query: { page: 1, pageSize: 20, ...query } },
      }))
    },
    async createOrderReview(orderNo: string, body: CreateReviewBody) {
      return unwrapData(await client.POST('/api/v1/mall/orders/{orderNo}/reviews', {
        params: { path: { orderNo } },
        body,
      }))
    },
    async uploadMedia(data: ArrayBuffer, fileName: string, contentType: string, bizFolder = 'after-sales') {
      const token = tokenStore.getAccessToken()
      const headers: Record<string, string> = {
        Accept: 'application/json',
        'Content-Type': contentType,
        'X-File-Name': encodeURIComponent(fileName),
        'X-Tenant-Id': tenantId,
      }
      if (token) headers.Authorization = `Bearer ${token}`
      const url = `${baseUrl.replace(/\/+$/, '')}/api/v1/mall/media/stream-upload?bizFolder=${encodeURIComponent(bizFolder)}`
      const res = await uniFetch(url, { method: 'POST', headers, body: data })
      if (res.status === 401) {
        handleDirect401(token)
      }
      const text = await res.text()
      let parsed: unknown = null
      if (text) {
        try { parsed = JSON.parse(text) } catch { parsed = { message: text } }
      }
      if (!res.ok) throw parseApiError(res.status, parsed)
      return parsed as B2b2cComponents['schemas']['MallMediaAssetView']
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
