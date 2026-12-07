import {
  createRealmClient,
  createRealmTokenStore,
  downloadCsvWithAuth,
  parseApiError,
  unwrapData,
  type B2b2cComponents,
  type B2b2cPaths,
  type RealmTokenStore,
  type StorageLike,
} from '@ledgermall/api'

export type AdminSchemas = B2b2cComponents['schemas']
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

// Categories
export type CategoryView = AdminSchemas['MallCategoryView']
export type CategoryCreateRequest = AdminSchemas['MallCategoryCreateRequest']
export type CategoryUpdateRequest = AdminSchemas['MallCategoryUpdateRequest']

// Products & Inventory
export type SpuView = AdminSchemas['MallSpuView']
export type SpuDetailView = AdminSchemas['MallSpuDetailView']
export type SpuPage = AdminSchemas['MallSpuPage']
export type SpuCreateRequest = AdminSchemas['MallSpuCreateRequest']
export type SpuUpdateRequest = AdminSchemas['MallSpuUpdateRequest']
export type SkuCreateRequest = AdminSchemas['MallSkuCreateRequest']
export type AdminSkuView = AdminSchemas['MallAdminSkuView']
export type SpuAuditRequest = AdminSchemas['MallSpuAuditRequest']
export type SpuSaleStatusRequest = AdminSchemas['MallSpuSaleStatusRequest']
export type SaleStatus = AdminSchemas['MallSaleStatus']
export type AuditStatus = AdminSchemas['MallAuditStatus']
export type ItemType = AdminSchemas['MallItemType']
export type InventoryView = AdminSchemas['MallInventoryView']
export type InventoryAdjustRequest = AdminSchemas['MallInventoryAdjustRequest']
export type InventoryAdjustResponse = AdminSchemas['MallInventoryAdjustResponse']
export type InventoryLogView = AdminSchemas['MallInventoryLogView']
export type InventoryLogPage = AdminSchemas['MallInventoryLogPage']

// Orders & Shipments
export type OrderStatus = AdminSchemas['MallOrderStatus']
export type OrderView = AdminSchemas['MallOrderView']
export type OrderItemView = AdminSchemas['MallOrderItemView']
export type OrderPromoAllocationView = AdminSchemas['MallOrderPromoAllocationView']
export type OrderDetailView = AdminSchemas['MallOrderDetailView']
export type OrderPage = AdminSchemas['MallOrderPage']
export type CreateShipmentRequest = AdminSchemas['MallCreateShipmentRequest']
export type ShipmentDetailView = AdminSchemas['MallShipmentDetailView']
export type ExpressCarrierView = AdminSchemas['MallExpressCarrierView']
export type LogisticsTrackNodeView = AdminSchemas['MallLogisticsTrackNodeView']
export type LogisticsTrackResponse = AdminSchemas['MallLogisticsTrackResponse']
export type MediaPresignRequest = AdminSchemas['MallMediaPresignRequest']
export type MediaPresignResponse = AdminSchemas['MallMediaPresignResponse']
export type MediaConfirmRequest = AdminSchemas['MallMediaConfirmRequest']
export type MediaAssetView = AdminSchemas['MallMediaAssetView']

// After-sales
export type AfterSaleStatus = AdminSchemas['MallAfterSaleStatus']
export type AfterSaleView = AdminSchemas['MallAfterSaleView']
export type AfterSaleDetailView = AdminSchemas['MallAfterSaleDetailView']
export type AfterSalePage = AdminSchemas['MallAfterSalePage']
export type ReviewAfterSaleRequest = AdminSchemas['MallReviewAfterSaleRequest']
export type ConfirmReturnReceiptRequest = AdminSchemas['MallConfirmReturnReceiptRequest']
export type ArbitrateAfterSaleRequest = AdminSchemas['MallArbitrateAfterSaleRequest']

// Coupons & Shipping Templates
export type CouponDiscountType = AdminSchemas['MallCouponDiscountType']
export type FundingParty = AdminSchemas['MallFundingParty']
export type CouponTemplateStatus = AdminSchemas['MallCouponTemplateStatus']
export type CouponTemplateView = AdminSchemas['MallCouponTemplateView']
export type CouponTemplatePage = AdminSchemas['MallCouponTemplatePage']
export type CreateCouponTemplateRequest = AdminSchemas['MallCreateCouponTemplateRequest']
export type ShippingChargeType = AdminSchemas['MallShippingChargeType']
export type ShippingTemplateStatus = AdminSchemas['MallShippingTemplateStatus']
export type ShippingTemplateRuleInput = AdminSchemas['MallShippingTemplateRuleInput']
export type ShippingTemplateDetailView = AdminSchemas['MallShippingTemplateDetailView']
export type ShippingTemplateDetailPage = AdminSchemas['MallShippingTemplateDetailPage']
export type ShippingTemplateCreateRequest = AdminSchemas['MallShippingTemplateCreateRequest']
export type ShippingTemplateUpdateRequest = AdminSchemas['MallShippingTemplateUpdateRequest']

// Members
export type MemberStatus = AdminSchemas['MallMemberStatus']
export type MemberStatusUpdateRequest = AdminSchemas['MallMemberStatusUpdateRequest']
export type MemberView = AdminSchemas['MallMemberView']
export type MemberPage = AdminSchemas['MallMemberPage']

// Guarantees, Reviews & Analytics
export type GuaranteeServiceStatus = AdminSchemas['MallGuaranteeServiceStatus']
export type GuaranteeServiceView = AdminSchemas['MallGuaranteeServiceView']
export type GuaranteeServiceCreateRequest = AdminSchemas['MallGuaranteeServiceCreateRequest']
export type GuaranteeServiceUpdateRequest = AdminSchemas['MallGuaranteeServiceUpdateRequest']
export type ReviewStatus = AdminSchemas['MallReviewStatus']
export type ProductReviewView = AdminSchemas['MallProductReviewView']
export type ProductReviewPage = AdminSchemas['MallProductReviewPage']
export type FinancialOverviewTrendPoint = AdminSchemas['MallFinancialOverviewTrendPoint']
export type FinancialOverviewView = AdminSchemas['MallFinancialOverviewView']
export type ProductSalesRankItem = AdminSchemas['MallProductSalesRankItem']
export type ProductSalesRankResponse = AdminSchemas['MallProductSalesRankResponse']

// Slice S3: Seckill, Distribution, Ops Slots & Platform Agreements
export type SeckillActivityStatus = AdminSchemas['MallSeckillActivityStatus']
export type SeckillItemStatus = AdminSchemas['MallSeckillItemStatus']
export type SeckillItemView = AdminSchemas['MallSeckillItemView']
export type SeckillActivityView = AdminSchemas['MallSeckillActivityView']
export type SeckillActivityDetailView = AdminSchemas['MallSeckillActivityDetail']
export type SeckillActivityPage = AdminSchemas['MallSeckillActivityPage']
export type CreateSeckillActivityRequest = AdminSchemas['MallCreateSeckillActivityRequest']
export type UpdateSeckillActivityRequest = AdminSchemas['MallUpdateSeckillActivityRequest']
export type UpsertSeckillItemRequest = AdminSchemas['MallUpsertSeckillItemRequest']

export type DistributorStatus = AdminSchemas['MallDistributorStatus']
export type DistributionOrderStatus = AdminSchemas['MallDistributionOrderStatus']
export type DistributionConfigView = AdminSchemas['MallDistributionConfigView']
export type UpdateDistributionConfigRequest = AdminSchemas['MallUpdateDistributionConfigRequest']
export type DistributorView = AdminSchemas['MallDistributorView']
export type DistributorPage = AdminSchemas['MallDistributorPage']
export type DistributionOrderView = AdminSchemas['MallDistributionOrderView']
export type DistributionOrderPage = AdminSchemas['MallDistributionOrderPage']

export type OpsSlotType = AdminSchemas['MallOpsSlotType']
export type OpsSlotStatus = AdminSchemas['MallCategoryStatus']
export type OpsSlotView = AdminSchemas['MallOpsSlotView']
export type OpsSlotPage = AdminSchemas['MallOpsSlotPage']
export type UpsertOpsSlotRequest = AdminSchemas['MallUpsertOpsSlotRequest']

export type AgreementStatus = AdminSchemas['MallAgreementStatus']
export type PlatformAgreementView = AdminSchemas['MallPlatformAgreementView']
export type PlatformAgreementListResponse = AdminSchemas['MallAgreementListResponse']
export type UpsertAgreementRequest = AdminSchemas['MallUpsertAgreementRequest']

export interface CreateAdminApiOptions {
  baseUrl?: string
  storage?: StorageLike
  fetch?: typeof globalThis.fetch
  onUnauthorized?: () => void
  tokenStore?: RealmTokenStore
}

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

  return {
    tokenStore,
    clientOptions,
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

    // Categories
    async listCategories(): Promise<CategoryView[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/admin/categories'))
      return res.items
    },
    async createCategory(body: CategoryCreateRequest): Promise<CategoryView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/categories', { body }))
    },
    async updateCategory(id: string, body: CategoryUpdateRequest): Promise<CategoryView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/categories/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },

    // Products & Inventory
    async listSpus(query?: {
      page?: number
      pageSize?: number
      merchantId?: string
      saleStatus?: SaleStatus
      auditStatus?: AuditStatus
      categoryId?: string
      keyword?: string
    }): Promise<SpuPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/spus', {
          params: { query },
        }),
      )
    },
    async getSpu(id: string): Promise<SpuDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/spus/{id}', {
          params: { path: { id } },
        }),
      )
    },
    async createSpu(body: SpuCreateRequest): Promise<SpuDetailView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/spus', { body }))
    },
    async updateSpu(id: string, body: SpuUpdateRequest): Promise<SpuDetailView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/spus/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async addSku(spuId: string, body: SkuCreateRequest): Promise<AdminSkuView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/spus/{id}/skus', {
          params: { path: { id: spuId } },
          body,
        }),
      )
    },
    async publishSpu(id: string): Promise<SpuDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/spus/{id}/publish', {
          params: { path: { id } },
        }),
      )
    },
    async auditSpu(id: string, body: SpuAuditRequest): Promise<SpuDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/spus/{id}/audit', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async changeSpuSaleStatus(id: string, body: SpuSaleStatusRequest): Promise<SpuDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/spus/{id}/sale-status', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async getInventory(skuId: string): Promise<InventoryView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/inventory/{skuId}', {
          params: { path: { skuId } },
        }),
      )
    },
    async adjustInventory(skuId: string, body: InventoryAdjustRequest): Promise<InventoryAdjustResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/inventory/{skuId}/adjust', {
          params: { path: { skuId } },
          body,
        }),
      )
    },
    async listInventoryLogs(skuId: string, query?: { page?: number; pageSize?: number }): Promise<InventoryLogPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/inventory/{skuId}/logs', {
          params: { path: { skuId }, query },
        }),
      )
    },

    // Orders & Shipments
    async listOrders(query?: {
      status?: OrderStatus
      merchantId?: string
      orderNo?: string
      payOrderNo?: string
      page?: number
      pageSize?: number
    }): Promise<OrderPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/orders', {
          params: { query },
        }),
      )
    },
    async getOrder(orderNo: string): Promise<OrderDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/orders/{orderNo}', {
          params: { path: { orderNo } },
        }),
      )
    },
    async listOrderShipments(orderNo: string): Promise<ShipmentDetailView[]> {
      const res = unwrapData(
        await client.GET('/api/v1/mall/admin/orders/{orderNo}/shipments', {
          params: { path: { orderNo } },
        }),
      )
      return res.items
    },
    async createShipment(orderNo: string, body: CreateShipmentRequest): Promise<ShipmentDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/orders/{orderNo}/shipments', {
          params: { path: { orderNo } },
          body,
        }),
      )
    },
    async listExpressCarriers(query?: {
      keyword?: string
      showOnly?: boolean
    }): Promise<ExpressCarrierView[]> {
      const res = unwrapData(
        await client.GET('/api/v1/mall/express-carriers', {
          params: { query },
        }),
      )
      return res.items
    },
    async getShipmentTracks(
      orderNo: string,
      shipmentNo: string,
      refresh = false,
    ): Promise<LogisticsTrackResponse> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/orders/{orderNo}/shipments/{shipmentNo}/tracks', {
          params: { path: { orderNo, shipmentNo }, query: refresh ? { refresh: true } : undefined },
        }),
      )
    },
    async presignMedia(body: MediaPresignRequest): Promise<MediaPresignResponse> {
      return unwrapData(await client.POST('/api/v1/mall/admin/media/presign', { body }))
    },
    async confirmMedia(body: MediaConfirmRequest): Promise<MediaAssetView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/media/confirm', { body }))
    },
    async streamUploadMedia(
      file: Blob,
      fileName: string,
      contentType: string,
      bizTag = 'admin',
    ): Promise<MediaAssetView> {
      const token = tokenStore.getAccessToken()
      const headers: Record<string, string> = {
        Accept: 'application/json',
        'Content-Type': contentType || file.type || 'application/octet-stream',
        'X-File-Name': encodeURIComponent(fileName || 'upload.bin'),
      }
      if (token) {
        headers.Authorization = `Bearer ${token}`
      }
      const response = await fetchImpl(
        buildUrl(`/api/v1/mall/admin/media/stream-upload?bizTag=${encodeURIComponent(bizTag)}`),
        {
          method: 'POST',
          headers,
          body: file,
        },
      )
      const rawText = await response.text()
      let parsed: unknown = null
      if (rawText) {
        try {
          parsed = JSON.parse(rawText)
        } catch {
          parsed = { message: rawText }
        }
      }
      if (!response.ok) {
        throw parseApiError(response.status, parsed)
      }
      return parsed as MediaAssetView
    },

    // After-sales
    async listAfterSales(query?: {
      status?: AfterSaleStatus
      merchantId?: string
      orderNo?: string
      afterSaleNo?: string
      page?: number
      pageSize?: number
    }): Promise<AfterSalePage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/after-sales', {
          params: { query },
        }),
      )
    },
    async getAfterSale(afterSaleNo: string): Promise<AfterSaleDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/after-sales/{afterSaleNo}', {
          params: { path: { afterSaleNo } },
        }),
      )
    },
    async merchantReviewAfterSale(afterSaleNo: string, body: ReviewAfterSaleRequest): Promise<AfterSaleDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/after-sales/{afterSaleNo}/merchant-review', {
          params: { path: { afterSaleNo } },
          body,
        }),
      )
    },
    async confirmReturnReceipt(
      afterSaleNo: string,
      body?: ConfirmReturnReceiptRequest,
    ): Promise<AfterSaleDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/after-sales/{afterSaleNo}/confirm-receipt', {
          params: { path: { afterSaleNo } },
          body,
        }),
      )
    },
    async arbitrateAfterSale(afterSaleNo: string, body: ArbitrateAfterSaleRequest): Promise<AfterSaleDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/after-sales/{afterSaleNo}/arbitrate', {
          params: { path: { afterSaleNo } },
          body,
        }),
      )
    },
    async retryAfterSaleRefund(afterSaleNo: string): Promise<AfterSaleDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/after-sales/{afterSaleNo}/retry-refund', {
          params: { path: { afterSaleNo } },
        }),
      )
    },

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

    // Shipping Templates
    async listShippingTemplates(query?: {
      merchantId?: string
      status?: ShippingTemplateStatus
      page?: number
      pageSize?: number
    }): Promise<ShippingTemplateDetailPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/shipping-templates', {
          params: { query },
        }),
      )
    },
    async createShippingTemplate(body: ShippingTemplateCreateRequest): Promise<ShippingTemplateDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/shipping-templates', { body }),
      )
    },
    async updateShippingTemplate(
      id: string,
      body: ShippingTemplateUpdateRequest,
    ): Promise<ShippingTemplateDetailView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/shipping-templates/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },

    // Members
    async listMembers(query?: {
      page?: number
      pageSize?: number
      status?: MemberStatus
      mobile?: string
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

    // Guarantees
    async listGuarantees(query?: { status?: GuaranteeServiceStatus }): Promise<GuaranteeServiceView[]> {
      const res = unwrapData(
        await client.GET('/api/v1/mall/admin/guarantees', {
          params: { query },
        }),
      )
      return res.items
    },
    async createGuarantee(body: GuaranteeServiceCreateRequest): Promise<GuaranteeServiceView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/guarantees', { body }))
    },
    async updateGuarantee(id: string, body: GuaranteeServiceUpdateRequest): Promise<GuaranteeServiceView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/guarantees/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async bindSpuGuarantees(spuId: string, guaranteeIds: string[]): Promise<SpuDetailView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/spus/{id}/guarantees', {
          params: { path: { id: spuId } },
          body: { guaranteeIds },
        }),
      )
    },

    // Reviews
    async listReviews(query?: {
      page?: number
      pageSize?: number
      spuId?: string
      merchantId?: string
      status?: ReviewStatus
    }): Promise<ProductReviewPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/reviews', {
          params: { query },
        }),
      )
    },
    async replyReview(reviewNo: string, reply: string): Promise<ProductReviewView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/reviews/{reviewNo}/reply', {
          params: { path: { reviewNo } },
          body: { reply },
        }),
      )
    },
    async updateReviewStatus(reviewNo: string, status: ReviewStatus): Promise<ProductReviewView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/reviews/{reviewNo}/status', {
          params: { path: { reviewNo } },
          body: { status },
        }),
      )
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

    // Slice S3: Seckill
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

    // Slice S3: Two-Level Distribution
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

    // Slice S3: Light Ops Slots & Platform Agreements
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
  }
}

export type AdminApi = ReturnType<typeof createAdminApi>
