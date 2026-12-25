import { unwrapData } from '@ledgermall/api'
import type { MerchantApiContext, MerchantSchemas } from './shared'

export type GroupBuyActivityStatus = MerchantSchemas['MallGroupBuyActivityStatus']
export type GroupBuyItemStatus = MerchantSchemas['MallGroupBuyItemStatus']
export type GroupBuyItemView = MerchantSchemas['MallGroupBuyItemView']
export type GroupBuyActivityView = MerchantSchemas['MallGroupBuyActivityView']
export type GroupBuyActivityDetailView = MerchantSchemas['MallGroupBuyActivityDetail']
export type GroupBuyActivityPage = MerchantSchemas['MallGroupBuyActivityPage']
export type GroupBuyGroupStatus = MerchantSchemas['MallGroupBuyGroupStatus']
export type GroupBuyGroupRecordView = MerchantSchemas['MallGroupBuyGroupRecordView']
export type GroupBuyGroupRecordPage = MerchantSchemas['MallGroupBuyGroupRecordPage']
export type CreateGroupBuyActivityRequest = MerchantSchemas['MallCreateGroupBuyActivityRequest']
export type UpdateGroupBuyActivityRequest = MerchantSchemas['MallUpdateGroupBuyActivityRequest']
export type UpsertGroupBuyItemRequest = MerchantSchemas['MallUpsertGroupBuyItemRequest']

export function createMerchantMarketingApi({ client }: MerchantApiContext) {
  return {
    async listGroupBuyActivities(query?: {
      status?: GroupBuyActivityStatus
      page?: number
      pageSize?: number
    }): Promise<GroupBuyActivityPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/group-buys/activities', {
          params: { query },
        }),
      )
    },
    async createGroupBuyActivity(
      body: CreateGroupBuyActivityRequest,
    ): Promise<GroupBuyActivityDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/group-buys/activities', { body }),
      )
    },
    async updateGroupBuyActivity(
      activityId: string,
      body: UpdateGroupBuyActivityRequest,
    ): Promise<GroupBuyActivityDetailView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/merchant/group-buys/activities/{activityId}', {
          params: { path: { activityId } },
          body,
        }),
      )
    },
    async upsertGroupBuyItem(
      activityId: string,
      body: UpsertGroupBuyItemRequest,
    ): Promise<GroupBuyItemView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/group-buys/activities/{activityId}/items', {
          params: { path: { activityId } },
          body,
        }),
      )
    },
    async listGroupBuyGroups(query?: {
      activityId?: string
      status?: GroupBuyGroupStatus
      page?: number
      pageSize?: number
    }): Promise<GroupBuyGroupRecordPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/group-buys/groups', {
          params: { query },
        }),
      )
    },
  }
}
