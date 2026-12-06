import {
  createRealmClient,
  downloadCsvWithAuth,
  unwrapData,
  type B2b2cComponents,
  type B2b2cPaths,
} from '@ledgermall/api'
import { getAdminApi } from '@/stores/auth'
import type { CreateAdminApiOptions } from './adminClient'

export type B2b2cSchemas = B2b2cComponents['schemas']
export type ApplicationStatus = B2b2cSchemas['MallB2b2cApplicationStatus']
export type ApplicationView = B2b2cSchemas['MallB2b2cApplicationView']
export type ApplicationPage = B2b2cSchemas['MallB2b2cApplicationPage']
export type ReviewApplicationRequest = B2b2cSchemas['MallB2b2cReviewApplicationRequest']
export type MerchantView = B2b2cSchemas['MallB2b2cMerchantView']
export type MerchantPage = B2b2cSchemas['MallB2b2cMerchantPage']
export type UpdateMerchantStatusRequest = B2b2cSchemas['MallB2b2cUpdateMerchantStatusRequest']
export type UpdateMerchantCommissionRequest = B2b2cSchemas['MallB2b2cUpdateMerchantCommissionRequest']
export type CategoryCommissionView = B2b2cSchemas['MallB2b2cCategoryCommissionView']
export type UpsertCategoryCommissionRequest = B2b2cSchemas['MallB2b2cUpsertCategoryCommissionRequest']
export type SettlementStatus = B2b2cSchemas['MallB2b2cSettlementStatus']
export type SettlementDetailView = B2b2cSchemas['MallB2b2cSettlementDetailView']
export type SettlementPage = B2b2cSchemas['MallB2b2cSettlementPage']
export type GenerateSettlementRequest = B2b2cSchemas['MallB2b2cGenerateSettlementRequest']
export type SettlementJobRunView = B2b2cSchemas['MallB2b2cSettlementJobRunView']
export type SettlementJobRunPage = B2b2cSchemas['MallB2b2cSettlementJobRunPage']
export type RunSettlementJobRequest = B2b2cSchemas['MallB2b2cRunSettlementJobRequest']
export type WithdrawalStatus = B2b2cSchemas['MallB2b2cWithdrawalStatus']
export type WithdrawalDetailView = B2b2cSchemas['MallB2b2cWithdrawalDetailView']
export type WithdrawalPage = B2b2cSchemas['MallB2b2cWithdrawalPage']
export type RemarkRequest = B2b2cSchemas['MallB2b2cRemarkRequest']
export type DebtChangeType = B2b2cSchemas['MallB2b2cDebtChangeType']
export type MerchantDebtLogView = B2b2cSchemas['MallB2b2cMerchantDebtLogView']
export type MerchantDebtSummaryView = B2b2cSchemas['MallB2b2cMerchantDebtSummaryView']
export type RepayDebtRequest = B2b2cSchemas['MallB2b2cRepayDebtRequest']
export type RepayDebtResponse = B2b2cSchemas['MallB2b2cRepayDebtResponse']
export type UpdateMerchantGovernanceRequest = B2b2cSchemas['MallB2b2cUpdateMerchantGovernanceRequest']
export type DepositChangeType = B2b2cSchemas['MallB2b2cDepositChangeType']
export type MerchantDepositOperateRequest = B2b2cSchemas['MallB2b2cMerchantDepositOperateRequest']
export type MerchantDepositOperateResponse = B2b2cSchemas['MallB2b2cMerchantDepositOperateResponse']
export type MerchantDepositSummaryView = B2b2cSchemas['MallB2b2cMerchantDepositSummaryView']
export type MerchantDepositLogView = B2b2cSchemas['MallB2b2cMerchantDepositLogView']

export function createB2b2cAdminApi(options?: CreateAdminApiOptions) {
  const resolved = options ?? getAdminApi().clientOptions
  const tokenStore = resolved.tokenStore ?? getAdminApi().tokenStore
  const client = createRealmClient<B2b2cPaths>({
    realm: 'admin',
    baseUrl: resolved.baseUrl ?? '',
    tokenStore,
    fetch: resolved.fetch,
    onUnauthorized: () => {
      resolved.onUnauthorized?.()
    },
  })

  return {
    async listApplications(query?: {
      page?: number
      pageSize?: number
      status?: ApplicationStatus
    }): Promise<ApplicationPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/merchants/applications', {
          params: { query },
        }),
      )
    },
    async reviewApplication(
      applicationNo: string,
      body: ReviewApplicationRequest,
    ): Promise<ApplicationView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/merchants/applications/{applicationNo}/review', {
          params: { path: { applicationNo } },
          body,
        }),
      )
    },
    async listMerchants(query?: {
      page?: number
      pageSize?: number
      status?: 'ACTIVE' | 'FROZEN' | 'CLOSED'
    }): Promise<MerchantPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/merchants', {
          params: { query },
        }),
      )
    },
    async getMerchant(merchantId: string): Promise<MerchantView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/merchants/{merchantId}', {
          params: { path: { merchantId } },
        }),
      )
    },
    async updateMerchantStatus(
      merchantId: string,
      body: UpdateMerchantStatusRequest,
    ): Promise<MerchantView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/merchants/{merchantId}/status', {
          params: { path: { merchantId } },
          body,
        }),
      )
    },
    async updateMerchantCommission(
      merchantId: string,
      body: UpdateMerchantCommissionRequest,
    ): Promise<MerchantView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/merchants/{merchantId}/commission', {
          params: { path: { merchantId } },
          body,
        }),
      )
    },
    async listCategoryCommissions(merchantId: string): Promise<CategoryCommissionView[]> {
      const res = unwrapData(
        await client.GET('/api/v1/mall/admin/merchants/{merchantId}/category-commissions', {
          params: { path: { merchantId } },
        }),
      )
      return res.items
    },
    async upsertCategoryCommission(
      merchantId: string,
      categoryId: string,
      body: UpsertCategoryCommissionRequest,
    ): Promise<CategoryCommissionView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/merchants/{merchantId}/category-commissions/{categoryId}', {
          params: { path: { merchantId, categoryId } },
          body,
        }),
      )
    },
    async deleteCategoryCommission(merchantId: string, categoryId: string) {
      return unwrapData(
        await client.DELETE('/api/v1/mall/admin/merchants/{merchantId}/category-commissions/{categoryId}', {
          params: { path: { merchantId, categoryId } },
        }),
      )
    },
    async listSettlements(query?: {
      page?: number
      pageSize?: number
      merchantId?: string
      status?: SettlementStatus
    }): Promise<SettlementPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/settlements', {
          params: { query },
        }),
      )
    },
    async generateSettlement(body: GenerateSettlementRequest): Promise<SettlementDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/settlements/generate', { body }),
      )
    },
    async listSettlementJobs(query?: { page?: number; pageSize?: number }): Promise<SettlementJobRunPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/settlements/jobs', {
          params: { query },
        }),
      )
    },
    async runSettlementJob(body?: RunSettlementJobRequest): Promise<SettlementJobRunView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/settlements/jobs/run', { body }),
      )
    },
    async listWithdrawals(query?: {
      page?: number
      pageSize?: number
      merchantId?: string
      status?: WithdrawalStatus
    }): Promise<WithdrawalPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/withdrawals', {
          params: { query },
        }),
      )
    },
    async approveWithdrawalPayout(
      withdrawalNo: string,
      body?: RemarkRequest,
    ): Promise<WithdrawalDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/withdrawals/{withdrawalNo}/approve-payout', {
          params: { path: { withdrawalNo } },
          body,
        }),
      )
    },
    async syncWithdrawalPayout(withdrawalNo: string): Promise<WithdrawalDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/withdrawals/{withdrawalNo}/sync-payout', {
          params: { path: { withdrawalNo } },
        }),
      )
    },
    async rejectWithdrawal(withdrawalNo: string, body?: RemarkRequest): Promise<WithdrawalDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/withdrawals/{withdrawalNo}/reject', {
          params: { path: { withdrawalNo } },
          body,
        }),
      )
    },
    async getMerchantDebt(
      merchantId: string,
      query?: { page?: number; pageSize?: number },
    ): Promise<MerchantDebtSummaryView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/merchants/{merchantId}/debt', {
          params: { path: { merchantId }, query },
        }),
      )
    },
    async repayMerchantDebt(
      merchantId: string,
      body: RepayDebtRequest,
    ): Promise<RepayDebtResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/merchants/{merchantId}/debt/repay', {
          params: { path: { merchantId } },
          body,
        }),
      )
    },
    async updateMerchantGovernance(
      merchantId: string,
      body: UpdateMerchantGovernanceRequest,
    ): Promise<MerchantView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/merchants/{merchantId}/governance', {
          params: { path: { merchantId } },
          body,
        }),
      )
    },
    async getMerchantDeposit(
      merchantId: string,
      query?: { page?: number; pageSize?: number },
    ): Promise<MerchantDepositSummaryView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/merchants/{merchantId}/deposit', {
          params: { path: { merchantId }, query },
        }),
      )
    },
    async operateMerchantDeposit(
      merchantId: string,
      body: MerchantDepositOperateRequest,
    ): Promise<MerchantDepositOperateResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/merchants/{merchantId}/deposit', {
          params: { path: { merchantId } },
          body,
        }),
      )
    },
    async cancelSettlement(settlementNo: string): Promise<SettlementDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/settlements/{settlementNo}/cancel', {
          params: { path: { settlementNo } },
        }),
      )
    },
    async exportSettlementsCsv(query?: {
      merchantId?: string
      status?: SettlementStatus
      from?: string
      to?: string
      bom?: boolean
    }) {
      const qs = new URLSearchParams()
      if (query?.merchantId) qs.set('merchantId', query.merchantId)
      if (query?.status) qs.set('status', query.status)
      if (query?.from) qs.set('from', query.from)
      if (query?.to) qs.set('to', query.to)
      if (query?.bom !== undefined) qs.set('bom', String(query.bom))
      const suffix = qs.toString()
      const base = resolved.baseUrl ?? ''
      const url = `${base}/api/v1/mall/admin/settlements/export.csv${suffix ? `?${suffix}` : ''}`
      return downloadCsvWithAuth({
        url,
        tokenStore,
        fetch: resolved.fetch,
        defaultFilename: 'mall-settlements.csv',
      })
    },
  }
}

export type B2b2cAdminApi = ReturnType<typeof createB2b2cAdminApi>
