import type {
  B2b2cComponents,
  B2b2cPaths,
  createRealmClient,
  RealmTokenStore,
  StorageLike,
} from '@ledgermall/api'

export type AdminSchemas = B2b2cComponents['schemas']
export type AdminClient = ReturnType<typeof createRealmClient<B2b2cPaths>>

export interface CreateAdminApiOptions {
  baseUrl?: string
  storage?: StorageLike
  fetch?: typeof globalThis.fetch
  onUnauthorized?: () => void
  tokenStore?: RealmTokenStore
}

export interface AdminApiContext {
  client: AdminClient
  tokenStore: RealmTokenStore
  fetchImpl: typeof globalThis.fetch
  buildUrl: (path: string) => string
}
