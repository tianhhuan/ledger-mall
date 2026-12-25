import { unwrapData } from '@ledgermall/api'
import type { MallSchemas, StorefrontApiContext } from './shared'
import type { PlaceOrderResponse } from './trade'

// Coupons
export type UserCouponStatus = MallSchemas['MallUserCouponStatus']
export type UserCouponView = MallSchemas['MallUserCouponView']
export type CouponTemplateView = MallSchemas['MallCouponTemplateView']
export type CouponTemplatePage = MallSchemas['MallCouponTemplatePage']

// Seckill
export type SeckillActivityStatus = MallSchemas['MallSeckillActivityStatus']
export type SeckillItemStatus = MallSchemas['MallSeckillItemStatus']
export type SeckillItemView = MallSchemas['MallSeckillItemView']
export type SeckillActivityView = MallSchemas['MallSeckillActivityView']
export type SeckillActivityDetailView = MallSchemas['MallSeckillActivityDetail']
export type SeckillActivityListResponse = MallSchemas['MallSeckillActivityListResponse']
export type PlaceSeckillOrderRequest = MallSchemas['MallPlaceSeckillOrderRequest']

// Group Buy (Phase H3)
export type GroupBuyActivityStatus = MallSchemas['MallGroupBuyActivityStatus']
export type GroupBuyItemStatus = MallSchemas['MallGroupBuyItemStatus']
export type GroupBuyItemView = MallSchemas['MallGroupBuyItemView']
export type GroupBuyActivityView = MallSchemas['MallGroupBuyActivityView']
export type GroupBuyActivityDetailView = MallSchemas['MallGroupBuyActivityDetail']
export type GroupBuyActivityListResponse = MallSchemas['MallGroupBuyActivityListResponse']
export type GroupBuyGroupStatus = MallSchemas['MallGroupBuyGroupStatus']
export type GroupBuyParticipantStatus = MallSchemas['MallGroupBuyParticipantStatus']
export type GroupBuyPendingGroupView = MallSchemas['MallGroupBuyPendingGroupView']
export type GroupBuyPendingGroupPage = MallSchemas['MallGroupBuyPendingGroupPage']
export type GroupBuyShareView = MallSchemas['MallGroupBuyShareView']
export type GroupBuyMineItemView = MallSchemas['MallGroupBuyMineItemView']
export type GroupBuyMinePage = MallSchemas['MallGroupBuyMinePage']
export type PlaceGroupBuyOrderRequest = MallSchemas['MallPlaceGroupBuyOrderRequest']
export type PlaceGroupBuyOrderResponse = MallSchemas['MallPlaceGroupBuyOrderResponse']

// Phase H4 Analytics Events
export type AnalyticsClientEventType = MallSchemas['MallAnalyticsClientEventType']
export type RecordAnalyticsEventRequest = MallSchemas['MallRecordAnalyticsEventRequest']
export type RecordAnalyticsEventResponse = MallSchemas['MallRecordAnalyticsEventResponse']

// Two-Level Distribution
export type BindReferrerRequest = MallSchemas['MallBindReferrerRequest']
export type DistributorView = MallSchemas['MallDistributorView']
export type DistributionOrderStatus = MallSchemas['MallDistributionOrderStatus']
export type DistributionOrderView = MallSchemas['MallDistributionOrderView']
export type DistributionOrderPage = MallSchemas['MallDistributionOrderPage']

export function createStorefrontMarketingApi({ client }: StorefrontApiContext) {
  return {
    // Coupons
    async listCouponTemplates(query?: {
      merchantId?: string
      page?: number
      pageSize?: number
    }): Promise<CouponTemplatePage> {
      return unwrapData(
        await client.GET('/api/v1/mall/coupons/templates', {
          params: { query },
        }),
      )
    },
    async claimCoupon(templateId: string): Promise<UserCouponView> {
      return unwrapData(
        await client.POST('/api/v1/mall/coupons/{templateId}/claim', {
          params: { path: { templateId } },
        }),
      )
    },
    async listMyCoupons(status?: UserCouponStatus): Promise<UserCouponView[]> {
      const res = unwrapData(
        await client.GET('/api/v1/mall/coupons/mine', {
          params: { query: status ? { status } : undefined },
        }),
      )
      return res.items
    },

    // Slice S3: Seckill
    async listStoreSeckillActivities(): Promise<SeckillActivityListResponse> {
      return unwrapData(await client.GET('/api/v1/mall/seckill/activities'))
    },
    async getStoreSeckillActivity(activityId: string): Promise<SeckillActivityDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/seckill/activities/{activityId}', {
          params: { path: { activityId } },
        }),
      )
    },
    async placeSeckillOrder(body: PlaceSeckillOrderRequest): Promise<PlaceOrderResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/seckill/orders', { body }),
      )
    },

    // Phase H3: Group Buy
    async listStoreGroupBuyActivities(): Promise<GroupBuyActivityListResponse> {
      return unwrapData(await client.GET('/api/v1/mall/group-buys/activities'))
    },
    async getStoreGroupBuyActivity(activityId: string): Promise<GroupBuyActivityDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/group-buys/activities/{activityId}', {
          params: { path: { activityId } },
        }),
      )
    },
    async listStoreGroupBuyGroups(
      activityId: string,
      query?: { itemId?: string; page?: number; pageSize?: number },
    ): Promise<GroupBuyPendingGroupPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/group-buys/activities/{activityId}/groups', {
          params: { path: { activityId }, query },
        }),
      )
    },
    async getGroupBuyGroupShare(groupNo: string): Promise<GroupBuyShareView> {
      return unwrapData(
        await client.GET('/api/v1/mall/group-buys/groups/{groupNo}/share', {
          params: { path: { groupNo } },
        }),
      )
    },
    async listMyGroupBuys(query?: {
      status?: GroupBuyParticipantStatus
      page?: number
      pageSize?: number
    }): Promise<GroupBuyMinePage> {
      return unwrapData(
        await client.GET('/api/v1/mall/group-buys/mine', {
          params: { query },
        }),
      )
    },
    async placeGroupBuyOrder(body: PlaceGroupBuyOrderRequest): Promise<PlaceGroupBuyOrderResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/group-buys/orders', { body }),
      )
    },

    // Phase H4 Analytics Events
    async recordAnalyticsEvent(body: RecordAnalyticsEventRequest): Promise<RecordAnalyticsEventResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/analytics/events', { body }),
      )
    },

    // Slice S3: Two-Level Distribution
    async bindDistributorReferrer(body: BindReferrerRequest): Promise<DistributorView> {
      return unwrapData(
        await client.POST('/api/v1/mall/distribution/bind', { body }),
      )
    },
    async getMyDistributionProfile(): Promise<DistributorView> {
      return unwrapData(await client.GET('/api/v1/mall/distribution/me'))
    },
    async listMyDistributionOrders(query?: {
      page?: number
      pageSize?: number
    }): Promise<DistributionOrderPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/distribution/orders', {
          params: { query },
        }),
      )
    },
  }
}
