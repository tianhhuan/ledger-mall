import {
  createRealmClient,
  createRealmTokenStore,
  type B2b2cPaths,
  type RealmTokenStore,
} from '@ledgermall/api'
import { createAdminCatalogApi } from './admin/catalog'
import { createAdminMarketingApi } from './admin/marketing'
import { createAdminInvoiceApi } from './adminInvoiceApi'
import { createAdminOpsApi } from './admin/ops'
import { createAdminPickupApi } from './admin/pickup'
import type { AdminApiContext, CreateAdminApiOptions } from './admin/shared'
import { createAdminTradeApi } from './admin/trade'

export * from './admin/shared'
export * from './admin/catalog'
export * from './admin/trade'
export * from './admin/marketing'
export * from './admin/ops'
export * from './admin/pickup'
export * from './adminInvoiceApi'

export function createAdminApi(options: CreateAdminApiOptions = {}) {
  const baseUrl = options.baseUrl ?? ''
  const fetchImpl = options.fetch ?? globalThis.fetch.bind(globalThis)
  const tokenStore: RealmTokenStore =
    options.tokenStore ?? createRealmTokenStore('admin', options.storage)
  const clientOptions = {
    baseUrl,
    storage: options.storage,
    fetch: options.fetch,
    onUnauthorized: options.onUnauthorized,
    tokenStore,
  }
  function buildUrl(path: string): string {
    return baseUrl ? `${baseUrl}${path}` : path
  }
  const client = createRealmClient<B2b2cPaths>({
    realm: 'admin',
    baseUrl: clientOptions.baseUrl,
    tokenStore,
    fetch: options.fetch,
    onUnauthorized: () => {
      options.onUnauthorized?.()
    },
  })

  const ctx: AdminApiContext = { client, tokenStore, fetchImpl, buildUrl }

  return {
    tokenStore,
    clientOptions,
    ...createAdminOpsApi(ctx),
    ...createAdminCatalogApi(ctx),
    ...createAdminTradeApi(ctx),
    ...createAdminMarketingApi(ctx),
    ...createAdminInvoiceApi(ctx),
    ...createAdminPickupApi(ctx),
  }
}

export type AdminApi = ReturnType<typeof createAdminApi>
