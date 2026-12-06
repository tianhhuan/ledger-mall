import {
  createRealmClient,
  createRealmTokenStore,
  downloadCsvWithAuth,
  hasModule,
  parseApiError,
  unwrapData,
  type B2b2cComponents,
  type B2b2cPaths,
  type RealmTokenStore,
  type StorageLike,
} from '@ledgermall/api'

export type MerchantSchemas = B2b2cComponents['schemas']

export type SystemModule = MerchantSchemas['SystemModule']
export type SystemModuleListResponse = MerchantSchemas['SystemModuleListResponse']

export type MerchantRole = MerchantSchemas['MallB2b2cMerchantRole']
export type ApplicationStatus = MerchantSchemas['MallB2b2cApplicationStatus']
export type SubmitApplicationRequest = MerchantSchemas['MallB2b2cSubmitApplicationRequest']
export type ApplicationView = MerchantSchemas['MallB2b2cApplicationView']
export type ApplicationResult = MerchantSchemas['MallB2b2cApplicationResult']

export type MerchantLoginRequest = MerchantSchemas['MallMerchantLoginRequest']
export type MerchantLoginResponse = MerchantSchemas['MallMerchantLoginResponse']
export type MerchantMeResponse = MerchantSchemas['MallMerchantMeResponse']
export type MerchantOperatorView = MerchantSchemas['MallMerchantOperatorView']
export type CreateOperatorRequest = MerchantSchemas['MallMerchantCreateOperatorRequest']
export type UpdateOperatorStatusRequest = MerchantSchemas['MallMerchantUpdateOperatorStatusRequest']
export type MerchantView = MerchantSchemas['MallB2b2cMerchantView']
export type LedgerBalanceView = MerchantSchemas['MallB2b2cLedgerBalanceView']

export type CategoryTreeNode = MerchantSchemas['MallCategoryTreeNode']
export type SpuView = MerchantSchemas['MallSpuView']
export type SpuDetailView = MerchantSchemas['MallSpuDetailView']
export type SpuPage = MerchantSchemas['MallSpuPage']
export type SpuCreateRequest = MerchantSchemas['MallSpuCreateRequest']
export type SpuUpdateRequest = MerchantSchemas['MallSpuUpdateRequest']
export type MerchantSpuSaleStatusRequest = MerchantSchemas['MallMerchantSpuSaleStatusRequest']
export type SkuCreateRequest = MerchantSchemas['MallSkuCreateRequest']
export type AdminSkuView = MerchantSchemas['MallAdminSkuView']
export type SaleStatus = MerchantSchemas['MallSaleStatus']
export type AuditStatus = MerchantSchemas['MallAuditStatus']
export type ItemType = MerchantSchemas['MallItemType']
export type StoreSpuDetailView = MerchantSchemas['MallStoreSpuDetailView']

export type InventoryView = MerchantSchemas['MallInventoryView']
export type InventoryAdjustRequest = MerchantSchemas['MallInventoryAdjustRequest']
export type InventoryAdjustResponse = MerchantSchemas['MallInventoryAdjustResponse']
export type InventoryLogView = MerchantSchemas['MallInventoryLogView']
export type InventoryLogPage = MerchantSchemas['MallInventoryLogPage']

export type ShippingChargeType = MerchantSchemas['MallShippingChargeType']
export type ShippingTemplateStatus = MerchantSchemas['MallShippingTemplateStatus']
export type ShippingTemplateRuleInput = MerchantSchemas['MallShippingTemplateRuleInput']
export type ShippingTemplateDetailView = MerchantSchemas['MallShippingTemplateDetailView']
export type ShippingTemplateDetailPage = MerchantSchemas['MallShippingTemplateDetailPage']
export type ShippingTemplateCreateRequest = MerchantSchemas['MallShippingTemplateCreateRequest']
export type ShippingTemplateUpdateRequest = MerchantSchemas['MallShippingTemplateUpdateRequest']

export type CouponDiscountType = MerchantSchemas['MallCouponDiscountType']
export type CouponTemplateStatus = MerchantSchemas['MallCouponTemplateStatus']
export type CouponTemplateView = MerchantSchemas['MallCouponTemplateView']
export type CouponTemplatePage = MerchantSchemas['MallCouponTemplatePage']
export type CreateCouponTemplateRequest = MerchantSchemas['MallCreateCouponTemplateRequest']

export type OrderStatus = MerchantSchemas['MallOrderStatus']
export type OrderView = MerchantSchemas['MallOrderView']
export type OrderItemView = MerchantSchemas['MallOrderItemView']
export type OrderDetailView = MerchantSchemas['MallOrderDetailView']
export type OrderPage = MerchantSchemas['MallOrderPage']
export type CreateShipmentRequest = MerchantSchemas['MallCreateShipmentRequest']
export type ShipmentItemInput = MerchantSchemas['MallShipmentItemInput']
export type ShipmentDetailView = MerchantSchemas['MallShipmentDetailView']
export type ExpressCarrierView = MerchantSchemas['MallExpressCarrierView']
export type LogisticsTrackNodeView = MerchantSchemas['MallLogisticsTrackNodeView']
export type LogisticsTrackResponse = MerchantSchemas['MallLogisticsTrackResponse']
export type MediaPresignRequest = MerchantSchemas['MallMediaPresignRequest']
export type MediaPresignResponse = MerchantSchemas['MallMediaPresignResponse']
export type MediaConfirmRequest = MerchantSchemas['MallMediaConfirmRequest']
export type MediaAssetView = MerchantSchemas['MallMediaAssetView']

export type AfterSaleDecision = MerchantSchemas['MallAfterSaleDecision']
export type AfterSaleStatus = MerchantSchemas['MallAfterSaleStatus']
export type AfterSaleView = MerchantSchemas['MallAfterSaleView']
export type AfterSalePage = MerchantSchemas['MallAfterSalePage']
export type AfterSaleDetailView = MerchantSchemas['MallAfterSaleDetailView']
export type ReviewAfterSaleRequest = MerchantSchemas['MallReviewAfterSaleRequest']
export type ConfirmReturnReceiptRequest = MerchantSchemas['MallConfirmReturnReceiptRequest']

export type SettlementStatus = MerchantSchemas['MallB2b2cSettlementStatus']
export type SettlementView = MerchantSchemas['MallB2b2cSettlementView']
export type SettlementItemView = MerchantSchemas['MallB2b2cSettlementItemView']
export type SettlementDetailView = MerchantSchemas['MallB2b2cSettlementDetailView']
export type SettlementPage = MerchantSchemas['MallB2b2cSettlementPage']

export type WithdrawalStatus = MerchantSchemas['MallB2b2cWithdrawalStatus']
export type WithdrawalView = MerchantSchemas['MallB2b2cWithdrawalView']
export type WithdrawalLogView = MerchantSchemas['MallB2b2cWithdrawalLogView']
export type WithdrawalDetailView = MerchantSchemas['MallB2b2cWithdrawalDetailView']
export type WithdrawalPage = MerchantSchemas['MallB2b2cWithdrawalPage']
export type ApplyWithdrawalRequest = MerchantSchemas['MallMerchantApplyWithdrawalRequest']
export type PayoutChannelType = MerchantSchemas['MallB2b2cPayoutChannelType']
export type PayoutAccountView = MerchantSchemas['MallB2b2cPayoutAccountView']
export type PayoutAccountListResponse = MerchantSchemas['MallB2b2cPayoutAccountListResponse']
export type CreatePayoutAccountRequest = MerchantSchemas['MallMerchantCreatePayoutAccountRequest']
export type UpdatePayoutAccountRequest = MerchantSchemas['MallMerchantUpdatePayoutAccountRequest']
export type RemarkRequest = MerchantSchemas['MallB2b2cRemarkRequest']
export type DebtChangeType = MerchantSchemas['MallB2b2cDebtChangeType']
export type MerchantDebtLogView = MerchantSchemas['MallB2b2cMerchantDebtLogView']
export type MerchantDebtSummaryView = MerchantSchemas['MallB2b2cMerchantDebtSummaryView']
export type MerchantDepositSummaryView = MerchantSchemas['MallB2b2cMerchantDepositSummaryView']
export type ShopCategoryView = MerchantSchemas['MallB2b2cShopCategoryView']
export type ShopCategoryTreeNode = MerchantSchemas['MallB2b2cShopCategoryTreeNode']
export type ShopCategoryCreateRequest = MerchantSchemas['MallB2b2cShopCategoryCreateRequest']
export type ShopCategoryUpdateRequest = MerchantSchemas['MallB2b2cShopCategoryUpdateRequest']
export type GuaranteeServiceView = MerchantSchemas['MallGuaranteeServiceView']
export type ReviewStatus = MerchantSchemas['MallReviewStatus']
export type ProductReviewView = MerchantSchemas['MallProductReviewView']
export type ProductReviewPage = MerchantSchemas['MallProductReviewPage']
export type FinancialOverviewView = MerchantSchemas['MallFinancialOverviewView']
export type ProductSalesRankItem = MerchantSchemas['MallProductSalesRankItem']
export type ProductSalesRankResponse = MerchantSchemas['MallProductSalesRankResponse']

export interface ModuleProbeResult {
  b2b2cEnabled: boolean
  modules: SystemModule[]
  source: 'system-modules' | 'route-probe'
}

export interface CreateMerchantApiOptions {
  baseUrl?: string
  storage?: StorageLike
  fetch?: typeof globalThis.fetch
  onUnauthorized?: () => void
  tokenStore?: RealmTokenStore
}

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

  return {
    tokenStore,

    /**
     * Probes deployment path at startup without triggering merchant token eviction
     * and without calling any `/api/v1/mall/merchant/*` or onboarding endpoint.
     */
    async probeB2b2cAvailability(): Promise<ModuleProbeResult> {
      const modulesRes = await fetchImpl(buildUrl('/api/v1/system/modules'), {
        method: 'GET',
        headers: { Accept: 'application/json' },
      })

      if (modulesRes.ok) {
        const body = (await modulesRes.json()) as Partial<SystemModuleListResponse>
        const modules = Array.isArray(body.items) ? body.items : []
        return {
          b2b2cEnabled: hasModule(modules, 'mall-b2b2c'),
          modules,
          source: 'system-modules',
        }
      }

      // Real ledger-gate Fat-Jars require Admin bearerAuth on `/api/v1/system/modules` (401).
      // Fall back to safe non-merchant route existence probing:
      // - Path A (b2c) mounts `/api/v1/mall/b2c/loyalty/me` (401 without member token)
      // - Path B (b2b2c) mounts `/api/v1/mall/admin/merchants` (401 without admin token) and returns 404 on b2c route
      if (modulesRes.status === 401 || modulesRes.status === 403) {
        const b2cRes = await fetchImpl(buildUrl('/api/v1/mall/b2c/loyalty/me'), {
          method: 'GET',
          headers: { Accept: 'application/json' },
        })
        if (b2cRes.status !== 404) {
          return {
            b2b2cEnabled: false,
            modules: [],
            source: 'route-probe',
          }
        }
        const b2b2cRes = await fetchImpl(buildUrl('/api/v1/mall/admin/merchants'), {
          method: 'GET',
          headers: { Accept: 'application/json' },
        })
        return {
          b2b2cEnabled: b2b2cRes.status !== 404,
          modules: [],
          source: 'route-probe',
        }
      }

      throw new Error(`模块探测失败（HTTP ${modulesRes.status}）`)
    },

    // Public onboarding
    async submitOnboardingApplication(body: SubmitApplicationRequest): Promise<ApplicationResult> {
      return unwrapData(
        await client.POST('/api/v1/mall/b2b2c/onboarding/applications', { body }),
      )
    },

    // Merchant auth
    async login(body: MerchantLoginRequest): Promise<MerchantLoginResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/auth/login', { body }),
      )
    },
    async logout(): Promise<void> {
      await client.POST('/api/v1/mall/merchant/auth/logout')
    },
    async me(): Promise<MerchantMeResponse> {
      return unwrapData(await client.GET('/api/v1/mall/merchant/me'))
    },

    // Sub-operators (OWNER only)
    async createOperator(body: CreateOperatorRequest): Promise<MerchantOperatorView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/operators', { body }),
      )
    },
    async updateOperatorStatus(
      operatorId: string,
      body: UpdateOperatorStatusRequest,
    ): Promise<MerchantOperatorView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/operators/{operatorId}/status', {
          params: { path: { operatorId } },
          body,
        }),
      )
    },

    // Catalog & Products
    async listCategories(): Promise<CategoryTreeNode[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/categories'))
      return res.items
    },
    async listSpus(query?: {
      page?: number
      pageSize?: number
      saleStatus?: SaleStatus
      auditStatus?: AuditStatus
      categoryId?: string
      keyword?: string
    }): Promise<SpuPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/spus', {
          params: { query },
        }),
      )
    },
    async createSpu(body: SpuCreateRequest): Promise<SpuDetailView> {
      return unwrapData(await client.POST('/api/v1/mall/merchant/spus', { body }))
    },
    async getSpu(id: string): Promise<SpuDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/spus/{id}', {
          params: { path: { id } },
        }),
      )
    },
    async updateSpu(id: string, body: SpuUpdateRequest): Promise<SpuDetailView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/merchant/spus/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async addSku(spuId: string, body: SkuCreateRequest): Promise<AdminSkuView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/spus/{id}/skus', {
          params: { path: { id: spuId } },
          body,
        }),
      )
    },
    async publishSpu(id: string): Promise<SpuDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/spus/{id}/publish', {
          params: { path: { id } },
        }),
      )
    },
    async changeSpuSaleStatus(
      id: string,
      body: MerchantSpuSaleStatusRequest,
    ): Promise<SpuDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/spus/{id}/sale-status', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async getStoreSpuDetail(id: string): Promise<StoreSpuDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/spus/{id}', {
          params: { path: { id } },
        }),
      )
    },

    // Inventory
    async getInventory(skuId: string): Promise<InventoryView> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/inventory/{skuId}', {
          params: { path: { skuId } },
        }),
      )
    },
    async adjustInventory(
      skuId: string,
      body: InventoryAdjustRequest,
    ): Promise<InventoryAdjustResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/inventory/{skuId}/adjust', {
          params: { path: { skuId } },
          body,
        }),
      )
    },
    async listInventoryLogs(
      skuId: string,
      query?: { page?: number; pageSize?: number },
    ): Promise<InventoryLogPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/inventory/{skuId}/logs', {
          params: { path: { skuId }, query },
        }),
      )
    },

    // Shipping templates
    async listShippingTemplates(query?: {
      page?: number
      pageSize?: number
      status?: ShippingTemplateStatus
    }): Promise<ShippingTemplateDetailPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/shipping-templates', {
          params: { query },
        }),
      )
    },
    async createShippingTemplate(
      body: ShippingTemplateCreateRequest,
    ): Promise<ShippingTemplateDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/shipping-templates', { body }),
      )
    },
    async updateShippingTemplate(
      id: string,
      body: ShippingTemplateUpdateRequest,
    ): Promise<ShippingTemplateDetailView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/merchant/shipping-templates/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },

    // Coupon templates (MERCHANT funded only, platformShareBps=0)
    async listCouponTemplates(query?: {
      page?: number
      pageSize?: number
      status?: CouponTemplateStatus
    }): Promise<CouponTemplatePage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/coupon-templates', {
          params: { query },
        }),
      )
    },
    async createCouponTemplate(
      body: CreateCouponTemplateRequest,
    ): Promise<CouponTemplateView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/coupon-templates', { body }),
      )
    },

    // Orders & Shipments
    async listOrders(query?: {
      page?: number
      pageSize?: number
      status?: OrderStatus
      orderNo?: string
      payOrderNo?: string
    }): Promise<OrderPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/orders', {
          params: { query },
        }),
      )
    },
    async getOrder(orderNo: string): Promise<OrderDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/orders/{orderNo}', {
          params: { path: { orderNo } },
        }),
      )
    },
    async listOrderShipments(orderNo: string): Promise<ShipmentDetailView[]> {
      const res = unwrapData(
        await client.GET('/api/v1/mall/merchant/orders/{orderNo}/shipments', {
          params: { path: { orderNo } },
        }),
      )
      return res.items
    },
    async createShipment(
      orderNo: string,
      body: CreateShipmentRequest,
    ): Promise<ShipmentDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/orders/{orderNo}/shipments', {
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
        await client.GET('/api/v1/mall/merchant/orders/{orderNo}/shipments/{shipmentNo}/tracks', {
          params: { path: { orderNo, shipmentNo }, query: refresh ? { refresh: true } : undefined },
        }),
      )
    },
    async presignMedia(body: MediaPresignRequest): Promise<MediaPresignResponse> {
      return unwrapData(await client.POST('/api/v1/mall/merchant/media/presign', { body }))
    },
    async confirmMedia(body: MediaConfirmRequest): Promise<MediaAssetView> {
      return unwrapData(await client.POST('/api/v1/mall/merchant/media/confirm', { body }))
    },
    async streamUploadMedia(
      file: Blob,
      fileName: string,
      contentType: string,
      bizTag = 'merchant',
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
        buildUrl(`/api/v1/mall/merchant/media/stream-upload?bizTag=${encodeURIComponent(bizTag)}`),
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
      page?: number
      pageSize?: number
      status?: AfterSaleStatus
      orderNo?: string
      afterSaleNo?: string
    }): Promise<AfterSalePage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/after-sales', {
          params: { query },
        }),
      )
    },
    async getAfterSale(afterSaleNo: string): Promise<AfterSaleDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/after-sales/{afterSaleNo}', {
          params: { path: { afterSaleNo } },
        }),
      )
    },
    async reviewAfterSale(
      afterSaleNo: string,
      body: ReviewAfterSaleRequest,
    ): Promise<AfterSaleDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/after-sales/{afterSaleNo}/review', {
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
        await client.POST('/api/v1/mall/merchant/after-sales/{afterSaleNo}/confirm-receipt', {
          params: { path: { afterSaleNo } },
          body: body ?? {},
        }),
      )
    },
    async retryAfterSaleRefund(afterSaleNo: string): Promise<AfterSaleDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/after-sales/{afterSaleNo}/retry-refund', {
          params: { path: { afterSaleNo } },
        }),
      )
    },

    // Settlements (OWNER / FINANCE)
    async listSettlements(query?: {
      page?: number
      pageSize?: number
      status?: SettlementStatus
    }): Promise<SettlementPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/settlements', {
          params: { query },
        }),
      )
    },
    async confirmSettlement(settlementNo: string): Promise<SettlementDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/settlements/{settlementNo}/confirm', {
          params: { path: { settlementNo } },
        }),
      )
    },

    // Payout Accounts & Withdrawals (OWNER / FINANCE)
    async listPayoutAccounts(): Promise<PayoutAccountView[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/merchant/payout-accounts'))
      return res.items
    },
    async createPayoutAccount(body: CreatePayoutAccountRequest): Promise<PayoutAccountView> {
      return unwrapData(await client.POST('/api/v1/mall/merchant/payout-accounts', { body }))
    },
    async updatePayoutAccount(
      accountNo: string,
      body: UpdatePayoutAccountRequest,
    ): Promise<PayoutAccountView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/merchant/payout-accounts/{accountNo}', {
          params: { path: { accountNo } },
          body,
        }),
      )
    },
    async disablePayoutAccount(accountNo: string): Promise<PayoutAccountView> {
      return unwrapData(
        await client.DELETE('/api/v1/mall/merchant/payout-accounts/{accountNo}', {
          params: { path: { accountNo } },
        }),
      )
    },
    async setDefaultPayoutAccount(accountNo: string): Promise<PayoutAccountView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/payout-accounts/{accountNo}/default', {
          params: { path: { accountNo } },
        }),
      )
    },
    async listWithdrawals(query?: {
      page?: number
      pageSize?: number
      status?: WithdrawalStatus
    }): Promise<WithdrawalPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/withdrawals', {
          params: { query },
        }),
      )
    },
    async applyWithdrawal(body: ApplyWithdrawalRequest): Promise<WithdrawalDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/withdrawals', { body }),
      )
    },
    async cancelWithdrawal(
      withdrawalNo: string,
      body?: RemarkRequest,
    ): Promise<WithdrawalDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/withdrawals/{withdrawalNo}/cancel', {
          params: { path: { withdrawalNo } },
          body: body ?? {},
        }),
      )
    },
    async getDebt(query?: { page?: number; pageSize?: number }): Promise<MerchantDebtSummaryView> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/debt', {
          params: { query },
        }),
      )
    },
    async getDeposit(query?: { page?: number; pageSize?: number }): Promise<MerchantDepositSummaryView> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/deposit', {
          params: { query },
        }),
      )
    },
    async listStoreGuarantees(): Promise<GuaranteeServiceView[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/guarantees'))
      return res.items
    },
    async bindSpuGuarantees(spuId: string, guaranteeIds: string[]): Promise<SpuDetailView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/merchant/spus/{id}/guarantees', {
          params: { path: { id: spuId } },
          body: { guaranteeIds },
        }),
      )
    },
    async listShopCategories(): Promise<ShopCategoryTreeNode[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/merchant/shop-categories'))
      return res.items
    },
    async createShopCategory(body: ShopCategoryCreateRequest): Promise<ShopCategoryView> {
      return unwrapData(await client.POST('/api/v1/mall/merchant/shop-categories', { body }))
    },
    async updateShopCategory(id: string, body: ShopCategoryUpdateRequest): Promise<ShopCategoryView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/merchant/shop-categories/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async bindSpuShopCategories(spuId: string, merchantCategoryIds: string[]): Promise<ShopCategoryTreeNode[]> {
      const res = unwrapData(
        await client.PUT('/api/v1/mall/merchant/spus/{id}/shop-categories', {
          params: { path: { id: spuId } },
          body: { merchantCategoryIds },
        }),
      )
      return res.items
    },
    async listReviews(query?: {
      page?: number
      pageSize?: number
      spuId?: string
      status?: ReviewStatus
    }): Promise<ProductReviewPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/reviews', {
          params: { query },
        }),
      )
    },
    async replyReview(reviewNo: string, reply: string): Promise<ProductReviewView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/reviews/{reviewNo}/reply', {
          params: { path: { reviewNo } },
          body: { reply },
        }),
      )
    },
    async getFinancialOverview(query?: {
      from?: string
      to?: string
    }): Promise<FinancialOverviewView> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/analytics/overview', {
          params: { query },
        }),
      )
    },
    async listProductSales(query?: {
      from?: string
      to?: string
      limit?: number
    }): Promise<ProductSalesRankResponse> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/analytics/product-sales', {
          params: { query },
        }),
      )
    },
    async exportOrdersCsv(query?: {
      status?: OrderStatus
      from?: string
      to?: string
      bom?: boolean
    }) {
      const qs = new URLSearchParams()
      if (query?.status) qs.set('status', query.status)
      if (query?.from) qs.set('from', query.from)
      if (query?.to) qs.set('to', query.to)
      if (query?.bom !== undefined) qs.set('bom', String(query.bom))
      const suffix = qs.toString()
      return downloadCsvWithAuth({
        url: buildUrl(`/api/v1/mall/merchant/orders/export.csv${suffix ? `?${suffix}` : ''}`),
        tokenStore,
        fetch: fetchImpl,
        defaultFilename: 'merchant-orders.csv',
      })
    },
    async exportSettlementsCsv(query?: {
      status?: SettlementStatus
      from?: string
      to?: string
      bom?: boolean
    }) {
      const qs = new URLSearchParams()
      if (query?.status) qs.set('status', query.status)
      if (query?.from) qs.set('from', query.from)
      if (query?.to) qs.set('to', query.to)
      if (query?.bom !== undefined) qs.set('bom', String(query.bom))
      const suffix = qs.toString()
      return downloadCsvWithAuth({
        url: buildUrl(`/api/v1/mall/merchant/settlements/export.csv${suffix ? `?${suffix}` : ''}`),
        tokenStore,
        fetch: fetchImpl,
        defaultFilename: 'merchant-settlements.csv',
      })
    },
  }
}

export type MerchantApi = ReturnType<typeof createMerchantApi>
