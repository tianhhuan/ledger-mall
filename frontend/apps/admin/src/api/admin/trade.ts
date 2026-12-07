import { unwrapData } from '@ledgermall/api'
import type { AdminApiContext, AdminSchemas } from './shared'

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

// After-sales
export type AfterSaleStatus = AdminSchemas['MallAfterSaleStatus']
export type AfterSaleView = AdminSchemas['MallAfterSaleView']
export type AfterSaleDetailView = AdminSchemas['MallAfterSaleDetailView']
export type AfterSalePage = AdminSchemas['MallAfterSalePage']
export type ReviewAfterSaleRequest = AdminSchemas['MallReviewAfterSaleRequest']
export type ConfirmReturnReceiptRequest = AdminSchemas['MallConfirmReturnReceiptRequest']
export type ArbitrateAfterSaleRequest = AdminSchemas['MallArbitrateAfterSaleRequest']

// Shipping Templates
export type ShippingChargeType = AdminSchemas['MallShippingChargeType']
export type ShippingTemplateStatus = AdminSchemas['MallShippingTemplateStatus']
export type ShippingTemplateRuleInput = AdminSchemas['MallShippingTemplateRuleInput']
export type ShippingTemplateDetailView = AdminSchemas['MallShippingTemplateDetailView']
export type ShippingTemplateDetailPage = AdminSchemas['MallShippingTemplateDetailPage']
export type ShippingTemplateCreateRequest = AdminSchemas['MallShippingTemplateCreateRequest']
export type ShippingTemplateUpdateRequest = AdminSchemas['MallShippingTemplateUpdateRequest']

export function createAdminTradeApi({ client }: AdminApiContext) {
  return {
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
  }
}
