import { unwrapData } from '@ledgermall/api'
import type { MerchantApiContext, MerchantSchemas } from './shared'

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

export type AfterSaleDecision = MerchantSchemas['MallAfterSaleDecision']
export type AfterSaleStatus = MerchantSchemas['MallAfterSaleStatus']
export type AfterSaleView = MerchantSchemas['MallAfterSaleView']
export type AfterSalePage = MerchantSchemas['MallAfterSalePage']
export type AfterSaleDetailView = MerchantSchemas['MallAfterSaleDetailView']
export type ReviewAfterSaleRequest = MerchantSchemas['MallReviewAfterSaleRequest']
export type ConfirmReturnReceiptRequest = MerchantSchemas['MallConfirmReturnReceiptRequest']

export function createMerchantTradeApi({ client }: MerchantApiContext) {
  return {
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
  }
}
