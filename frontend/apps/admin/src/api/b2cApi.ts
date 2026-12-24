import {
  createRealmClient,
  unwrapData,
  type B2cComponents,
  type B2cPaths,
} from '@ledgermall/api'
import { getAdminApi } from '@/stores/auth'
import type { CreateAdminApiOptions } from './adminClient'

export type B2cSchemas = B2cComponents['schemas']
export type B2cTierStatus = B2cSchemas['MallB2cTierStatus']
export type B2cTierView = B2cSchemas['MallB2cTierView']
export type B2cUpdateTierRequest = B2cSchemas['MallB2cUpdateTierRequest']
export type B2cLoyaltyProfileView = B2cSchemas['MallB2cLoyaltyProfileView']
export type B2cAdjustPointsRequest = B2cSchemas['MallB2cAdjustPointsRequest']
export type B2cAdjustPointsResponse = B2cSchemas['MallB2cAdjustPointsResponse']
export type B2cPointsLedgerView = B2cSchemas['MallB2cPointsLedgerView']
export type B2cCheckinRuleView = B2cSchemas['MallB2cCheckinRuleView']
export type B2cCreateCheckinRuleRequest = B2cSchemas['MallB2cCreateCheckinRuleRequest']

export function createB2cAdminApi(options?: CreateAdminApiOptions) {
  const resolved = options ?? getAdminApi().clientOptions
  const tokenStore = resolved.tokenStore ?? getAdminApi().tokenStore
  const client = createRealmClient<B2cPaths>({
    realm: 'admin',
    baseUrl: resolved.baseUrl ?? '',
    tokenStore,
    fetch: resolved.fetch,
    onUnauthorized: () => {
      resolved.onUnauthorized?.()
    },
  })

  return {
    async listTiers(): Promise<B2cTierView[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/admin/b2c/tiers'))
      return res.items
    },
    async updateTier(tierCode: string, body: B2cUpdateTierRequest): Promise<B2cTierView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/b2c/tiers/{tierCode}', {
          params: { path: { tierCode } },
          body,
        }),
      )
    },
    async getMemberLoyalty(memberId: string): Promise<B2cLoyaltyProfileView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/b2c/members/{memberId}/loyalty', {
          params: { path: { memberId } },
        }),
      )
    },
    async adjustMemberPoints(
      memberId: string,
      body: B2cAdjustPointsRequest,
    ): Promise<B2cAdjustPointsResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/b2c/members/{memberId}/points/adjust', {
          params: { path: { memberId } },
          body,
        }),
      )
    },
    async listCheckinRules(): Promise<B2cCheckinRuleView[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/admin/b2c/checkin/rules'))
      return res.items
    },
    async createCheckinRule(body: B2cCreateCheckinRuleRequest): Promise<B2cCheckinRuleView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/b2c/checkin/rules', { body }))
    },
  }
}

export type B2cAdminApi = ReturnType<typeof createB2cAdminApi>
