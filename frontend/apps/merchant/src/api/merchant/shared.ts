import type {
  B2b2cComponents,
  B2b2cPaths,
  createRealmClient,
  RealmTokenStore,
  StorageLike,
} from '@ledgermall/api'

export type MerchantSchemas = B2b2cComponents['schemas']
export type MerchantClient = ReturnType<typeof createRealmClient<B2b2cPaths>>

export type SystemModule = MerchantSchemas['SystemModule']
export type SystemModuleListResponse = MerchantSchemas['SystemModuleListResponse']

export interface ModuleProbeResult {
  b2b2cEnabled: boolean
  modules: SystemModule[]
  source: 'system-modules' | 'route-probe'
}

export interface CreateMerchantApiOptions {
  baseUrl?: string
  storage?: StorageLike
  fetch?: typeof globalThis.fetch
  onUnauthorized?: () => void
  tokenStore?: RealmTokenStore
}

export interface MerchantApiContext {
  client: MerchantClient
  tokenStore: RealmTokenStore
  fetchImpl: typeof globalThis.fetch
  buildUrl: (path: string) => string
}
