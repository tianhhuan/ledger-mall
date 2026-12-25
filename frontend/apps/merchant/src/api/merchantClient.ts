import {
  createRealmClient,
  createRealmTokenStore,
  type B2b2cPaths,
  type RealmTokenStore,
} from '@ledgermall/api'
import { createMerchantAuthApi } from './merchant/auth'
import { createMerchantCatalogApi } from './merchant/catalog'
import { createMerchantFinanceApi } from './merchant/finance'
import { createMerchantMarketingApi } from './merchant/marketing'
import { createMerchantPickupApi } from './merchant/pickup'
import { createMerchantInvoiceApi } from './merchantInvoiceApi'
import type { CreateMerchantApiOptions, MerchantApiContext } from './merchant/shared'
import { createMerchantTradeApi } from './merchant/trade'

export * from './merchant/shared'
export * from './merchant/auth'
export * from './merchant/catalog'
export * from './merchant/trade'
export * from './merchant/finance'
export * from './merchant/marketing'
export * from './merchant/pickup'
export * from './merchantInvoiceApi'

export function createMerchantApi(options: CreateMerchantApiOptions = {}) {
  const baseUrl = options.baseUrl ?? ''
  const fetchImpl = options.fetch ?? globalThis.fetch.bind(globalThis)
  const tokenStore: RealmTokenStore =
    options.tokenStore ?? createRealmTokenStore('merchant', options.storage)

  const client = createRealmClient<B2b2cPaths>({
    realm: 'merchant',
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

  const ctx: MerchantApiContext = { client, tokenStore, fetchImpl, buildUrl }

  return {
    tokenStore,
    ...createMerchantAuthApi(ctx),
    ...createMerchantCatalogApi(ctx),
    ...createMerchantTradeApi(ctx),
    ...createMerchantFinanceApi(ctx),
    ...createMerchantInvoiceApi(ctx),
    ...createMerchantMarketingApi(ctx),
    ...createMerchantPickupApi(ctx),
  }
}

export type MerchantApi = ReturnType<typeof createMerchantApi>
