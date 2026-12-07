import http from 'node:http'
import https from 'node:https'
import { webcrypto } from 'node:crypto'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia, type Pinia } from 'pinia'
import type { Router } from 'vue-router'
import AdminApp from '@admin/App.vue'
import { createAdminApi } from '@admin/api/adminClient'
import { createAdminRouter, createTestRouterHistory as createAdminTestHistory } from '@admin/router'
import { configureAdminApi, useAuthStore } from '@admin/stores/auth'
import MerchantApp from '@merchant/App.vue'
import { createMerchantApi } from '@merchant/api/merchantClient'
import { createMerchantRouter, createTestRouterHistory as createMerchantTestHistory } from '@merchant/router'
import { configureMerchantApi, useMerchantAuthStore } from '@merchant/stores/auth'
import StorefrontApp from '@storefront/App.vue'
import { createStorefrontApi } from '@storefront/api/storefrontClient'
import { createStorefrontRouter, createTestRouterHistory as createStorefrontTestHistory } from '@storefront/router'
import { configureStorefrontApi, useMemberAuthStore } from '@storefront/stores/auth'

export type AppName = 'admin' | 'merchant' | 'storefront'

export interface E2eEnv {
  path: 'b2c' | 'b2b2c'
  apiUrl: string
  adminUrl: string
  merchantUrl: string
  storefrontUrl: string
  adminUsername: string
  adminPassword: string
  mockPaySecret: string
}

export function getE2eEnv(): E2eEnv {
  const pathVal = (process.env.E2E_PATH || 'b2c') as 'b2c' | 'b2b2c'
  const apiUrl = process.env.E2E_API_URL
  const adminUrl = process.env.E2E_ADMIN_URL
  const merchantUrl = process.env.E2E_MERCHANT_URL
  const storefrontUrl = process.env.E2E_STOREFRONT_URL
  const adminUsername = process.env.E2E_ADMIN_USERNAME || 'admin'
  const adminPassword = process.env.E2E_ADMIN_PASSWORD
  const mockPaySecret = process.env.E2E_MOCK_PAY_SECRET

  if (!apiUrl || !adminUrl || !merchantUrl || !storefrontUrl || !adminPassword || !mockPaySecret) {
    throw new Error(
      'Missing required E2E_* environment variables. Run via scripts/e2e-full-stack.sh.',
    )
  }

  return {
    path: pathVal,
    apiUrl,
    adminUrl,
    merchantUrl,
    storefrontUrl,
    adminUsername,
    adminPassword,
    mockPaySecret,
  }
}

export function ensureWebCryptoSubtle(): void {
  const currentCrypto = globalThis.crypto as Crypto | undefined
  if (currentCrypto && typeof currentCrypto.subtle !== 'undefined') {
    return
  }
  if (currentCrypto) {
    try {
      Object.defineProperty(currentCrypto, 'subtle', {
        value: webcrypto.subtle,
        configurable: true,
      })
      return
    } catch {
      // Fall back to replacing globalThis.crypto below
    }
  }
  Object.defineProperty(globalThis, 'crypto', {
    value: webcrypto,
    configurable: true,
  })
}

export interface AuditedRequestRecord {
  app: AppName
  tag: string
  method: string
  url: string
  pathname: string
  status: number
  responseJson?: unknown
}

export type PathMatcher = string | RegExp | ((pathname: string) => boolean)

function matchPathname(pathname: string, matcher: PathMatcher): boolean {
  if (typeof matcher === 'string') return pathname === matcher
  if (typeof matcher === 'function') return matcher(pathname)
  return matcher.test(pathname)
}

export class NetworkAuditor {
  readonly records: AuditedRequestRecord[] = []
  private currentTag = 'default'

  setTag(tag: string): void {
    this.currentTag = tag
  }

  record(entry: Omit<AuditedRequestRecord, 'tag'>): void {
    this.records.push({ ...entry, tag: this.currentTag })
  }

  countCalls(app: AppName, matcher: PathMatcher, tag?: string): number {
    return this.records.filter((r) => {
      if (r.app !== app) return false
      if (tag !== undefined && r.tag !== tag) return false
      return matchPathname(r.pathname, matcher)
    }).length
  }

  findLastResponse<T = unknown>(
    app: AppName,
    method: string,
    matcher: PathMatcher,
  ): T | undefined {
    const upper = method.toUpperCase()
    for (let i = this.records.length - 1; i >= 0; i -= 1) {
      const r = this.records[i]!
      if (r.app !== app || r.method !== upper) continue
      if (matchPathname(r.pathname, matcher) && r.responseJson !== undefined) {
        return r.responseJson as T
      }
    }
    return undefined
  }

  findLastStatus(app: AppName, method: string, matcher: PathMatcher): number | undefined {
    const upper = method.toUpperCase()
    for (let i = this.records.length - 1; i >= 0; i -= 1) {
      const r = this.records[i]!
      if (r.app !== app || r.method !== upper) continue
      if (matchPathname(r.pathname, matcher)) {
        return r.status
      }
    }
    return undefined
  }
}

export async function nodeHttpFetch(input: RequestInfo | URL, init?: RequestInit): Promise<Response> {
  let urlStr: string
  let method: string
  const headersObj: Record<string, string> = {}
  let bodyBuf: Buffer | undefined

  if (input instanceof Request) {
    urlStr = input.url
    method = (init?.method ?? input.method ?? 'GET').toUpperCase()
    input.headers.forEach((v, k) => {
      headersObj[k] = v
    })
    if (init?.body !== undefined && init.body !== null) {
      bodyBuf = await toBodyBuffer(init.body)
    } else if (method !== 'GET' && method !== 'HEAD') {
      const ab = await input.clone().arrayBuffer()
      if (ab.byteLength > 0) {
        bodyBuf = Buffer.from(ab)
      }
    }
  } else {
    urlStr = input instanceof URL ? input.toString() : String(input)
    method = (init?.method ?? 'GET').toUpperCase()
    if (init?.body !== undefined && init.body !== null) {
      bodyBuf = await toBodyBuffer(init.body)
    }
  }

  if (init?.headers) {
    const h = new Headers(init.headers)
    h.forEach((v, k) => {
      headersObj[k] = v
    })
  }

  if (bodyBuf && !Object.keys(headersObj).some((k) => k.toLowerCase() === 'content-length')) {
    headersObj['content-length'] = String(bodyBuf.byteLength)
  }

  const parsedUrl = new URL(urlStr)
  const transport = parsedUrl.protocol === 'https:' ? https : http

  return new Promise<Response>((resolve, reject) => {
    const req = transport.request(
      {
        protocol: parsedUrl.protocol,
        hostname: parsedUrl.hostname,
        port: parsedUrl.port,
        path: `${parsedUrl.pathname}${parsedUrl.search}`,
        method,
        headers: headersObj,
        agent: false,
      },
      (res) => {
        const chunks: Buffer[] = []
        res.on('data', (chunk: Buffer) => chunks.push(chunk))
        res.on('end', () => {
          const rawBody = Buffer.concat(chunks)
          const status = res.statusCode ?? 500
          const respHeaders = new Headers()
          for (const [k, v] of Object.entries(res.headers)) {
            if (Array.isArray(v)) {
              for (const item of v) respHeaders.append(k, item)
            } else if (v !== undefined) {
              respHeaders.set(k, v)
            }
          }
          const noBodyStatus = status === 204 || status === 304 || status === 205
          resolve(
            new Response(noBodyStatus ? null : rawBody, {
              status,
              statusText: res.statusMessage ?? '',
              headers: respHeaders,
            }),
          )
        })
      },
    )

    req.setTimeout(30_000, () => {
      req.destroy(new Error(`HTTP request timed out: ${method} ${urlStr}`))
    })
    req.on('error', reject)
    if (bodyBuf && bodyBuf.byteLength > 0) {
      req.write(bodyBuf)
    }
    req.end()
  })
}

async function toBodyBuffer(body: BodyInit): Promise<Buffer> {
  if (typeof body === 'string') return Buffer.from(body, 'utf-8')
  if (body instanceof ArrayBuffer) return Buffer.from(body)
  if (ArrayBuffer.isView(body)) return Buffer.from(body.buffer, body.byteOffset, body.byteLength)
  if (body instanceof URLSearchParams) return Buffer.from(body.toString(), 'utf-8')
  if (body instanceof Blob) return Buffer.from(await body.arrayBuffer())
  return Buffer.from(String(body), 'utf-8')
}

function createAuditedFetch(app: AppName, auditor: NetworkAuditor): typeof globalThis.fetch {
  return async (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
    const urlStr =
      typeof input === 'string'
        ? input
        : input instanceof URL
          ? input.toString()
          : input.url
    const method = (
      init?.method ?? (input instanceof Request ? input.method : 'GET')
    ).toUpperCase()
    const pathname = new URL(urlStr, 'http://127.0.0.1').pathname

    const response = await nodeHttpFetch(input, init)
    let responseJson: unknown = undefined
    const contentType = response.headers.get('content-type') ?? ''
    if (contentType.includes('application/json')) {
      try {
        responseJson = await response.clone().json()
      } catch {
        // Ignore invalid JSON
      }
    }

    auditor.record({
      app,
      method,
      url: urlStr,
      pathname,
      status: response.status,
      responseJson,
    })

    return response
  }
}

export interface MountedAppContext {
  app: AppName
  wrapper: VueWrapper
  router: Router
  pinia: Pinia
  navigate: (path: string) => Promise<void>
  unmount: () => void
}

function createSharedLocalStorage(): Storage {
  const map = new Map<string, string>()
  return {
    get length() {
      return map.size
    },
    clear() {
      map.clear()
    },
    getItem(key: string) {
      return map.get(key) ?? null
    },
    key(index: number) {
      return Array.from(map.keys())[index] ?? null
    },
    removeItem(key: string) {
      map.delete(key)
    },
    setItem(key: string, value: string) {
      map.set(key, String(value))
    },
  }
}

function installSharedLocalStorage(): Storage {
  const existing = globalThis.localStorage as Storage | undefined
  if (existing && typeof existing.clear === 'function') {
    existing.clear()
    return existing
  }
  const polyfill = createSharedLocalStorage()
  Object.defineProperty(globalThis, 'localStorage', {
    value: polyfill,
    configurable: true,
    writable: true,
  })
  if (typeof window !== 'undefined') {
    Object.defineProperty(window, 'localStorage', {
      value: polyfill,
      configurable: true,
      writable: true,
    })
  }
  return polyfill
}

export class E2eHarness {
  readonly env: E2eEnv
  readonly auditor = new NetworkAuditor()
  readonly storage: Storage
  private activeMount: MountedAppContext | null = null

  constructor(env: E2eEnv = getE2eEnv()) {
    this.env = env
    ensureWebCryptoSubtle()
    this.storage = installSharedLocalStorage()
    this.storage.clear()
  }

  private unmountActive(): void {
    if (this.activeMount) {
      this.activeMount.unmount()
      this.activeMount = null
    }
  }

  cleanup(): void {
    this.unmountActive()
  }

  async mountAdmin(initialPath = '/login'): Promise<MountedAppContext> {
    this.unmountActive()
    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createAdminApi({
      baseUrl: this.env.adminUrl,
      storage: this.storage,
      fetch: createAuditedFetch('admin', this.auditor),
      onUnauthorized: () => {
        useAuthStore(pinia).handleUnauthorized()
      },
    })
    configureAdminApi(api)
    const router = createAdminRouter(pinia, { history: createAdminTestHistory() })
    await router.push(initialPath)
    await router.isReady()
    const wrapper = mount(AdminApp, {
      global: {
        plugins: [pinia, router],
        stubs: { DialogPortal: { template: '<div><slot /></div>' } },
      },
    })
    await flushPromises()
    return this.registerActive('admin', wrapper, router, pinia)
  }

  async mountMerchant(initialPath = '/login'): Promise<MountedAppContext> {
    this.unmountActive()
    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createMerchantApi({
      baseUrl: this.env.merchantUrl,
      storage: this.storage,
      fetch: createAuditedFetch('merchant', this.auditor),
      onUnauthorized: () => {
        useMerchantAuthStore(pinia).handleUnauthorized()
      },
    })
    configureMerchantApi(api)
    const router = createMerchantRouter(pinia, { history: createMerchantTestHistory() })
    await router.push(initialPath)
    await router.isReady()
    const wrapper = mount(MerchantApp, {
      global: {
        plugins: [pinia, router],
        stubs: { DialogPortal: { template: '<div><slot /></div>' } },
      },
    })
    await flushPromises()
    return this.registerActive('merchant', wrapper, router, pinia)
  }

  async mountStorefront(initialPath = '/'): Promise<MountedAppContext> {
    this.unmountActive()
    const pinia = createPinia()
    setActivePinia(pinia)
    const api = createStorefrontApi({
      baseUrl: this.env.storefrontUrl,
      storage: this.storage,
      fetch: createAuditedFetch('storefront', this.auditor),
      onUnauthorized: () => {
        useMemberAuthStore(pinia).handleUnauthorized()
      },
    })
    configureStorefrontApi(api)
    const router = createStorefrontRouter(pinia, { history: createStorefrontTestHistory() })
    await router.push(initialPath)
    await router.isReady()
    const wrapper = mount(StorefrontApp, {
      global: {
        plugins: [pinia, router],
        stubs: { DialogPortal: { template: '<div><slot /></div>' } },
      },
    })
    await flushPromises()
    return this.registerActive('storefront', wrapper, router, pinia)
  }

  private registerActive(
    app: AppName,
    wrapper: VueWrapper,
    router: Router,
    pinia: Pinia,
  ): MountedAppContext {
    const ctx: MountedAppContext = {
      app,
      wrapper,
      router,
      pinia,
      navigate: async (path: string) => {
        await router.push(path)
        await flushPromises()
      },
      unmount: () => {
        wrapper.unmount()
      },
    }
    this.activeMount = ctx
    return ctx
  }

  async waitUntil<T>(
    predicate: () => T | undefined | null | false,
    label: string,
    timeoutMs = 15_000,
  ): Promise<T> {
    try {
      return await waitUntil(predicate, label, timeoutMs)
    } catch (err) {
      const recentCalls = this.auditor.records
        .slice(-10)
        .map((r) => `${r.app}:${r.method} ${r.pathname} -> ${r.status}`)
        .join('\n  ')
      const alerts = this.activeMount?.wrapper
        .findAll('[role="alert"]')
        .map((el) => el.text().trim())
        .filter(Boolean)
        .join(' | ')
      const route = this.activeMount?.router.currentRoute.value.fullPath ?? 'none'
      throw new Error(
        `${(err as Error).message}\n  route=${route}\n  alerts=${alerts || 'none'}\n  recentCalls:\n  ${recentCalls}`,
      )
    }
  }

  listStorageKeys(prefix?: string): string[] {
    const keys: string[] = []
    for (let i = 0; i < this.storage.length; i += 1) {
      const k = this.storage.key(i)
      if (k && (!prefix || k.startsWith(prefix))) {
        keys.push(k)
      }
    }
    return keys
  }
}

export async function waitUntil<T>(
  predicate: () => T | undefined | null | false,
  label: string,
  timeoutMs = 15_000,
): Promise<T> {
  const started = Date.now()
  let lastError: unknown
  while (Date.now() - started < timeoutMs) {
    await flushPromises()
    try {
      const value = predicate()
      if (value) {
        return value
      }
    } catch (err) {
      lastError = err
    }
    await new Promise((r) => setTimeout(r, 30))
  }
  if (lastError) {
    throw new Error(`Timed out waiting for [${label}]: ${String(lastError)}`)
  }
  throw new Error(`Timed out waiting for [${label}] after ${timeoutMs}ms`)
}

export async function setMoneyInput(
  wrapper: VueWrapper,
  testId: string,
  yuanText: string,
): Promise<void> {
  const input = wrapper.get(`[data-testid="${testId}"] input`)
  await input.setValue(yuanText)
}

export async function setBpsInput(
  wrapper: VueWrapper,
  testId: string,
  bpsText: string,
): Promise<void> {
  const input = wrapper.get(`[data-testid="${testId}"] input`)
  await input.setValue(bpsText)
}

export async function clickEnabled(
  harness: E2eHarness,
  wrapper: VueWrapper,
  selector: string,
  label: string,
): Promise<void> {
  await harness.waitUntil(() => {
    const btn = wrapper.find(selector)
    if (!btn.exists()) return false
    const el = btn.element as HTMLButtonElement
    return !el.disabled && btn.attributes('aria-busy') !== 'true'
  }, `${label} enabled`)
  await wrapper.get(selector).trigger('click')
}

export async function loginAdminUi(
  ctx: MountedAppContext,
  username: string,
  password: string,
): Promise<void> {
  await waitUntil(() => ctx.wrapper.find('input#username').exists(), 'admin login form')
  await ctx.wrapper.get('input#username').setValue(username)
  await ctx.wrapper.get('input#password').setValue(password)
  await waitUntil(
    () => !(ctx.wrapper.get('button[type="submit"]').element as HTMLButtonElement).disabled,
    'admin login submit button enabled (captcha check finished)',
  )
  await ctx.wrapper.get('form').trigger('submit.prevent')
  await waitUntil(
    () =>
      ctx.router.currentRoute.value.name === 'overview' &&
      ctx.wrapper.find('[data-testid="deployment-badge"]').exists(),
    'admin overview after login',
  )
}

export async function loginMerchantUi(
  ctx: MountedAppContext,
  username: string,
  password: string,
): Promise<void> {
  await waitUntil(() => ctx.wrapper.find('[data-testid="merchant-login-username"]').exists(), 'merchant login form')
  await ctx.wrapper.get('[data-testid="merchant-login-username"]').setValue(username)
  await ctx.wrapper.get('[data-testid="merchant-login-password"]').setValue(password)
  await waitUntil(
    () => !(ctx.wrapper.get('[data-testid="merchant-login-submit"]').element as HTMLButtonElement).disabled,
    'merchant login submit button enabled',
  )
  await ctx.wrapper.get('form').trigger('submit.prevent')
  await waitUntil(
    () => ctx.router.currentRoute.value.name !== 'login' && ctx.wrapper.find('[data-testid="merchant-role-badge"]').exists(),
    `merchant portal after login (${username})`,
  )
}

export async function logoutMerchantUi(ctx: MountedAppContext): Promise<void> {
  await waitUntil(() => ctx.wrapper.find('[data-testid="merchant-logout-btn"]').exists(), 'merchant logout btn')
  await ctx.wrapper.get('[data-testid="merchant-logout-btn"]').trigger('click')
  await waitUntil(() => ctx.router.currentRoute.value.name === 'login', 'merchant login after logout')
}
