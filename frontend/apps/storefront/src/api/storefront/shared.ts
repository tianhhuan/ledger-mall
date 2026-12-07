import type {
  B2b2cComponents,
  B2b2cPaths,
  createRealmClient,
  RealmTokenStore,
  StorageLike,
} from '@ledgermall/api'

export type MallSchemas = B2b2cComponents['schemas']
export type StorefrontClient = ReturnType<typeof createRealmClient<B2b2cPaths>>

export type DeploymentPath = 'b2c' | 'b2b2c'

export interface StorefrontProbeResult {
  deploymentPath: DeploymentPath
  b2cLoyaltyEnabled: boolean
}

export interface CreateStorefrontApiOptions {
  baseUrl?: string
  storage?: StorageLike
  fetch?: typeof globalThis.fetch
  onUnauthorized?: () => void
  tokenStore?: RealmTokenStore
}

export interface StorefrontApiContext {
  client: StorefrontClient
  tokenStore: RealmTokenStore
  fetchImpl: typeof globalThis.fetch
  buildUrl: (path: string) => string
}
