import { unwrapData } from '@ledgermall/api'
import type { AdminApiContext, AdminSchemas } from './shared'

// Coupons
export type CouponDiscountType = AdminSchemas['MallCouponDiscountType']
export type FundingParty = AdminSchemas['MallFundingParty']
export type CouponTemplateStatus = AdminSchemas['MallCouponTemplateStatus']
export type CouponTemplateView = AdminSchemas['MallCouponTemplateView']
export type CouponTemplatePage = AdminSchemas['MallCouponTemplatePage']
export type CreateCouponTemplateRequest = AdminSchemas['MallCreateCouponTemplateRequest']
export type MemberCouponTargetType = AdminSchemas['MallMemberCouponTargetType']
export type MemberCouponGrantPreviewRequest = AdminSchemas['MallMemberCouponGrantPreviewRequest']
export type MemberCouponGrantPreviewView = AdminSchemas['MallMemberCouponGrantPreviewView']
export type MemberCouponGrantCreateRequest = AdminSchemas['MallMemberCouponGrantCreateRequest']
export type MemberCouponGrantBatchView = AdminSchemas['MallMemberCouponGrantBatchView']
export type MemberCouponGrantBatchPage = AdminSchemas['MallMemberCouponGrantBatchPage']
export type MemberCouponGrantBatchDetailView = AdminSchemas['MallMemberCouponGrantBatchDetailView']
export type MemberCouponGrantItemView = AdminSchemas['MallMemberCouponGrantItemView']

// Seckill
export type SeckillActivityStatus = AdminSchemas['MallSeckillActivityStatus']
export type SeckillItemStatus = AdminSchemas['MallSeckillItemStatus']
export type SeckillItemView = AdminSchemas['MallSeckillItemView']
export type SeckillActivityView = AdminSchemas['MallSeckillActivityView']
export type SeckillActivityDetailView = AdminSchemas['MallSeckillActivityDetail']
export type SeckillActivityPage = AdminSchemas['MallSeckillActivityPage']
export type CreateSeckillActivityRequest = AdminSchemas['MallCreateSeckillActivityRequest']
export type UpdateSeckillActivityRequest = AdminSchemas['MallUpdateSeckillActivityRequest']
export type UpsertSeckillItemRequest = AdminSchemas['MallUpsertSeckillItemRequest']

// Group Buy (Phase H1/H3)
export type GroupBuyActivityStatus = AdminSchemas['MallGroupBuyActivityStatus']
export type GroupBuyItemStatus = AdminSchemas['MallGroupBuyItemStatus']
export type GroupBuyItemView = AdminSchemas['MallGroupBuyItemView']
export type GroupBuyActivityView = AdminSchemas['MallGroupBuyActivityView']
export type GroupBuyActivityDetailView = AdminSchemas['MallGroupBuyActivityDetail']
export type GroupBuyActivityPage = AdminSchemas['MallGroupBuyActivityPage']
export type GroupBuyGroupStatus = AdminSchemas['MallGroupBuyGroupStatus']
export type GroupBuyGroupRecordView = AdminSchemas['MallGroupBuyGroupRecordView']
export type GroupBuyGroupRecordPage = AdminSchemas['MallGroupBuyGroupRecordPage']
export type CreateGroupBuyActivityRequest = AdminSchemas['MallCreateGroupBuyActivityRequest']
export type UpdateGroupBuyActivityRequest = AdminSchemas['MallUpdateGroupBuyActivityRequest']
export type UpsertGroupBuyItemRequest = AdminSchemas['MallUpsertGroupBuyItemRequest']

// Two-Level Distribution
export type DistributorStatus = AdminSchemas['MallDistributorStatus']
export type DistributionOrderStatus = AdminSchemas['MallDistributionOrderStatus']
export type DistributionConfigView = AdminSchemas['MallDistributionConfigView']
export type UpdateDistributionConfigRequest = AdminSchemas['MallUpdateDistributionConfigRequest']
export type DistributorView = AdminSchemas['MallDistributorView']
export type DistributorPage = AdminSchemas['MallDistributorPage']
export type DistributionOrderView = AdminSchemas['MallDistributionOrderView']
export type DistributionOrderPage = AdminSchemas['MallDistributionOrderPage']

export function createAdminMarketingApi({ client }: AdminApiContext) {
  return {
    // Coupon Templates
    async listCouponTemplates(query?: {
      merchantId?: string
      status?: CouponTemplateStatus
      page?: number
      pageSize?: number
    }): Promise<CouponTemplatePage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/coupon-templates', {
          params: { query },
        }),
      )
    },
    async createCouponTemplate(body: CreateCouponTemplateRequest): Promise<CouponTemplateView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/coupon-templates', { body }),
      )
    },
    async previewMemberCouponGrant(body: MemberCouponGrantPreviewRequest): Promise<MemberCouponGrantPreviewView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/member-coupon-grants/preview', { body }),
      )
    },
    async listMemberCouponGrants(query?: { page?: number; pageSize?: number }): Promise<MemberCouponGrantBatchPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/member-coupon-grants', {
          params: { query },
        }),
      )
    },
    async createMemberCouponGrant(body: MemberCouponGrantCreateRequest): Promise<MemberCouponGrantBatchDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/member-coupon-grants', { body }),
      )
    },
    async getMemberCouponGrant(batchNo: string): Promise<MemberCouponGrantBatchDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/member-coupon-grants/{batchNo}', {
          params: { path: { batchNo } },
        }),
      )
    },
    async retryMemberCouponGrant(batchNo: string): Promise<MemberCouponGrantBatchDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/member-coupon-grants/{batchNo}/retry', {
          params: { path: { batchNo } },
        }),
      )
    },

    // Seckill
    async listSeckillActivities(query?: {
      merchantId?: string
      status?: SeckillActivityStatus
      page?: number
      pageSize?: number
    }): Promise<SeckillActivityPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/seckill/activities', {
          params: { query },
        }),
      )
    },
    async createSeckillActivity(
      body: CreateSeckillActivityRequest,
    ): Promise<SeckillActivityDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/seckill/activities', { body }),
      )
    },
    async updateSeckillActivity(
      activityId: string,
      body: UpdateSeckillActivityRequest,
    ): Promise<SeckillActivityDetailView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/seckill/activities/{activityId}', {
          params: { path: { activityId } },
          body,
        }),
      )
    },
    async upsertSeckillItem(
      activityId: string,
      body: UpsertSeckillItemRequest,
    ): Promise<SeckillItemView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/seckill/activities/{activityId}/items', {
          params: { path: { activityId } },
          body,
        }),
      )
    },

    // Group Buy
    async listGroupBuyActivities(query?: {
      merchantId?: string
      status?: GroupBuyActivityStatus
      page?: number
      pageSize?: number
    }): Promise<GroupBuyActivityPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/group-buys/activities', {
          params: { query },
        }),
      )
    },
    async createGroupBuyActivity(
      body: CreateGroupBuyActivityRequest,
    ): Promise<GroupBuyActivityDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/group-buys/activities', { body }),
      )
    },
    async updateGroupBuyActivity(
      activityId: string,
      body: UpdateGroupBuyActivityRequest,
    ): Promise<GroupBuyActivityDetailView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/group-buys/activities/{activityId}', {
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
        await client.POST('/api/v1/mall/admin/group-buys/activities/{activityId}/items', {
          params: { path: { activityId } },
          body,
        }),
      )
    },
    async listGroupBuyGroups(query?: {
      merchantId?: string
      activityId?: string
      status?: GroupBuyGroupStatus
      page?: number
      pageSize?: number
    }): Promise<GroupBuyGroupRecordPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/group-buys/groups', {
          params: { query },
        }),
      )
    },

    // Two-Level Distribution
    async getDistributionConfig(): Promise<DistributionConfigView> {
      return unwrapData(await client.GET('/api/v1/mall/admin/distribution/config'))
    },
    async updateDistributionConfig(
      body: UpdateDistributionConfigRequest,
    ): Promise<DistributionConfigView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/distribution/config', { body }),
      )
    },
    async listDistributors(query?: {
      page?: number
      pageSize?: number
    }): Promise<DistributorPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/distribution/distributors', {
          params: { query },
        }),
      )
    },
    async listDistributionOrders(query?: {
      beneficiaryMemberId?: string
      status?: DistributionOrderStatus
      page?: number
      pageSize?: number
    }): Promise<DistributionOrderPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/distribution/orders', {
          params: { query },
        }),
      )
    },
  }
}
