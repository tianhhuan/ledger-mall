import {
  createRealmClient,
  unwrapData,
  type B2cComponents,
  type B2cPaths,
} from '@ledgermall/api'
import { getStorefrontApi } from '@/stores/auth'
import type { CreateStorefrontApiOptions } from './storefrontClient'

export type B2cSchemas = B2cComponents['schemas']
export type B2cTierView = B2cSchemas['MallB2cTierView']
export type B2cMemberAccountView = B2cSchemas['MallB2cMemberAccountView']
export type B2cLoyaltyProfileView = B2cSchemas['MallB2cLoyaltyProfileView']
export type B2cPointsChangeType = B2cSchemas['MallB2cPointsChangeType']
export type B2cPointsLedgerView = B2cSchemas['MallB2cPointsLedgerView']
export type B2cPointsLedgerPage = B2cSchemas['MallB2cPointsLedgerPage']
export type B2cRedeemCouponRequest = B2cSchemas['MallB2cRedeemCouponRequest']
export type B2cRedeemCouponResponse = B2cSchemas['MallB2cRedeemCouponResponse']
export type B2cCheckinRuleView = B2cSchemas['MallB2cCheckinRuleView']
export type B2cCheckinStatusView = B2cSchemas['MallB2cCheckinStatusView']
export type B2cCheckinResultView = B2cSchemas['MallB2cCheckinResultView']
export type B2cCheckinRecordView = B2cSchemas['MallB2cCheckinRecordView']
export type B2cCheckinRecordPage = B2cSchemas['MallB2cCheckinRecordPage']

export function createB2cLoyaltyApi(options?: CreateStorefrontApiOptions) {
  const resolved = options ?? getStorefrontApi().clientOptions
  const tokenStore = resolved.tokenStore ?? getStorefrontApi().tokenStore
  const client = createRealmClient<B2cPaths>({
    realm: 'member',
    baseUrl: resolved.baseUrl ?? '',
    tokenStore,
    fetch: resolved.fetch,
    onUnauthorized: () => {
      resolved.onUnauthorized?.()
    },
  })

  return {
    async getMyLoyalty(): Promise<B2cLoyaltyProfileView> {
      return unwrapData(await client.GET('/api/v1/mall/b2c/loyalty/me'))
    },
    async listMyPointsLedger(query?: {
      page?: number
      pageSize?: number
    }): Promise<B2cPointsLedgerPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/b2c/loyalty/points/ledger', {
          params: { query },
        }),
      )
    },
    async redeemCoupon(body: B2cRedeemCouponRequest): Promise<B2cRedeemCouponResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/b2c/loyalty/points/redeem-coupon', {
          body,
        }),
      )
    },
    async getCheckinStatus(): Promise<B2cCheckinStatusView> {
      return unwrapData(await client.GET('/api/v1/mall/b2c/loyalty/checkin/status'))
    },
    async checkin(): Promise<B2cCheckinResultView> {
      return unwrapData(await client.POST('/api/v1/mall/b2c/loyalty/checkin'))
    },
    async listCheckinHistory(query?: { page?: number; pageSize?: number }): Promise<B2cCheckinRecordPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/b2c/loyalty/checkin/history', {
          params: { query },
        }),
      )
    },
  }
}

export type B2cLoyaltyApi = ReturnType<typeof createB2cLoyaltyApi>
