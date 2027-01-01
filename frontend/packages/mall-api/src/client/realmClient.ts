import createClient, { type Middleware } from 'openapi-fetch'
import { ApiError, type ApiFieldError, type CreateRealmClientOptions } from './types'

const CREDENTIAL_AUTH_PATHS = new Set([
  '/api/v1/auth/login',
  '/api/v1/auth/refresh',
  '/api/v1/auth/captcha',
  '/api/v1/configs/public',
  '/api/v1/mall/auth/login',
  '/api/v1/mall/auth/register',
  '/api/v1/mall/merchant/auth/login',
])

function extractPathname(url: string): string {
  try {
    if (url.startsWith('http://') || url.startsWith('https://')) {
      return new URL(url).pathname
    }
  } catch {
    // Fallback to string split for relative URLs
  }
  return url.split(/[?#]/, 1)[0] ?? ''
}

function isCredentialAuthPath(url: string): boolean {
  return CREDENTIAL_AUTH_PATHS.has(extractPathname(url))
}

const DEFAULT_STATUS_MESSAGES: Record<number, string> = {
  400: '请求参数校验失败，请检查输入',
  401: '登录状态已失效，请重新登录',
  403: '权限不足，无法执行此操作',
  404: '请求的资源或接口不存在',
  409: '操作冲突，请刷新后重试',
  429: '请求过于频繁，请稍后再试',
  503: '服务暂不可用，请稍后再试',
}

interface RawErrorBody {
  status?: unknown
  errorCode?: unknown
  code?: unknown
  message?: unknown
  requestId?: unknown
  traceId?: unknown
  fieldErrors?: unknown
}

export function parseApiError(status: number, body: unknown, cause?: unknown): ApiError {
  const payload = (body && typeof body === 'object' ? body : {}) as RawErrorBody
  const rawMessage = typeof payload.message === 'string' ? payload.message.trim() : ''
  const resolvedStatus = typeof payload.status === 'number' ? payload.status : status
  const errorCode =
    typeof payload.errorCode === 'string'
      ? payload.errorCode
      : typeof payload.code === 'string'
        ? payload.code
        : undefined
  const requestId =
    typeof payload.requestId === 'string'
      ? payload.requestId
      : typeof payload.traceId === 'string'
        ? payload.traceId
        : undefined
  const fieldErrors: ApiFieldError[] = Array.isArray(payload.fieldErrors)
    ? payload.fieldErrors.filter(
        (item): item is ApiFieldError =>
          Boolean(item) &&
          typeof item === 'object' &&
          typeof (item as ApiFieldError).field === 'string' &&
          typeof (item as ApiFieldError).message === 'string',
      )
    : []

  const fallback =
    DEFAULT_STATUS_MESSAGES[resolvedStatus] ??
    (resolvedStatus >= 500 ? '服务器内部异常，请稍后再试' : '请求处理失败')

  return new ApiError(rawMessage || fallback, {
    status: resolvedStatus,
    errorCode,
    requestId,
    fieldErrors,
    cause,
  })
}

export function createIdempotencyKey(prefix = 'lm'): string {
  const cleanPrefix = prefix.replace(/[^a-zA-Z0-9_-]/g, '').slice(0, 16) || 'lm'
  if (typeof globalThis.crypto?.randomUUID === 'function') {
    return `${cleanPrefix}_${globalThis.crypto.randomUUID().replace(/-/g, '')}`
  }
  const randomPart = Math.random().toString(36).slice(2, 12)
  return `${cleanPrefix}_${Date.now().toString(36)}_${randomPart}`
}

export function unwrapData<T>(result: {
  data?: T
  error?: unknown
  response: Response
}): T {
  if (result.error !== undefined || !result.response.ok) {
    throw parseApiError(result.response.status, result.error)
  }
  if (result.data === undefined) {
    throw new ApiError('响应数据为空', { status: result.response.status })
  }
  return result.data
}

export function createRealmClient<Paths extends {}>(options: CreateRealmClientOptions) {
  const client = createClient<Paths>({
    baseUrl: options.baseUrl ?? '',
    fetch: options.fetch,
  })

  const middleware: Middleware = {
    async onRequest({ request }) {
      if (!isCredentialAuthPath(request.url)) {
        const token = options.tokenStore.getAccessToken()
        if (token && !request.headers.has('Authorization')) {
          request.headers.set('Authorization', `Bearer ${token}`)
        }
      }
      return request
    },
    async onResponse({ request, response }) {
      if (response.status === 401 && !isCredentialAuthPath(request.url)) {
        options.tokenStore.clear()
        options.onUnauthorized?.({
          realm: options.realm,
          status: response.status,
          url: request.url,
        })
      }
      return response
    },
  }

  client.use(middleware)
  return client
}

export interface DownloadCsvOptions {
  url: string
  tokenStore: CreateRealmClientOptions['tokenStore']
  realm?: CreateRealmClientOptions['realm']
  onUnauthorized?: CreateRealmClientOptions['onUnauthorized']
  fetch?: typeof globalThis.fetch
  defaultFilename?: string
}

export async function downloadCsvWithAuth(options: DownloadCsvOptions): Promise<{ filename: string; text: string }> {
  const fetchImpl = options.fetch ?? globalThis.fetch.bind(globalThis)
  const token = options.tokenStore.getAccessToken()
  const headers: Record<string, string> = {
    Accept: 'text/csv, application/json',
  }
  if (token) {
    headers.Authorization = `Bearer ${token}`
  }
  const res = await fetchImpl(options.url, { method: 'GET', headers })
  if (!res.ok) {
    if (res.status === 401) {
      options.tokenStore.clear()
      options.onUnauthorized?.({
        realm: options.realm ?? 'admin',
        status: res.status,
        url: options.url,
      })
    }
    let body: unknown = undefined
    try {
      body = await res.json()
    } catch {
      // Ignore non-JSON error body
    }
    throw parseApiError(res.status, body)
  }
  const text = await res.text()
  const disp = res.headers.get('content-disposition') ?? ''
  const match = /filename="([^"]+)"/i.exec(disp)
  const filename = match?.[1] || options.defaultFilename || 'export.csv'
  if (typeof document !== 'undefined' && typeof URL.createObjectURL === 'function') {
    const blob = new Blob([text], { type: 'text/csv;charset=utf-8' })
    const objectUrl = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = objectUrl
    link.download = filename
    document.body.appendChild(link)
    link.click()
    link.remove()
    URL.revokeObjectURL(objectUrl)
  }
  return { filename, text }
}
