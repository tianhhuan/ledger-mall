import { downloadCsvWithAuth, unwrapData } from '@ledgermall/api'
import type { MallLayoutState, MallLayoutView } from '@ledgermall/api'
import type { AdminApiContext, AdminSchemas } from './shared'
import type { OrderStatus } from './trade'

export type LoginRequest = AdminSchemas['Login']
export type TokensResponse = AdminSchemas['Tokens']
export type CaptchaResponse = AdminSchemas['Captcha']
export type CurrentUserResponse = AdminSchemas['CurrentUser']
export type SystemModule = AdminSchemas['SystemModule']
export type ReconcileLogView = AdminSchemas['MallOpsReconcileLogView']
export type ReconcileLogPage = AdminSchemas['MallOpsReconcileLogPage']
export type AdminPaymentChannelView = AdminSchemas['MallAdminPaymentChannelView']
export type UpdatePaymentChannelRequest = AdminSchemas['MallAdminUpdatePaymentChannelRequest']
export type PaymentCallbackLogView = AdminSchemas['MallPaymentCallbackLogView']
export type PaymentCallbackLogPage = AdminSchemas['MallPaymentCallbackLogPage']
export type PaymentCompensateResponse = AdminSchemas['MallPaymentCompensateResult']
export type ChannelBillBatchView = AdminSchemas['MallChannelBillBatchView']
export type ChannelBillBatchPage = AdminSchemas['MallChannelBillBatchPage']
export type ChannelBillItemView = AdminSchemas['MallChannelBillItemView']
export type ChannelBillItemPage = AdminSchemas['MallChannelBillItemPage']
export type ReconcileChannelBillRequest = AdminSchemas['MallChannelBillReconcileRequest']

// Members
export type MemberStatus = AdminSchemas['MallMemberStatus']
export type MemberStatusUpdateRequest = AdminSchemas['MallMemberStatusUpdateRequest']
export type MemberView = AdminSchemas['MallMemberView']
export type MemberPage = AdminSchemas['MallMemberPage']
export type MemberTagView = AdminSchemas['MallMemberTagView']
export type MemberTagSaveRequest = AdminSchemas['MallMemberTagSaveRequest']
export type MemberGroupView = AdminSchemas['MallMemberGroupView']
export type MemberGroupSaveRequest = AdminSchemas['MallMemberGroupSaveRequest']
export type MemberBindingBatchRequest = AdminSchemas['MallMemberBindingBatchRequest']
export type MemberBindingBatchResponse = AdminSchemas['MallMemberBindingBatchResponse']
export type MemberAuditView = AdminSchemas['MallMemberAuditView']
export type MemberAuditPage = AdminSchemas['MallMemberAuditPage']
export type AdminMemberDetailView = AdminSchemas['MallAdminMemberDetailView']
export type MemberOrderBriefView = AdminSchemas['MallMemberOrderBriefView']
export type MemberOrderBriefPage = AdminSchemas['MallMemberOrderBriefPage']
export type MemberAfterSaleBriefView = AdminSchemas['MallMemberAfterSaleBriefView']
export type MemberAfterSaleBriefPage = AdminSchemas['MallMemberAfterSaleBriefPage']
export type MemberCouponBriefView = AdminSchemas['MallMemberCouponBriefView']
export type MemberCouponListResponse = AdminSchemas['MallMemberCouponListResponse']
export type MemberDeleteResponse = AdminSchemas['MallMemberDeleteResponse']

// Analytics
export type FinancialOverviewTrendPoint = AdminSchemas['MallFinancialOverviewTrendPoint']
export type FinancialOverviewView = AdminSchemas['MallFinancialOverviewView']
export type ProductSalesRankItem = AdminSchemas['MallProductSalesRankItem']
export type ProductSalesRankResponse = AdminSchemas['MallProductSalesRankResponse']
export type AnalyticsDailyPoint = AdminSchemas['MallAnalyticsDailyPoint']
export type AnalyticsFunnel = AdminSchemas['MallAnalyticsFunnel']
export type AnalyticsMemberRankItem = AdminSchemas['MallAnalyticsMemberRankItem']
export type AnalyticsCouponRankItem = AdminSchemas['MallAnalyticsCouponRankItem']
export type AnalyticsGroupBuyRankItem = AdminSchemas['MallAnalyticsGroupBuyRankItem']
export type AnalyticsReportView = AdminSchemas['MallAnalyticsReportView']
export type AnalyticsRecomputeRequest = AdminSchemas['MallAnalyticsRecomputeRequest']
export type AnalyticsRecomputeResponse = AdminSchemas['MallAnalyticsRecomputeResponse']

// Light Ops Slots & Platform Agreements
export type OpsSlotType = AdminSchemas['MallOpsSlotType']
export type OpsSlotStatus = AdminSchemas['MallCategoryStatus']
export type OpsSlotView = AdminSchemas['MallOpsSlotView']
export type OpsSlotPage = AdminSchemas['MallOpsSlotPage']
export type UpsertOpsSlotRequest = AdminSchemas['MallUpsertOpsSlotRequest']
export type AgreementStatus = AdminSchemas['MallAgreementStatus']
export type PlatformAgreementView = AdminSchemas['MallPlatformAgreementView']
export type PlatformAgreementListResponse = AdminSchemas['MallAgreementListResponse']
export type UpsertAgreementRequest = AdminSchemas['MallUpsertAgreementRequest']

// System Health & Outbox Dead-Letter
export type OpsHealthSummaryView = AdminSchemas['MallOpsHealthSummaryView']
export type OutboxEventStatus = AdminSchemas['MallOutboxEventStatus']
export type OutboxEventFilterStatus = AdminSchemas['MallOutboxEventFilterStatus']
export type OutboxEventView = AdminSchemas['MallOutboxEventView']
export type OutboxEventPage = AdminSchemas['MallOutboxEventPage']
export type BatchRetryOutboxRequest = AdminSchemas['MallBatchRetryOutboxRequest']
export type BatchRetryOutboxResponse = AdminSchemas['MallBatchRetryOutboxResponse']

// Multi-channel Notification Templates & Delivery Logs
export type NotificationChannel = AdminSchemas['MallNotificationChannel']
export type NotificationDeliveryStatus = AdminSchemas['MallNotificationDeliveryStatus']
export type NotificationChannelStatusView = AdminSchemas['MallNotificationChannelStatusView']
export type NotificationTemplateView = AdminSchemas['MallNotificationTemplateView']
export type UpsertNotificationTemplateRequest = AdminSchemas['MallUpsertNotificationTemplateRequest']

// Risk Control: Blacklist, Captcha Switch, Rate Limit Policies
export type RiskDimension = AdminSchemas['MallRiskDimension']
export type RiskBlacklistStatus = AdminSchemas['MallRiskBlacklistStatus']
export type RiskBlacklistView = AdminSchemas['MallRiskBlacklistView']
export type RiskBlacklistPage = AdminSchemas['MallRiskBlacklistPage']
export type UpsertRiskBlacklistRequest = AdminSchemas['MallRiskBlacklistUpsertRequest']
export type RiskConfigView = AdminSchemas['MallRiskConfigView']
export type UpdateRiskConfigRequest = AdminSchemas['MallRiskConfigUpdateRequest']
export type RateLimitPolicyView = AdminSchemas['MallRateLimitPolicyView']
export type RiskAuditStatsView = AdminSchemas['MallRiskAuditStatsView']
export type RiskPoliciesResponse = AdminSchemas['MallRiskPoliciesResponse']
export type TestNotificationTemplateRequest = AdminSchemas['MallTestNotificationTemplateRequest']
export type TestNotificationTemplateResponse = AdminSchemas['MallTestNotificationTemplateResponse']
export type NotificationDeliveryLogView = AdminSchemas['MallNotificationDeliveryLogView']
export type NotificationDeliveryLogPage = AdminSchemas['MallNotificationDeliveryLogPage']

export function createAdminOpsApi({ client, tokenStore, fetchImpl, buildUrl }: AdminApiContext) {
  return {
    async getCaptcha(): Promise<CaptchaResponse> {
      return unwrapData(await client.GET('/api/v1/auth/captcha'))
    },
    async login(body: LoginRequest): Promise<TokensResponse> {
      return unwrapData(await client.POST('/api/v1/auth/login', { body }))
    },
    async logout(): Promise<void> {
      await client.POST('/api/v1/auth/logout')
    },
    async me(): Promise<CurrentUserResponse> {
      return unwrapData(await client.GET('/api/v1/auth/me'))
    },
    async listSystemModules(): Promise<SystemModule[]> {
      const res = unwrapData(await client.GET('/api/v1/system/modules'))
      return res.items
    },
    async listReconcileLogs(query?: { page?: number; pageSize?: number }): Promise<ReconcileLogPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/ops/reconcile-logs', {
          params: { query },
        }),
      )
    },
    async triggerReconcileNow(): Promise<ReconcileLogView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/ops/reconcile-now'))
    },

    // Payment Channels, Callbacks, Compensator & T+1 Bills
    async listPaymentChannels(): Promise<AdminPaymentChannelView[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/admin/payment-channels'))
      return res.items
    },
    async updatePaymentChannel(
      channelCode: string,
      body: UpdatePaymentChannelRequest,
    ): Promise<AdminPaymentChannelView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/payment-channels/{channelCode}', {
          params: { path: { channelCode } },
          body,
        }),
      )
    },
    async listPaymentCallbacks(query?: {
      page?: number
      pageSize?: number
      channelCode?: string
      verifyStatus?: 'VERIFIED' | 'SIGNATURE_FAILED' | 'DECRYPT_FAILED' | 'PARSE_FAILED'
      bizNo?: string
    }): Promise<PaymentCallbackLogPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/payment-callbacks', {
          params: { query },
        }),
      )
    },
    async triggerPaymentCompensate(): Promise<PaymentCompensateResponse> {
      return unwrapData(await client.POST('/api/v1/mall/admin/payment-compensate-now'))
    },
    async reconcileChannelBill(body: ReconcileChannelBillRequest): Promise<ChannelBillBatchView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/channel-bills/reconcile', { body }),
      )
    },
    async listChannelBills(query?: {
      page?: number
      pageSize?: number
      channelCode?: string
    }): Promise<ChannelBillBatchPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/channel-bills', {
          params: { query },
        }),
      )
    },
    async listChannelBillItems(
      batchNo: string,
      query?: {
        page?: number
        pageSize?: number
        reconcileStatus?: 'MATCHED' | 'AMOUNT_MISMATCH' | 'LOCAL_MISSING' | 'CHANNEL_MISSING'
      },
    ): Promise<ChannelBillItemPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/channel-bills/{batchNo}/items', {
          params: { path: { batchNo }, query },
        }),
      )
    },

    // Members
    async listMembers(query?: {
      page?: number
      pageSize?: number
      status?: MemberStatus
      mobile?: string
      tagId?: string
      groupId?: string
    }): Promise<MemberPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/members', {
          params: { query },
        }),
      )
    },
    async updateMemberStatus(
      id: string,
      body: MemberStatusUpdateRequest,
    ): Promise<MemberView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/members/{id}/status', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async listMemberTags(): Promise<MemberTagView[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/admin/member-tags'))
      return res.items
    },
    async createMemberTag(body: MemberTagSaveRequest): Promise<MemberTagView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/member-tags', { body }))
    },
    async updateMemberTag(id: string, body: MemberTagSaveRequest): Promise<MemberTagView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/member-tags/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async deleteMemberTag(id: string): Promise<MemberDeleteResponse> {
      return unwrapData(
        await client.DELETE('/api/v1/mall/admin/member-tags/{id}', {
          params: { path: { id } },
        }),
      )
    },
    async listMemberGroups(): Promise<MemberGroupView[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/admin/member-groups'))
      return res.items
    },
    async createMemberGroup(body: MemberGroupSaveRequest): Promise<MemberGroupView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/member-groups', { body }))
    },
    async updateMemberGroup(id: string, body: MemberGroupSaveRequest): Promise<MemberGroupView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/member-groups/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async deleteMemberGroup(id: string): Promise<MemberDeleteResponse> {
      return unwrapData(
        await client.DELETE('/api/v1/mall/admin/member-groups/{id}', {
          params: { path: { id } },
        }),
      )
    },
    async batchBindMemberTag(id: string, body: MemberBindingBatchRequest): Promise<MemberBindingBatchResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/member-tags/{id}/bindings', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async batchBindMemberGroup(id: string, body: MemberBindingBatchRequest): Promise<MemberBindingBatchResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/member-groups/{id}/bindings', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async listMemberAuditLogs(query?: {
      page?: number
      pageSize?: number
      targetType?: 'TAG' | 'GROUP' | 'COUPON_GRANT'
      targetId?: string
    }): Promise<MemberAuditPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/member-audit-logs', {
          params: { query },
        }),
      )
    },
    async getMemberDetail(id: string): Promise<AdminMemberDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/members/{id}', {
          params: { path: { id } },
        }),
      )
    },
    async listMemberOrders(id: string, query?: { page?: number; pageSize?: number }): Promise<MemberOrderBriefPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/members/{id}/orders', {
          params: { path: { id }, query },
        }),
      )
    },
    async listMemberAfterSales(
      id: string,
      query?: { page?: number; pageSize?: number },
    ): Promise<MemberAfterSaleBriefPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/members/{id}/after-sales', {
          params: { path: { id }, query },
        }),
      )
    },
    async listMemberCoupons(id: string): Promise<MemberCouponBriefView[]> {
      const res = unwrapData(
        await client.GET('/api/v1/mall/admin/members/{id}/coupons', {
          params: { path: { id } },
        }),
      )
      return res.items
    },

    // Financial Overview & Streaming CSV Exports
    async getFinancialOverview(query?: {
      from?: string
      to?: string
      merchantId?: string
    }): Promise<FinancialOverviewView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/analytics/overview', {
          params: { query },
        }),
      )
    },
    async listProductSales(query?: {
      from?: string
      to?: string
      merchantId?: string
      limit?: number
    }): Promise<ProductSalesRankResponse> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/analytics/product-sales', {
          params: { query },
        }),
      )
    },
    async getAnalyticsReport(query?: {
      from?: string
      to?: string
      merchantId?: string
    }): Promise<AnalyticsReportView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/analytics/report', {
          params: { query },
        }),
      )
    },
    async recomputeAnalytics(body: AnalyticsRecomputeRequest = {}): Promise<AnalyticsRecomputeResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/analytics/recompute', {
          body,
        }),
      )
    },
    async exportOrdersCsv(query?: {
      status?: OrderStatus
      merchantId?: string
      from?: string
      to?: string
      bom?: boolean
    }) {
      const qs = new URLSearchParams()
      if (query?.status) qs.set('status', query.status)
      if (query?.merchantId) qs.set('merchantId', query.merchantId)
      if (query?.from) qs.set('from', query.from)
      if (query?.to) qs.set('to', query.to)
      if (query?.bom !== undefined) qs.set('bom', String(query.bom))
      const suffix = qs.toString()
      const url = buildUrl(`/api/v1/mall/admin/orders/export.csv${suffix ? `?${suffix}` : ''}`)
      return downloadCsvWithAuth({
        url,
        tokenStore,
        fetch: fetchImpl,
        defaultFilename: 'mall-orders.csv',
      })
    },

    async listArticles(page = 1) {
      return unwrapData(await client.GET('/api/v1/mall/admin/articles', { params: { query: { page } } }))
    },
    async saveArticle(body: AdminSchemas['MallArticleDraft']) {
      return unwrapData(await client.POST('/api/v1/mall/admin/articles', { body }))
    },
    async changeArticleStatus(id: string, version: number, status: 'PUBLISHED' | 'OFFLINE') {
      return unwrapData(await client.PUT('/api/v1/mall/admin/articles/{id}/status', { params: { path: { id } }, body: { status, version } }))
    },
    async saveArticleCategory(body: AdminSchemas['MallArticleCategory']) {
      return unwrapData(await client.POST('/api/v1/mall/admin/article-categories', { body }))
    },
    async deleteArticleCategory(id: string) {
      return unwrapData(await client.DELETE('/api/v1/mall/admin/article-categories/{id}', { params: { path: { id } } }))
    },
    // Home layout (Phase G3/G4)
    async getHomeLayout(): Promise<MallLayoutState> {
      return unwrapData(await client.GET('/api/v1/mall/admin/home-layout'))
    },
    async saveHomeLayout(body: AdminSchemas['MallLayoutDraft']): Promise<MallLayoutView> {
      return unwrapData(await client.PUT('/api/v1/mall/admin/home-layout', { body }))
    },
    async issueLayoutTicket(version: number): Promise<AdminSchemas['MallLayoutTicket']> {
      return unwrapData(await client.POST('/api/v1/mall/admin/home-layout/preview-ticket', { body: { version } }))
    },
    async publishHomeLayout(body: AdminSchemas['MallLayoutPublish']): Promise<MallLayoutView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/home-layout/publish', { body }))
    },
    // Light Ops Slots & Platform Agreements
    async listOpsSlots(query?: {
      slotType?: OpsSlotType
      status?: OpsSlotStatus
      page?: number
      pageSize?: number
    }): Promise<OpsSlotPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/ops/slots', {
          params: { query },
        }),
      )
    },
    async createOpsSlot(body: UpsertOpsSlotRequest): Promise<OpsSlotView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/ops/slots', { body }),
      )
    },
    async updateOpsSlot(id: string, body: UpsertOpsSlotRequest): Promise<OpsSlotView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/ops/slots/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async deleteOpsSlot(id: string): Promise<{ deleted: boolean }> {
      return unwrapData(
        await client.DELETE('/api/v1/mall/admin/ops/slots/{id}', {
          params: { path: { id } },
        }),
      )
    },
    async listAgreements(): Promise<PlatformAgreementListResponse> {
      return unwrapData(await client.GET('/api/v1/mall/admin/agreements'))
    },
    async upsertAgreement(
      agreementCode: string,
      body: UpsertAgreementRequest,
    ): Promise<PlatformAgreementView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/agreements/{agreementCode}', {
          params: { path: { agreementCode } },
          body,
        }),
      )
    },

    // System Health & Outbox Dead-Letter Governance
    async getOpsHealthSummary(): Promise<OpsHealthSummaryView> {
      return unwrapData(await client.GET('/api/v1/mall/admin/ops/health-summary'))
    },
    async listOutboxEvents(query?: {
      page?: number
      pageSize?: number
      status?: OutboxEventFilterStatus
      topic?: string
      bizKey?: string
    }): Promise<OutboxEventPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/ops/outbox-events', {
          params: { query },
        }),
      )
    },
    async retryOutboxEvent(id: string): Promise<OutboxEventView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/ops/outbox-events/{id}/retry', {
          params: { path: { id } },
        }),
      )
    },
    async batchRetryOutboxEvents(body: BatchRetryOutboxRequest): Promise<BatchRetryOutboxResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/ops/outbox-events/batch-retry', {
          body,
        }),
      )
    },

    // Notifications
    async getNotificationUnreadCount(): Promise<{ unreadCount: number }> {
      return unwrapData(await client.GET('/api/v1/mall/admin/notifications/unread-count'))
    },
    async listNotifications(query?: {
      page?: number
      pageSize?: number
      unreadOnly?: boolean
      eventType?: string
    }) {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/notifications', {
          params: { query },
        }),
      )
    },
    async markNotificationRead(notificationId: string) {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/notifications/{notificationId}/read', {
          params: { path: { notificationId } },
        }),
      )
    },
    async markAllNotificationsRead(eventType?: string): Promise<{ updatedCount: number }> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/notifications/read-all', {
          body: eventType ? { eventType } : {},
        }),
      )
    },
    async listNotificationChannels(): Promise<NotificationChannelStatusView[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/admin/notifications/channels'))
      return res.items
    },
    async listNotificationTemplates(query?: {
      eventType?: string
      channel?: NotificationChannel
    }): Promise<NotificationTemplateView[]> {
      const res = unwrapData(
        await client.GET('/api/v1/mall/admin/notifications/templates', {
          params: { query },
        }),
      )
      return res.items
    },
    async upsertNotificationTemplate(
      eventType: string,
      channel: NotificationChannel,
      body: UpsertNotificationTemplateRequest,
    ): Promise<NotificationTemplateView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/notifications/templates/{eventType}/{channel}', {
          params: { path: { eventType, channel } },
          body,
        }),
      )
    },
    async testNotificationTemplate(
      eventType: string,
      channel: NotificationChannel,
      body?: TestNotificationTemplateRequest,
    ): Promise<TestNotificationTemplateResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/notifications/templates/{eventType}/{channel}/test', {
          params: { path: { eventType, channel } },
          body: body ?? {},
        }),
      )
    },
    async listNotificationDeliveryLogs(query?: {
      page?: number
      pageSize?: number
      channel?: NotificationChannel
      status?: NotificationDeliveryStatus
      eventType?: string
      bizNo?: string
    }): Promise<NotificationDeliveryLogPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/notifications/delivery-logs', {
          params: { query },
        }),
      )
    },
    async retryNotificationDeliveryLog(logId: string): Promise<NotificationDeliveryLogView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/notifications/delivery-logs/{logId}/retry', {
          params: { path: { logId } },
        }),
      )
    },
    async listRiskBlacklist(query?: {
      dimension?: RiskDimension
      status?: RiskBlacklistStatus
      keyword?: string
      page?: number
      pageSize?: number
    }): Promise<RiskBlacklistPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/risk/blacklist', {
          params: { query },
        }),
      )
    },
    async upsertRiskBlacklist(body: UpsertRiskBlacklistRequest): Promise<RiskBlacklistView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/risk/blacklist', {
          body,
        }),
      )
    },
    async deleteRiskBlacklist(id: string): Promise<{ deleted: boolean; id: string }> {
      return unwrapData(
        await client.DELETE('/api/v1/mall/admin/risk/blacklist/{id}', {
          params: { path: { id } },
        }),
      )
    },
    async getRiskConfig(): Promise<RiskConfigView> {
      return unwrapData(await client.GET('/api/v1/mall/admin/risk/config'))
    },
    async updateRiskConfig(body: UpdateRiskConfigRequest): Promise<RiskConfigView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/risk/config', {
          body,
        }),
      )
    },
    async getRiskPolicies(): Promise<RiskPoliciesResponse> {
      return unwrapData(await client.GET('/api/v1/mall/admin/risk/policies'))
    },
  }
}
