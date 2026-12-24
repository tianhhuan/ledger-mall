import { parseApiError, unwrapData, uploadLibraryImage, type MediaQuery } from '@ledgermall/api'
import type { AdminApiContext, AdminSchemas } from './shared'

// Categories
export type CategoryView = AdminSchemas['MallCategoryView']
export type CategoryCreateRequest = AdminSchemas['MallCategoryCreateRequest']
export type CategoryUpdateRequest = AdminSchemas['MallCategoryUpdateRequest']

// Products & Inventory
export type SpuView = AdminSchemas['MallSpuView']
export type SpuDetailView = AdminSchemas['MallSpuDetailView']
export type SpuPage = AdminSchemas['MallSpuPage']
export type SpuCreateRequest = AdminSchemas['MallSpuCreateRequest']
export type SpuUpdateRequest = AdminSchemas['MallSpuUpdateRequest']
export type SkuCreateRequest = AdminSchemas['MallSkuCreateRequest']
export type AdminSkuView = AdminSchemas['MallAdminSkuView']
export type SpuAuditRequest = AdminSchemas['MallSpuAuditRequest']
export type SpuSaleStatusRequest = AdminSchemas['MallSpuSaleStatusRequest']
export type SpecTemplateView = AdminSchemas['MallSpecTemplateView']
export type SpecTemplateSaveRequest = AdminSchemas['MallSpecTemplateSaveRequest']
export type SpecMatrixPreviewRequest = AdminSchemas['MallSpecMatrixPreviewRequest']
export type SpecMatrixPreviewView = AdminSchemas['MallSpecMatrixPreviewView']
export type SpuCopyRequest = AdminSchemas['MallSpuCopyRequest']
export type SpuBatchSaleStatusRequest = AdminSchemas['MallSpuBatchSaleStatusRequest']
export type SpuBatchSaleStatusResponse = AdminSchemas['MallSpuBatchSaleStatusResponse']
export type SaleStatus = AdminSchemas['MallSaleStatus']
export type AuditStatus = AdminSchemas['MallAuditStatus']
export type ItemType = AdminSchemas['MallItemType']
export type InventoryView = AdminSchemas['MallInventoryView']
export type InventoryAdjustRequest = AdminSchemas['MallInventoryAdjustRequest']
export type InventoryAdjustResponse = AdminSchemas['MallInventoryAdjustResponse']
export type InventoryLogView = AdminSchemas['MallInventoryLogView']
export type InventoryLogPage = AdminSchemas['MallInventoryLogPage']

// Media
export type MediaPresignRequest = AdminSchemas['MallMediaPresignRequest']
export type MediaPresignResponse = AdminSchemas['MallMediaPresignResponse']
export type MediaConfirmRequest = AdminSchemas['MallMediaConfirmRequest']
export type MediaAssetView = AdminSchemas['MallMediaAssetView']

// Guarantees & Reviews
export type GuaranteeServiceStatus = AdminSchemas['MallGuaranteeServiceStatus']
export type GuaranteeServiceView = AdminSchemas['MallGuaranteeServiceView']
export type GuaranteeServiceCreateRequest = AdminSchemas['MallGuaranteeServiceCreateRequest']
export type GuaranteeServiceUpdateRequest = AdminSchemas['MallGuaranteeServiceUpdateRequest']
export type ReviewStatus = AdminSchemas['MallReviewStatus']
export type ProductReviewView = AdminSchemas['MallProductReviewView']
export type ProductReviewPage = AdminSchemas['MallProductReviewPage']
export type SearchRebuildJobView = AdminSchemas['MallSearchRebuildJobView']
export type SearchRebuildJobPage = AdminSchemas['MallSearchRebuildJobPage']
export type TriggerSearchRebuildRequest = AdminSchemas['MallTriggerSearchRebuildRequest']

export function createAdminCatalogApi({ client, tokenStore, fetchImpl, buildUrl }: AdminApiContext) {
  return {
    // Categories
    async listCategories(): Promise<CategoryView[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/admin/categories'))
      return res.items
    },
    // Search Index Rebuild
    async listSearchRebuildJobs(query?: { page?: number; pageSize?: number }): Promise<SearchRebuildJobPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/search/rebuild', {
          params: { query },
        }),
      )
    },
    async triggerSearchRebuild(body?: TriggerSearchRebuildRequest): Promise<SearchRebuildJobView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/search/rebuild', { body: body ?? {} }))
    },
    async getSearchRebuildJob(jobNo: string): Promise<SearchRebuildJobView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/search/rebuild/{jobNo}', {
          params: { path: { jobNo } },
        }),
      )
    },
    async createCategory(body: CategoryCreateRequest): Promise<CategoryView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/categories', { body }))
    },
    async updateCategory(id: string, body: CategoryUpdateRequest): Promise<CategoryView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/categories/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },

    // Products & Inventory
    async listSpus(query?: {
      page?: number
      pageSize?: number
      merchantId?: string
      saleStatus?: SaleStatus
      auditStatus?: AuditStatus
      categoryId?: string
      keyword?: string
    }): Promise<SpuPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/spus', {
          params: { query },
        }),
      )
    },
    async getSpu(id: string): Promise<SpuDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/spus/{id}', {
          params: { path: { id } },
        }),
      )
    },
    async createSpu(body: SpuCreateRequest): Promise<SpuDetailView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/spus', { body }))
    },
    async updateSpu(id: string, body: SpuUpdateRequest): Promise<SpuDetailView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/spus/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async listSpecTemplates(): Promise<SpecTemplateView[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/admin/spec-templates'))
      return res.items
    },
    async createSpecTemplate(body: SpecTemplateSaveRequest): Promise<SpecTemplateView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/spec-templates', { body }))
    },
    async updateSpecTemplate(id: string, body: SpecTemplateSaveRequest): Promise<SpecTemplateView> {
      return unwrapData(await client.PUT('/api/v1/mall/admin/spec-templates/{id}', { params: { path: { id } }, body }))
    },
    async previewSpecMatrix(body: SpecMatrixPreviewRequest): Promise<SpecMatrixPreviewView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/spec-templates/preview', { body }))
    },
    async copySpuDraft(id: string, body?: SpuCopyRequest): Promise<SpuDetailView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/spus/{id}/copy', {
        params: { path: { id } }, body: body ?? {},
      }))
    },
    async batchChangeSpuSaleStatus(body: SpuBatchSaleStatusRequest): Promise<SpuBatchSaleStatusResponse> {
      return unwrapData(await client.POST('/api/v1/mall/admin/spus/batch-sale-status', { body }))
    },
    async addSku(spuId: string, body: SkuCreateRequest): Promise<AdminSkuView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/spus/{id}/skus', {
          params: { path: { id: spuId } },
          body,
        }),
      )
    },
    async publishSpu(id: string): Promise<SpuDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/spus/{id}/publish', {
          params: { path: { id } },
        }),
      )
    },
    async auditSpu(id: string, body: SpuAuditRequest): Promise<SpuDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/spus/{id}/audit', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async changeSpuSaleStatus(id: string, body: SpuSaleStatusRequest): Promise<SpuDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/spus/{id}/sale-status', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async getInventory(skuId: string): Promise<InventoryView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/inventory/{skuId}', {
          params: { path: { skuId } },
        }),
      )
    },
    async adjustInventory(skuId: string, body: InventoryAdjustRequest): Promise<InventoryAdjustResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/inventory/{skuId}/adjust', {
          params: { path: { skuId } },
          body,
        }),
      )
    },
    async listInventoryLogs(skuId: string, query?: { page?: number; pageSize?: number }): Promise<InventoryLogPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/inventory/{skuId}/logs', {
          params: { path: { skuId }, query },
        }),
      )
    },

    // Media
    async listMedia(query: MediaQuery) {
      return unwrapData(await client.GET('/api/v1/mall/admin/media/library', { params: { query } }))
    },
    async categorizeMedia(id: string, category: string) {
      return unwrapData(await client.PUT('/api/v1/mall/admin/media/library/{id}', { params: { path: { id } }, body: { category } }))
    },
    async deleteMedia(id: string) {
      return unwrapData(await client.DELETE('/api/v1/mall/admin/media/library/{id}', { params: { path: { id } } }))
    },
    uploadImage(file: File) {
      return uploadLibraryImage(file, this.presignMedia, this.confirmMedia, fetchImpl, buildUrl)
    },
    async presignMedia(body: MediaPresignRequest): Promise<MediaPresignResponse> {
      return unwrapData(await client.POST('/api/v1/mall/admin/media/presign', { body }))
    },
    async confirmMedia(body: MediaConfirmRequest): Promise<MediaAssetView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/media/confirm', { body }))
    },
    async streamUploadMedia(
      file: Blob,
      fileName: string,
      contentType: string,
      bizTag = 'admin',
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
        buildUrl(`/api/v1/mall/admin/media/stream-upload?bizTag=${encodeURIComponent(bizTag)}`),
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

    // Guarantees
    async listGuarantees(query?: { status?: GuaranteeServiceStatus }): Promise<GuaranteeServiceView[]> {
      const res = unwrapData(
        await client.GET('/api/v1/mall/admin/guarantees', {
          params: { query },
        }),
      )
      return res.items
    },
    async createGuarantee(body: GuaranteeServiceCreateRequest): Promise<GuaranteeServiceView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/guarantees', { body }))
    },
    async updateGuarantee(id: string, body: GuaranteeServiceUpdateRequest): Promise<GuaranteeServiceView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/guarantees/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async bindSpuGuarantees(spuId: string, guaranteeIds: string[]): Promise<SpuDetailView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/spus/{id}/guarantees', {
          params: { path: { id: spuId } },
          body: { guaranteeIds },
        }),
      )
    },

    // Reviews
    async listReviews(query?: {
      page?: number
      pageSize?: number
      spuId?: string
      merchantId?: string
      status?: ReviewStatus
      rating?: number
      replied?: boolean
      from?: string
      to?: string
    }): Promise<ProductReviewPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/reviews', {
          params: { query },
        }),
      )
    },
    async replyReview(reviewNo: string, reply: string): Promise<ProductReviewView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/reviews/{reviewNo}/reply', {
          params: { path: { reviewNo } },
          body: { reply },
        }),
      )
    },
    async updateReviewStatus(reviewNo: string, status: ReviewStatus): Promise<ProductReviewView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/reviews/{reviewNo}/status', {
          params: { path: { reviewNo } },
          body: { status },
        }),
      )
    },
  }
}
