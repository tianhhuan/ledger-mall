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
