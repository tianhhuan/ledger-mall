import { unwrapData, type B2b2cComponents } from '@ledgermall/api'
import type { StorefrontApiContext } from './storefront/shared'

type StorefrontSchemas = B2b2cComponents['schemas']

export type InvoiceTitleType = StorefrontSchemas['MallInvoiceTitleType']
export type InvoiceStatus = StorefrontSchemas['MallInvoiceStatus']
export type InvoiceTitleView = StorefrontSchemas['MallInvoiceTitleView']
export type InvoiceTitleCreateRequest = StorefrontSchemas['MallInvoiceTitleCreateRequest']
export type InvoiceTitleUpdateRequest = StorefrontSchemas['MallInvoiceTitleUpdateRequest']
export type ApplyInvoiceRequest = StorefrontSchemas['MallApplyInvoiceRequest']
export type InvoiceRequestView = StorefrontSchemas['MallInvoiceRequestView']
export type InvoiceRequestPage = StorefrontSchemas['MallInvoiceRequestPage']

export function createStorefrontInvoiceApi({ client }: StorefrontApiContext) {
  return {
    async listInvoiceTitles(): Promise<InvoiceTitleView[]> {
      const data = unwrapData(await client.GET('/api/v1/mall/invoice-titles'))
      return data.items
    },

    async createInvoiceTitle(body: InvoiceTitleCreateRequest): Promise<InvoiceTitleView> {
      return unwrapData(await client.POST('/api/v1/mall/invoice-titles', { body }))
    },

    async updateInvoiceTitle(
      id: string,
      body: InvoiceTitleUpdateRequest,
    ): Promise<InvoiceTitleView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/invoice-titles/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },

    async deleteInvoiceTitle(id: string): Promise<void> {
      await client.DELETE('/api/v1/mall/invoice-titles/{id}', {
        params: { path: { id } },
      })
    },

    async setDefaultInvoiceTitle(id: string): Promise<InvoiceTitleView> {
      return unwrapData(
        await client.POST('/api/v1/mall/invoice-titles/{id}/default', {
          params: { path: { id } },
        }),
      )
    },

    async listMyInvoices(query?: {
      status?: InvoiceStatus
      orderNo?: string
      page?: number
      pageSize?: number
    }): Promise<InvoiceRequestPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/invoices', {
          params: { query },
        }),
      )
    },

    async applyInvoice(body: ApplyInvoiceRequest): Promise<InvoiceRequestView> {
      return unwrapData(await client.POST('/api/v1/mall/invoices', { body }))
    },

    async getOrderInvoice(orderNo: string): Promise<InvoiceRequestView> {
      return unwrapData(
        await client.GET('/api/v1/mall/orders/{orderNo}/invoice', {
          params: { path: { orderNo } },
        }),
      )
    },
  }
}
