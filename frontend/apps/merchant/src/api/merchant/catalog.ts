import { parseApiError, unwrapData, uploadLibraryImage, type MallLayoutState, type MallLayoutView, type MediaQuery } from '@ledgermall/api'
import type { MerchantApiContext, MerchantSchemas } from './shared'

export type CategoryTreeNode = MerchantSchemas['MallCategoryTreeNode']
export type SpuView = MerchantSchemas['MallSpuView']
export type SpuDetailView = MerchantSchemas['MallSpuDetailView']
export type SpuPage = MerchantSchemas['MallSpuPage']
export type SpuCreateRequest = MerchantSchemas['MallSpuCreateRequest']
export type SpuUpdateRequest = MerchantSchemas['MallSpuUpdateRequest']
export type MerchantSpuSaleStatusRequest = MerchantSchemas['MallMerchantSpuSaleStatusRequest']
export type SpecTemplateView = MerchantSchemas['MallSpecTemplateView']
export type SpecTemplateSaveRequest = MerchantSchemas['MallSpecTemplateSaveRequest']
export type SpecMatrixPreviewRequest = MerchantSchemas['MallSpecMatrixPreviewRequest']
export type SpecMatrixPreviewView = MerchantSchemas['MallSpecMatrixPreviewView']
export type SpuCopyRequest = MerchantSchemas['MallSpuCopyRequest']
export type SpuBatchSaleStatusRequest = MerchantSchemas['MallSpuBatchSaleStatusRequest']
export type SpuBatchSaleStatusResponse = MerchantSchemas['MallSpuBatchSaleStatusResponse']
export type SkuCreateRequest = MerchantSchemas['MallSkuCreateRequest']
export type AdminSkuView = MerchantSchemas['MallAdminSkuView']
export type SaleStatus = MerchantSchemas['MallSaleStatus']
export type AuditStatus = MerchantSchemas['MallAuditStatus']
export type ItemType = MerchantSchemas['MallItemType']
export type StoreSpuDetailView = MerchantSchemas['MallStoreSpuDetailView']

export type InventoryView = MerchantSchemas['MallInventoryView']
export type InventoryAdjustRequest = MerchantSchemas['MallInventoryAdjustRequest']
export type InventoryAdjustResponse = MerchantSchemas['MallInventoryAdjustResponse']
export type InventoryLogView = MerchantSchemas['MallInventoryLogView']
export type InventoryLogPage = MerchantSchemas['MallInventoryLogPage']

export type MediaPresignRequest = MerchantSchemas['MallMediaPresignRequest']
export type MediaPresignResponse = MerchantSchemas['MallMediaPresignResponse']
export type MediaConfirmRequest = MerchantSchemas['MallMediaConfirmRequest']
export type MediaAssetView = MerchantSchemas['MallMediaAssetView']

export type ShopCategoryView = MerchantSchemas['MallB2b2cShopCategoryView']
export type ShopCategoryTreeNode = MerchantSchemas['MallB2b2cShopCategoryTreeNode']
export type ShopCategoryCreateRequest = MerchantSchemas['MallB2b2cShopCategoryCreateRequest']
export type ShopCategoryUpdateRequest = MerchantSchemas['MallB2b2cShopCategoryUpdateRequest']
export type GuaranteeServiceView = MerchantSchemas['MallGuaranteeServiceView']
export type ReviewStatus = MerchantSchemas['MallReviewStatus']
export type ProductReviewView = MerchantSchemas['MallProductReviewView']
export type ProductReviewPage = MerchantSchemas['MallProductReviewPage']

export function createMerchantCatalogApi({ client, tokenStore, fetchImpl, buildUrl }: MerchantApiContext) {
  return {
    // Catalog & Products
    async listCategories(): Promise<CategoryTreeNode[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/categories'))
      return res.items
    },
    async listSpus(query?: {
      page?: number
      pageSize?: number
      saleStatus?: SaleStatus
      auditStatus?: AuditStatus
      categoryId?: string
      keyword?: string
    }): Promise<SpuPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/spus', {
          params: { query },
        }),
      )
    },
    async createSpu(body: SpuCreateRequest): Promise<SpuDetailView> {
      return unwrapData(await client.POST('/api/v1/mall/merchant/spus', { body }))
    },
    async getSpu(id: string): Promise<SpuDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/spus/{id}', {
          params: { path: { id } },
        }),
      )
    },
    async updateSpu(id: string, body: SpuUpdateRequest): Promise<SpuDetailView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/merchant/spus/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async listSpecTemplates(): Promise<SpecTemplateView[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/merchant/spec-templates'))
      return res.items
    },
    async createSpecTemplate(body: SpecTemplateSaveRequest): Promise<SpecTemplateView> {
      return unwrapData(await client.POST('/api/v1/mall/merchant/spec-templates', { body }))
    },
    async updateSpecTemplate(id: string, body: SpecTemplateSaveRequest): Promise<SpecTemplateView> {
      return unwrapData(await client.PUT('/api/v1/mall/merchant/spec-templates/{id}', { params: { path: { id } }, body }))
    },
    async previewSpecMatrix(body: SpecMatrixPreviewRequest): Promise<SpecMatrixPreviewView> {
      return unwrapData(await client.POST('/api/v1/mall/merchant/spec-templates/preview', { body }))
    },
    async copySpuDraft(id: string, body?: SpuCopyRequest): Promise<SpuDetailView> {
      return unwrapData(await client.POST('/api/v1/mall/merchant/spus/{id}/copy', {
        params: { path: { id } }, body: body ?? {},
      }))
    },
    async batchChangeSpuSaleStatus(body: SpuBatchSaleStatusRequest): Promise<SpuBatchSaleStatusResponse> {
      return unwrapData(await client.POST('/api/v1/mall/merchant/spus/batch-sale-status', { body }))
    },
    async addSku(spuId: string, body: SkuCreateRequest): Promise<AdminSkuView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/spus/{id}/skus', {
          params: { path: { id: spuId } },
          body,
        }),
      )
    },
    async publishSpu(id: string): Promise<SpuDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/spus/{id}/publish', {
          params: { path: { id } },
        }),
      )
    },
    async changeSpuSaleStatus(
      id: string,
      body: MerchantSpuSaleStatusRequest,
    ): Promise<SpuDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/spus/{id}/sale-status', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async getStoreSpuDetail(id: string): Promise<StoreSpuDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/spus/{id}', {
          params: { path: { id } },
        }),
      )
    },

    // Inventory
    async getInventory(skuId: string): Promise<InventoryView> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/inventory/{skuId}', {
          params: { path: { skuId } },
        }),
      )
    },
    async adjustInventory(
      skuId: string,
      body: InventoryAdjustRequest,
    ): Promise<InventoryAdjustResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/inventory/{skuId}/adjust', {
          params: { path: { skuId } },
          body,
        }),
      )
    },
    async listInventoryLogs(
      skuId: string,
      query?: { page?: number; pageSize?: number },
    ): Promise<InventoryLogPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/inventory/{skuId}/logs', {
          params: { path: { skuId }, query },
        }),
      )
    },

    // Shop home layout (Phase G5)
    async getShopHomeLayout(): Promise<MallLayoutState> {
      return unwrapData(await client.GET('/api/v1/mall/merchant/home-layout'))
    },
    async saveShopHomeLayout(body: { version: number; document: MerchantSchemas['MallLayoutDocument'] }): Promise<MallLayoutView> {
      return unwrapData(await client.PUT('/api/v1/mall/merchant/home-layout', { body }))
    },
    async issueShopLayoutTicket(version: number) {
      return unwrapData(await client.POST('/api/v1/mall/merchant/home-layout/preview-ticket', { body: { version } }))
    },
    async publishShopHomeLayout(body: { version: number; liveVersion: number; restoreVersion?: number }): Promise<MallLayoutView> {
      return unwrapData(await client.POST('/api/v1/mall/merchant/home-layout/publish', { body }))
    },

    // Media
    async listMedia(query: MediaQuery) {
      return unwrapData(await client.GET('/api/v1/mall/merchant/media/library', { params: { query } }))
    },
    async categorizeMedia(id: string, category: string) {
      return unwrapData(await client.PUT('/api/v1/mall/merchant/media/library/{id}', { params: { path: { id } }, body: { category } }))
    },
    async deleteMedia(id: string) {
      return unwrapData(await client.DELETE('/api/v1/mall/merchant/media/library/{id}', { params: { path: { id } } }))
    },
    uploadImage(file: File) {
      return uploadLibraryImage(file, this.presignMedia, this.confirmMedia, fetchImpl, buildUrl)
    },
    async presignMedia(body: MediaPresignRequest): Promise<MediaPresignResponse> {
      return unwrapData(await client.POST('/api/v1/mall/merchant/media/presign', { body }))
    },
    async confirmMedia(body: MediaConfirmRequest): Promise<MediaAssetView> {
      return unwrapData(await client.POST('/api/v1/mall/merchant/media/confirm', { body }))
    },
    async streamUploadMedia(
      file: Blob,
      fileName: string,
      contentType: string,
      bizTag = 'merchant',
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
        buildUrl(`/api/v1/mall/merchant/media/stream-upload?bizTag=${encodeURIComponent(bizTag)}`),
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

    // Guarantees & Shop Categories
    async listStoreGuarantees(): Promise<GuaranteeServiceView[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/guarantees'))
      return res.items
    },
    async bindSpuGuarantees(spuId: string, guaranteeIds: string[]): Promise<SpuDetailView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/merchant/spus/{id}/guarantees', {
          params: { path: { id: spuId } },
          body: { guaranteeIds },
        }),
      )
    },
    async listShopCategories(): Promise<ShopCategoryTreeNode[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/merchant/shop-categories'))
      return res.items
    },
    async createShopCategory(body: ShopCategoryCreateRequest): Promise<ShopCategoryView> {
      return unwrapData(await client.POST('/api/v1/mall/merchant/shop-categories', { body }))
    },
    async updateShopCategory(id: string, body: ShopCategoryUpdateRequest): Promise<ShopCategoryView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/merchant/shop-categories/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async bindSpuShopCategories(spuId: string, merchantCategoryIds: string[]): Promise<ShopCategoryTreeNode[]> {
      const res = unwrapData(
        await client.PUT('/api/v1/mall/merchant/spus/{id}/shop-categories', {
          params: { path: { id: spuId } },
          body: { merchantCategoryIds },
        }),
      )
      return res.items
    },

    // Reviews
    async listReviews(query?: {
      page?: number
      pageSize?: number
      spuId?: string
      status?: ReviewStatus
      rating?: number
      replied?: boolean
      from?: string
      to?: string
    }): Promise<ProductReviewPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/reviews', {
          params: { query },
        }),
      )
    },
    async replyReview(reviewNo: string, reply: string): Promise<ProductReviewView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/reviews/{reviewNo}/reply', {
          params: { path: { reviewNo } },
          body: { reply },
        }),
      )
    },
  }
}
