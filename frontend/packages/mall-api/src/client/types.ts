export type AuthRealm = 'admin' | 'merchant' | 'member'

export interface RealmSession {
  accessToken: string
  refreshToken?: string
  sessionId?: string
  expiresAt?: number
}

export interface StorageLike {
  getItem(key: string): string | null
  setItem(key: string, value: string): void
  removeItem(key: string): void
  key(index: number): string | null
  readonly length: number
}

export interface RealmTokenStore {
  readonly realm: AuthRealm
  readonly prefix: string
  getSession(): RealmSession | null
  setSession(session: RealmSession): void
  getAccessToken(): string | null
  getRefreshToken(): string | null
  getSessionId(): string | null
  clear(): void
}

export interface ApiFieldError {
  field: string
  message: string
}

export class ApiError extends Error {
  readonly code: string | undefined
  readonly errorCode: string | undefined
  readonly status: number
  readonly requestId: string | undefined
  readonly traceId: string | undefined
  readonly fieldErrors: ApiFieldError[]

  constructor(
    message: string,
    options: {
      status: number
      code?: string
      errorCode?: string
      requestId?: string
      traceId?: string
      fieldErrors?: ApiFieldError[]
      cause?: unknown
    },
  ) {
    super(message, options.cause !== undefined ? { cause: options.cause } : undefined)
    this.name = 'ApiError'
    const resolvedCode = options.errorCode ?? options.code
    const resolvedRequestId = options.requestId ?? options.traceId
    this.status = options.status
    this.code = resolvedCode
    this.errorCode = resolvedCode
    this.requestId = resolvedRequestId
    this.traceId = resolvedRequestId
    this.fieldErrors = options.fieldErrors ?? []
  }
}

export interface UnauthorizedContext {
  realm: AuthRealm
  status: number
  url: string
}

export interface CreateRealmClientOptions {
  realm: AuthRealm
  baseUrl?: string
  tokenStore: RealmTokenStore
  onUnauthorized?: (ctx: UnauthorizedContext) => void
  fetch?: typeof globalThis.fetch
}
