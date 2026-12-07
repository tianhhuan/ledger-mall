import { unwrapData } from '@ledgermall/api'
import type { AdminApiContext, AdminSchemas } from './admin/shared'

export type AdminInvoiceStatus = AdminSchemas['MallInvoiceStatus']
export type AdminInvoiceRequestView = AdminSchemas['MallInvoiceRequestView']
export type AdminInvoiceRequestPage = AdminSchemas['MallInvoiceRequestPage']
export type AdminIssueInvoiceRequest = AdminSchemas['MallIssueInvoiceRequest']
export type AdminRedFlushInvoiceRequest = AdminSchemas['MallRedFlushInvoiceRequest']
export type AdminRejectInvoiceRequest = AdminSchemas['MallRejectInvoiceRequest']

export function createAdminInvoiceApi({ client }: AdminApiContext) {
  return {
    async listInvoices(query?: {
      status?: AdminInvoiceStatus
      merchantId?: string
      orderNo?: string
      invoiceNo?: string
      page?: number
      pageSize?: number
    }): Promise<AdminInvoiceRequestPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/invoices', {
          params: { query },
        }),
      )
    },

    async getInvoice(invoiceNo: string): Promise<AdminInvoiceRequestView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/invoices/{invoiceNo}', {
          params: { path: { invoiceNo } },
        }),
      )
    },

    async issueInvoice(
      invoiceNo: string,
      body: AdminIssueInvoiceRequest,
    ): Promise<AdminInvoiceRequestView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/invoices/{invoiceNo}/issue', {
          params: { path: { invoiceNo } },
          body,
        }),
      )
    },

    async redFlushInvoice(
      invoiceNo: string,
      body?: AdminRedFlushInvoiceRequest,
    ): Promise<AdminInvoiceRequestView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/invoices/{invoiceNo}/red-flush', {
          params: { path: { invoiceNo } },
          body,
        }),
      )
    },

    async rejectInvoice(
      invoiceNo: string,
      body: AdminRejectInvoiceRequest,
    ): Promise<AdminInvoiceRequestView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/invoices/{invoiceNo}/reject', {
          params: { path: { invoiceNo } },
          body,
        }),
      )
    },
  }
}
