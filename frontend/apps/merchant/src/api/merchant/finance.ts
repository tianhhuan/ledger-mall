import { downloadCsvWithAuth, unwrapData } from '@ledgermall/api'
import type { MerchantApiContext, MerchantSchemas } from './shared'
import type { OrderStatus } from './trade'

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

export type FinancialOverviewView = MerchantSchemas['MallFinancialOverviewView']
export type ProductSalesRankItem = MerchantSchemas['MallProductSalesRankItem']
export type ProductSalesRankResponse = MerchantSchemas['MallProductSalesRankResponse']
export type AnalyticsDailyPoint = MerchantSchemas['MallAnalyticsDailyPoint']
export type AnalyticsFunnel = MerchantSchemas['MallAnalyticsFunnel']
export type AnalyticsMemberRankItem = MerchantSchemas['MallAnalyticsMemberRankItem']
export type AnalyticsCouponRankItem = MerchantSchemas['MallAnalyticsCouponRankItem']
export type AnalyticsGroupBuyRankItem = MerchantSchemas['MallAnalyticsGroupBuyRankItem']
export type AnalyticsReportView = MerchantSchemas['MallAnalyticsReportView']

export function createMerchantFinanceApi({ client, tokenStore, fetchImpl, buildUrl }: MerchantApiContext) {
  return {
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
    async getAnalyticsReport(query?: {
      from?: string
      to?: string
    }): Promise<AnalyticsReportView> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/analytics/report', {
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
