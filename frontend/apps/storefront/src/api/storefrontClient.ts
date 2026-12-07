import {
  createRealmClient,
  createRealmTokenStore,
  parseApiError,
  unwrapData,
  type B2b2cComponents,
  type B2b2cPaths,
  type RealmTokenStore,
  type StorageLike,
} from '@ledgermall/api'

export type MallSchemas = B2b2cComponents['schemas']

export type MallChannel = MallSchemas['MallChannel']
export type MemberRegisterRequest = MallSchemas['MallMemberRegisterRequest']
export type MemberLoginRequest = MallSchemas['MallMemberLoginRequest']
export type MemberLoginResponse = MallSchemas['MallMemberLoginResponse']
export type MemberView = MallSchemas['MallMemberView']

export type CategoryTreeNode = MallSchemas['MallCategoryTreeNode']
export type SpuView = MallSchemas['MallSpuView']
export type SpuPage = MallSchemas['MallSpuPage']
export type StoreSkuView = MallSchemas['MallStoreSkuView']
export type StoreSpuDetailView = MallSchemas['MallStoreSpuDetailView']

export type CartItemView = MallSchemas['MallCartItemView']
export type CartView = MallSchemas['MallCartView']
export type UpsertCartItemRequest = MallSchemas['MallUpsertCartItemRequest']

export type UserCouponStatus = MallSchemas['MallUserCouponStatus']
export type UserCouponView = MallSchemas['MallUserCouponView']
export type CouponTemplateView = MallSchemas['MallCouponTemplateView']
export type CouponTemplatePage = MallSchemas['MallCouponTemplatePage']

export type PreviewOrderRequest = MallSchemas['MallPreviewOrderRequest']
export type OrderPreviewResponse = MallSchemas['MallOrderPreviewResponse']
export type OrderPreviewGroupView = MallSchemas['MallOrderPreviewGroupView']
export type PlaceOrderRequest = MallSchemas['MallPlaceOrderRequest']
export type PlaceOrderResponse = MallSchemas['MallPlaceOrderResponse']
export type PayOrderView = MallSchemas['MallPayOrderView']
export type OrderStatus = MallSchemas['MallOrderStatus']
export type OrderView = MallSchemas['MallOrderView']
export type OrderItemView = MallSchemas['MallOrderItemView']
export type OrderPromoAllocationView = MallSchemas['MallOrderPromoAllocationView']
export type OrderDetailView = MallSchemas['MallOrderDetailView']
export type OrderPage = MallSchemas['MallOrderPage']
export type PaymentCallbackResponse = MallSchemas['MallPaymentCallbackResponse']
export type PaymentChannelView = MallSchemas['MallPublicPaymentChannelView']
export type PaymentChannelListResponse = MallSchemas['MallPublicPaymentChannelListResponse']
export type PayOrderDetailResponse = MallSchemas['MallPayOrderDetailResponse']
export type PaymentTradeType = Exclude<MallSchemas['MallPlaceOrderRequest']['tradeType'], null | undefined>
export type ShipmentDetailView = MallSchemas['MallShipmentDetailView']

export type SpuSortOrder = 'NEWEST' | 'PRICE_ASC' | 'PRICE_DESC' | 'SALES_DESC'
export type StoreShopView = MallSchemas['MallStoreShopView']
export type RegionNodeView = MallSchemas['MallRegionNodeView']
export type RegionTreeResponse = MallSchemas['MallRegionTreeResponse']
export type ExpressCarrierView = MallSchemas['MallExpressCarrierView']
export type MemberAddressView = MallSchemas['MallMemberAddressView']
export type MemberAddressListResponse = MallSchemas['MallMemberAddressListResponse']
export type SaveMemberAddressRequest = MallSchemas['MallSaveMemberAddressRequest']
export type FavoriteStatusView = MallSchemas['MallFavoriteStatusView']
export type LogisticsTrackNodeView = MallSchemas['MallLogisticsTrackNodeView']
export type LogisticsTrackResponse = MallSchemas['MallLogisticsTrackResponse']
export type MediaPresignRequest = MallSchemas['MallMediaPresignRequest']
export type MediaPresignResponse = MallSchemas['MallMediaPresignResponse']
export type MediaConfirmRequest = MallSchemas['MallMediaConfirmRequest']
export type MediaAssetView = MallSchemas['MallMediaAssetView']

export type AfterSaleType = MallSchemas['MallAfterSaleType']
export type AfterSaleStatus = MallSchemas['MallAfterSaleStatus']
export type AfterSaleView = MallSchemas['MallAfterSaleView']
export type AfterSaleDetailView = MallSchemas['MallAfterSaleDetailView']
export type AfterSalePage = MallSchemas['MallAfterSalePage']
export type ApplyAfterSaleRequest = MallSchemas['MallApplyAfterSaleRequest']
export type ReturnShipmentRequest = MallSchemas['MallReturnShipmentRequest']
export type EscalateAfterSaleRequest = MallSchemas['MallEscalateAfterSaleRequest']

export type GuaranteeServiceView = MallSchemas['MallGuaranteeServiceView']
export type GuaranteeServiceListResponse = MallSchemas['MallGuaranteeServiceListResponse']
export type ProductReviewView = MallSchemas['MallProductReviewView']
export type ReviewSummaryView = MallSchemas['MallReviewSummaryView']
export type ProductReviewPage = MallSchemas['MallProductReviewPage']
export type StoreProductReviewPage = MallSchemas['MallStoreProductReviewPage']
export type CreateOrderReviewRequest = MallSchemas['MallCreateOrderReviewRequest']
export type B2b2cShopCategoryTreeNode = MallSchemas['MallB2b2cShopCategoryTreeNode']
export type B2b2cShopCategoryTreeResponse = MallSchemas['MallB2b2cShopCategoryTreeResponse']

// Slice S3: Seckill, Distribution, Light Ops Slots & Agreements
export type SeckillActivityStatus = MallSchemas['MallSeckillActivityStatus']
export type SeckillItemStatus = MallSchemas['MallSeckillItemStatus']
export type SeckillItemView = MallSchemas['MallSeckillItemView']
export type SeckillActivityView = MallSchemas['MallSeckillActivityView']
export type SeckillActivityDetailView = MallSchemas['MallSeckillActivityDetail']
export type SeckillActivityListResponse = MallSchemas['MallSeckillActivityListResponse']
export type PlaceSeckillOrderRequest = MallSchemas['MallPlaceSeckillOrderRequest']
export type BindReferrerRequest = MallSchemas['MallBindReferrerRequest']
export type DistributorView = MallSchemas['MallDistributorView']
export type DistributionOrderStatus = MallSchemas['MallDistributionOrderStatus']
export type DistributionOrderView = MallSchemas['MallDistributionOrderView']
export type DistributionOrderPage = MallSchemas['MallDistributionOrderPage']
export type OpsSlotType = MallSchemas['MallOpsSlotType']
export type OpsSlotView = MallSchemas['MallOpsSlotView']
export type OpsSlotListResponse = MallSchemas['MallOpsSlotListResponse']
export type PlatformAgreementView = MallSchemas['MallPlatformAgreementView']
export type PlatformAgreementListResponse = MallSchemas['MallAgreementListResponse']

export type DeploymentPath = 'b2c' | 'b2b2c'

export interface StorefrontProbeResult {
  deploymentPath: DeploymentPath
  b2cLoyaltyEnabled: boolean
}

export interface CreateStorefrontApiOptions {
  baseUrl?: string
  storage?: StorageLike
  fetch?: typeof globalThis.fetch
  onUnauthorized?: () => void
  tokenStore?: RealmTokenStore
}

export function createStorefrontApi(options: CreateStorefrontApiOptions = {}) {
  const baseUrl = options.baseUrl ?? ''
  const fetchImpl = options.fetch ?? globalThis.fetch.bind(globalThis)
  const tokenStore: RealmTokenStore =
    options.tokenStore ?? createRealmTokenStore('member', options.storage)

  const clientOptions = {
    baseUrl,
    storage: options.storage,
    fetch: options.fetch,
    onUnauthorized: options.onUnauthorized,
    tokenStore,
  }

  const client = createRealmClient<B2b2cPaths>({
    realm: 'member',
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
    clientOptions,

    /**
     * Probes deployment path at startup strictly via `/api/v1/mall/admin/merchants`:
     * - 401/403 (or 2xx) => `b2b2c` (`b2cLoyaltyEnabled = false`, zero calls to `/api/v1/mall/b2c/*`)
     * - 404 => `b2c` (`b2cLoyaltyEnabled = true`)
     * - Network error / 5xx => throws so UI can show retryable degraded notice
     */
    async probeStorefrontPath(): Promise<StorefrontProbeResult> {
      const res = await fetchImpl(buildUrl('/api/v1/mall/admin/merchants'), {
        method: 'GET',
        headers: { Accept: 'application/json' },
      })

      if (res.status === 401 || res.status === 403 || res.ok) {
        return {
          deploymentPath: 'b2b2c',
          b2cLoyaltyEnabled: false,
        }
      }

      if (res.status === 404) {
        return {
          deploymentPath: 'b2c',
          b2cLoyaltyEnabled: true,
        }
      }

      throw new Error(`部署路径探测失败（HTTP ${res.status}）`)
    },

    // Auth & Member
    async register(body: MemberRegisterRequest): Promise<MemberView> {
      return unwrapData(await client.POST('/api/v1/mall/auth/register', { body }))
    },
    async login(body: MemberLoginRequest): Promise<MemberLoginResponse> {
      return unwrapData(await client.POST('/api/v1/mall/auth/login', { body }))
    },
    async logout(): Promise<void> {
      await client.POST('/api/v1/mall/auth/logout')
    },
    async me(): Promise<MemberView> {
      return unwrapData(await client.GET('/api/v1/mall/members/me'))
    },

    // Public Catalog
    async listCategories(): Promise<CategoryTreeNode[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/categories'))
      return res.items
    },
    async listSpus(query?: {
      page?: number
      pageSize?: number
      categoryId?: string
      merchantId?: string
      keyword?: string
      sort?: SpuSortOrder
    }): Promise<SpuPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/spus', {
          params: { query },
        }),
      )
    },
    async getSpuDetail(id: string): Promise<StoreSpuDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/spus/{id}', {
          params: { path: { id } },
        }),
      )
    },
    async getShop(merchantId: string): Promise<StoreShopView> {
      return unwrapData(
        await client.GET('/api/v1/mall/shops/{merchantId}', {
          params: { path: { merchantId } },
        }),
      )
    },
    async listShopSpus(
      merchantId: string,
      query?: {
        page?: number
        pageSize?: number
        categoryId?: string
        keyword?: string
        sort?: SpuSortOrder
      },
    ): Promise<SpuPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/shops/{merchantId}/spus', {
          params: { path: { merchantId }, query },
        }),
      )
    },
    async getRegionTree(): Promise<RegionTreeResponse> {
      return unwrapData(await client.GET('/api/v1/mall/regions/tree'))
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

    // Member Address Book
    async listAddresses(): Promise<MemberAddressListResponse> {
      return unwrapData(await client.GET('/api/v1/mall/addresses'))
    },
    async createAddress(body: SaveMemberAddressRequest): Promise<MemberAddressView> {
      return unwrapData(await client.POST('/api/v1/mall/addresses', { body }))
    },
    async updateAddress(id: string, body: SaveMemberAddressRequest): Promise<MemberAddressView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/addresses/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async deleteAddress(id: string): Promise<MemberAddressListResponse> {
      return unwrapData(
        await client.DELETE('/api/v1/mall/addresses/{id}', {
          params: { path: { id } },
        }),
      )
    },
    async setDefaultAddress(id: string): Promise<MemberAddressView> {
      return unwrapData(
        await client.POST('/api/v1/mall/addresses/{id}/default', {
          params: { path: { id } },
        }),
      )
    },

    // Favorites
    async listFavorites(query?: { page?: number; pageSize?: number }): Promise<SpuPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/favorites', {
          params: { query },
        }),
      )
    },
    async getFavoriteStatus(spuId: string): Promise<FavoriteStatusView> {
      return unwrapData(
        await client.GET('/api/v1/mall/favorites/{spuId}', {
          params: { path: { spuId } },
        }),
      )
    },
    async addFavorite(spuId: string): Promise<FavoriteStatusView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/favorites/{spuId}', {
          params: { path: { spuId } },
        }),
      )
    },
    async removeFavorite(spuId: string): Promise<FavoriteStatusView> {
      return unwrapData(
        await client.DELETE('/api/v1/mall/favorites/{spuId}', {
          params: { path: { spuId } },
        }),
      )
    },

    // Cart
    async getCart(): Promise<CartView> {
      return unwrapData(await client.GET('/api/v1/mall/cart'))
    },
    async upsertCartItem(body: UpsertCartItemRequest): Promise<CartView> {
      return unwrapData(await client.PUT('/api/v1/mall/cart/items', { body }))
    },
    async removeCartItem(skuId: string): Promise<CartView> {
      return unwrapData(
        await client.DELETE('/api/v1/mall/cart/items/{skuId}', {
          params: { path: { skuId } },
        }),
      )
    },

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

    // Orders & Payments
    async listPaymentChannels(): Promise<PaymentChannelView[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/payment-channels'))
      return res.items
    },
    async getPayOrder(payOrderNo: string): Promise<PayOrderDetailResponse> {
      return unwrapData(
        await client.GET('/api/v1/mall/pay-orders/{payOrderNo}', {
          params: { path: { payOrderNo } },
        }),
      )
    },
    async previewOrder(body: PreviewOrderRequest): Promise<OrderPreviewResponse> {
      return unwrapData(await client.POST('/api/v1/mall/orders/preview', { body }))
    },
    async placeOrder(body: PlaceOrderRequest): Promise<PlaceOrderResponse> {
      return unwrapData(await client.POST('/api/v1/mall/orders', { body }))
    },
    async listMyOrders(query?: {
      status?: OrderStatus
      orderNo?: string
      payOrderNo?: string
      page?: number
      pageSize?: number
    }): Promise<OrderPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/orders', {
          params: { query },
        }),
      )
    },
    async getMyOrder(orderNo: string): Promise<OrderDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/orders/{orderNo}', {
          params: { path: { orderNo } },
        }),
      )
    },
    async cancelPayOrder(payOrderNo: string): Promise<PayOrderView> {
      return unwrapData(
        await client.POST('/api/v1/mall/pay-orders/{payOrderNo}/cancel', {
          params: { path: { payOrderNo } },
        }),
      )
    },
    async confirmBalancePayment(payOrderNo: string): Promise<PaymentCallbackResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/pay-orders/{payOrderNo}/pay-balance', {
          params: { path: { payOrderNo } },
        }),
      )
    },
    async completeOrder(orderNo: string): Promise<OrderDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/orders/{orderNo}/complete', {
          params: { path: { orderNo } },
        }),
      )
    },
    async listMyOrderShipments(orderNo: string): Promise<ShipmentDetailView[]> {
      const res = unwrapData(
        await client.GET('/api/v1/mall/orders/{orderNo}/shipments', {
          params: { path: { orderNo } },
        }),
      )
      return res.items
    },
    async sendMockPaymentCallback(
      channel: string,
      rawBody: string,
      signature: string,
    ): Promise<PaymentCallbackResponse> {
      const url = buildUrl(`/api/v1/mall/payments/callback/${encodeURIComponent(channel)}`)
      const response = await fetchImpl(url, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Accept: 'application/json',
          'X-Mall-Signature': signature,
        },
        body: rawBody,
      })
      const text = await response.text()
      let parsed: unknown = undefined
      if (text) {
        try {
          parsed = JSON.parse(text)
        } catch {
          parsed = { message: text }
        }
      }
      if (!response.ok) {
        throw parseApiError(response.status, parsed)
      }
      return parsed as PaymentCallbackResponse
    },

    async getMyShipmentTracks(
      orderNo: string,
      shipmentNo: string,
      refresh = false,
    ): Promise<LogisticsTrackResponse> {
      return unwrapData(
        await client.GET('/api/v1/mall/orders/{orderNo}/shipments/{shipmentNo}/tracks', {
          params: { path: { orderNo, shipmentNo }, query: refresh ? { refresh: true } : undefined },
        }),
      )
    },
    async presignMedia(body: MediaPresignRequest): Promise<MediaPresignResponse> {
      return unwrapData(await client.POST('/api/v1/mall/media/presign', { body }))
    },
    async confirmMedia(body: MediaConfirmRequest): Promise<MediaAssetView> {
      return unwrapData(await client.POST('/api/v1/mall/media/confirm', { body }))
    },
    async streamUploadMedia(
      file: Blob,
      fileName: string,
      contentType: string,
      bizTag = 'storefront',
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
      const query = `?bizTag=${encodeURIComponent(bizTag)}`
      const response = await fetchImpl(buildUrl(`/api/v1/mall/media/stream-upload${query}`), {
        method: 'POST',
        headers,
        body: file,
      })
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
    async applyAfterSale(body: ApplyAfterSaleRequest): Promise<AfterSaleDetailView> {
      return unwrapData(await client.POST('/api/v1/mall/after-sales', { body }))
    },
    async listMyAfterSales(query?: {
      status?: AfterSaleStatus
      orderNo?: string
      afterSaleNo?: string
      page?: number
      pageSize?: number
    }): Promise<AfterSalePage> {
      return unwrapData(
        await client.GET('/api/v1/mall/after-sales', {
          params: { query },
        }),
      )
    },
    async getMyAfterSale(afterSaleNo: string): Promise<AfterSaleDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/after-sales/{afterSaleNo}', {
          params: { path: { afterSaleNo } },
        }),
      )
    },
    async cancelAfterSale(afterSaleNo: string): Promise<AfterSaleDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/after-sales/{afterSaleNo}/cancel', {
          params: { path: { afterSaleNo } },
        }),
      )
    },
    async submitReturnShipment(
      afterSaleNo: string,
      body: ReturnShipmentRequest,
    ): Promise<AfterSaleDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/after-sales/{afterSaleNo}/return-shipment', {
          params: { path: { afterSaleNo } },
          body,
        }),
      )
    },
    async escalateAfterSale(
      afterSaleNo: string,
      body?: EscalateAfterSaleRequest,
    ): Promise<AfterSaleDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/after-sales/{afterSaleNo}/escalate', {
          params: { path: { afterSaleNo } },
          body: body ?? {},
        }),
      )
    },

    // Guarantees & Product Reviews
    async listStoreGuarantees(): Promise<GuaranteeServiceListResponse> {
      return unwrapData(await client.GET('/api/v1/mall/guarantees'))
    },
    async listSpuReviews(
      spuId: string,
      query?: {
        rating?: number
        page?: number
        pageSize?: number
      },
    ): Promise<StoreProductReviewPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/spus/{id}/reviews', {
          params: { path: { id: spuId }, query },
        }),
      )
    },
    async createOrderReview(
      orderNo: string,
      body: CreateOrderReviewRequest,
    ): Promise<ProductReviewView> {
      return unwrapData(
        await client.POST('/api/v1/mall/orders/{orderNo}/reviews', {
          params: { path: { orderNo } },
          body,
        }),
      )
    },
    async listMyReviews(query?: {
      orderNo?: string
      page?: number
      pageSize?: number
    }): Promise<ProductReviewPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/reviews/me', {
          params: { query },
        }),
      )
    },

    // B2B2C exclusive shop categories & category-filtered SPU listing
    async listB2b2cShopCategories(merchantId: string): Promise<B2b2cShopCategoryTreeResponse> {
      return unwrapData(
        await client.GET('/api/v1/mall/b2b2c/shops/{merchantId}/categories', {
          params: { path: { merchantId } },
        }),
      )
    },
    async listB2b2cShopSpus(
      merchantId: string,
      query?: {
        merchantCategoryId?: string
        keyword?: string
        sort?: SpuSortOrder
        page?: number
        pageSize?: number
      },
    ): Promise<SpuPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/b2b2c/shops/{merchantId}/spus', {
          params: { path: { merchantId }, query },
        }),
      )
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

    // Slice S3: Ops Slots & Platform Agreements
    async listStoreOpsSlots(slotType?: OpsSlotType): Promise<OpsSlotListResponse> {
      return unwrapData(
        await client.GET('/api/v1/mall/ops/slots', {
          params: { query: slotType ? { slotType } : undefined },
        }),
      )
    },
    async listStoreAgreements(): Promise<PlatformAgreementListResponse> {
      return unwrapData(await client.GET('/api/v1/mall/agreements'))
    },
    async getStoreAgreement(agreementCode: string): Promise<PlatformAgreementView> {
      return unwrapData(
        await client.GET('/api/v1/mall/agreements/{agreementCode}', {
          params: { path: { agreementCode } },
        }),
      )
    },
  }
}

export type StorefrontApi = ReturnType<typeof createStorefrontApi>
