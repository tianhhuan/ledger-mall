import { unwrapData } from '@ledgermall/api'
import type { MerchantApiContext, MerchantSchemas } from './merchant/shared'

export type MerchantInvoiceStatus = MerchantSchemas['MallInvoiceStatus']
export type MerchantInvoiceRequestView = MerchantSchemas['MallInvoiceRequestView']
export type MerchantInvoiceRequestPage = MerchantSchemas['MallInvoiceRequestPage']
export type MerchantIssueInvoiceRequest = MerchantSchemas['MallIssueInvoiceRequest']
export type MerchantRedFlushInvoiceRequest = MerchantSchemas['MallRedFlushInvoiceRequest']
export type MerchantRejectInvoiceRequest = MerchantSchemas['MallRejectInvoiceRequest']

export function createMerchantInvoiceApi({ client }: MerchantApiContext) {
  return {
    async listInvoices(query?: {
      status?: MerchantInvoiceStatus
      orderNo?: string
      invoiceNo?: string
      page?: number
      pageSize?: number
    }): Promise<MerchantInvoiceRequestPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/invoices', {
          params: { query },
        }),
      )
    },

    async getInvoice(invoiceNo: string): Promise<MerchantInvoiceRequestView> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/invoices/{invoiceNo}', {
          params: { path: { invoiceNo } },
        }),
      )
    },

    async issueInvoice(
      invoiceNo: string,
      body: MerchantIssueInvoiceRequest,
    ): Promise<MerchantInvoiceRequestView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/invoices/{invoiceNo}/issue', {
          params: { path: { invoiceNo } },
          body,
        }),
      )
    },

    async redFlushInvoice(
      invoiceNo: string,
      body?: MerchantRedFlushInvoiceRequest,
    ): Promise<MerchantInvoiceRequestView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/invoices/{invoiceNo}/red-flush', {
          params: { path: { invoiceNo } },
          body,
        }),
      )
    },

    async rejectInvoice(
      invoiceNo: string,
      body: MerchantRejectInvoiceRequest,
    ): Promise<MerchantInvoiceRequestView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/invoices/{invoiceNo}/reject', {
          params: { path: { invoiceNo } },
          body,
        }),
      )
    },
  }
}
