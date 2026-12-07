import { parseApiError, unwrapData } from '@ledgermall/api'
import type { MallSchemas, StorefrontApiContext } from './shared'

export type CartItemView = MallSchemas['MallCartItemView']
export type CartView = MallSchemas['MallCartView']
export type UpsertCartItemRequest = MallSchemas['MallUpsertCartItemRequest']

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
export type LogisticsTrackNodeView = MallSchemas['MallLogisticsTrackNodeView']
export type LogisticsTrackResponse = MallSchemas['MallLogisticsTrackResponse']

export type AfterSaleType = MallSchemas['MallAfterSaleType']
export type AfterSaleStatus = MallSchemas['MallAfterSaleStatus']
export type AfterSaleView = MallSchemas['MallAfterSaleView']
export type AfterSaleDetailView = MallSchemas['MallAfterSaleDetailView']
export type AfterSalePage = MallSchemas['MallAfterSalePage']
export type ApplyAfterSaleRequest = MallSchemas['MallApplyAfterSaleRequest']
export type ReturnShipmentRequest = MallSchemas['MallReturnShipmentRequest']
export type EscalateAfterSaleRequest = MallSchemas['MallEscalateAfterSaleRequest']

export function createStorefrontTradeApi({ client, fetchImpl, buildUrl }: StorefrontApiContext) {
  return {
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
  }
}
