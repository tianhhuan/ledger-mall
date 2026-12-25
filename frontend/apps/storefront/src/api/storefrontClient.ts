import {
  createRealmClient,
  createRealmTokenStore,
  type B2b2cPaths,
  type RealmTokenStore,
} from '@ledgermall/api'
import { createStorefrontCatalogApi } from './storefront/catalog'
import { createStorefrontMarketingApi } from './storefront/marketing'
import { createStorefrontPickupApi } from './storefront/pickup'
import { createStorefrontInvoiceApi } from './storefrontInvoiceApi'
import { createStorefrontMemberApi } from './storefront/member'
import type { CreateStorefrontApiOptions, StorefrontApiContext } from './storefront/shared'
import { createStorefrontTradeApi } from './storefront/trade'

export * from './storefront/shared'
export * from './storefront/member'
export * from './storefront/catalog'
export * from './storefront/trade'
export * from './storefront/marketing'
export * from './storefront/pickup'
export * from './storefrontInvoiceApi'

export function createStorefrontApi(options: CreateStorefrontApiOptions = {}) {
  const baseUrl = options.baseUrl ?? ''
  const fetchImpl = options.fetch ?? globalThis.fetch.bind(globalThis)
  const tokenStore: RealmTokenStore =
    options.tokenStore ?? createRealmTokenStore('member', options.storage)

  const clientOptions = {
    baseUrl,
    storage: options.storage,
    fetch: options.fetch,
    onUnauthorized: options.onUnauthorized,
    tokenStore,
  }

  const client = createRealmClient<B2b2cPaths>({
    realm: 'member',
    baseUrl,
    tokenStore,
    fetch: options.fetch,
    onUnauthorized: () => {
      options.onUnauthorized?.()
    },
  })

  function buildUrl(path: string): string {
    return baseUrl ? `${baseUrl}${path}` : path
  }

  const ctx: StorefrontApiContext = { client, tokenStore, fetchImpl, buildUrl }

  return {
    tokenStore,
    clientOptions,
    ...createStorefrontMemberApi(ctx),
    ...createStorefrontCatalogApi(ctx),
    ...createStorefrontTradeApi(ctx),
    ...createStorefrontMarketingApi(ctx),
    ...createStorefrontPickupApi(ctx),
    ...createStorefrontInvoiceApi(ctx),
  }
}

export type StorefrontApi = ReturnType<typeof createStorefrontApi>
