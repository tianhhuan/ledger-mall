import { parseApiError, unwrapData } from '@ledgermall/api'
import type { MallLayoutState, MallLayoutView } from '@ledgermall/api'
import type { MallSchemas, StorefrontApiContext } from './shared'

export type CategoryTreeNode = MallSchemas['MallCategoryTreeNode']
export type SpuView = MallSchemas['MallSpuView']
export type SpuPage = MallSchemas['MallSpuPage']
export type StoreSkuView = MallSchemas['MallStoreSkuView']
export type StoreSpuDetailView = MallSchemas['MallStoreSpuDetailView']

export type SpuSortOrder =
  | 'COMPREHENSIVE'
  | 'NEWEST'
  | 'PRICE_ASC'
  | 'PRICE_DESC'
  | 'SALES_DESC'
  | 'RATING_DESC'
export type SearchFacetItemView = MallSchemas['MallSearchFacetItemView']
export type SearchFacetsView = MallSchemas['MallSearchFacetsView']
export type StoreSearchResponse = MallSchemas['MallStoreSearchResponse']
export type SearchSuggestItemView = MallSchemas['MallSearchSuggestItemView']
export type SearchSuggestResponse = MallSchemas['MallSearchSuggestResponse']
export type StoreShopView = MallSchemas['MallStoreShopView']
export type RegionNodeView = MallSchemas['MallRegionNodeView']
export type RegionTreeResponse = MallSchemas['MallRegionTreeResponse']
export type ExpressCarrierView = MallSchemas['MallExpressCarrierView']

export type MediaPresignRequest = MallSchemas['MallMediaPresignRequest']
export type MediaPresignResponse = MallSchemas['MallMediaPresignResponse']
export type MediaConfirmRequest = MallSchemas['MallMediaConfirmRequest']
export type MediaAssetView = MallSchemas['MallMediaAssetView']

export type GuaranteeServiceView = MallSchemas['MallGuaranteeServiceView']
export type GuaranteeServiceListResponse = MallSchemas['MallGuaranteeServiceListResponse']
export type ProductReviewView = MallSchemas['MallProductReviewView']
export type ReviewSummaryView = MallSchemas['MallReviewSummaryView']
export type ProductReviewPage = MallSchemas['MallProductReviewPage']
export type StoreProductReviewPage = MallSchemas['MallStoreProductReviewPage']
export type CreateOrderReviewRequest = MallSchemas['MallCreateOrderReviewRequest']
export type B2b2cShopCategoryTreeNode = MallSchemas['MallB2b2cShopCategoryTreeNode']
export type B2b2cShopCategoryTreeResponse = MallSchemas['MallB2b2cShopCategoryTreeResponse']

export function createStorefrontCatalogApi({ client, tokenStore, fetchImpl, buildUrl }: StorefrontApiContext) {
  return {
    // Public Catalog
    async listCategories(): Promise<CategoryTreeNode[]> {
      const res = unwrapData(await client.GET('/api/v1/mall/categories'))
      return res.items
    },
    async listSpus(query?: {
      page?: number
      pageSize?: number
      categoryId?: string
      merchantId?: string
      keyword?: string
      minPriceCents?: number
      maxPriceCents?: number
      guaranteeId?: string
      sort?: SpuSortOrder
    }): Promise<SpuPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/spus', {
          params: { query },
        }),
      )
    },
    async searchSpus(query?: {
      page?: number
      pageSize?: number
      categoryId?: string
      merchantId?: string
      keyword?: string
      minPriceCents?: number
      maxPriceCents?: number
      guaranteeId?: string
      sort?: SpuSortOrder
    }): Promise<StoreSearchResponse> {
      return unwrapData(
        await client.GET('/api/v1/mall/spus/search', {
          params: { query },
        }),
      )
    },
    async suggestSpus(query?: { keyword?: string; limit?: number }): Promise<SearchSuggestResponse> {
      return unwrapData(
        await client.GET('/api/v1/mall/spus/suggest', {
          params: { query },
        }),
      )
    },
    async getSpuDetail(id: string): Promise<StoreSpuDetailView> {
      return unwrapData(
        await client.GET('/api/v1/mall/spus/{id}', {
          params: { path: { id } },
        }),
      )
    },
    async getHomeLayout(): Promise<MallLayoutView> {
      return unwrapData(await client.GET('/api/v1/mall/home-layout'))
    },
    async getShopHomeLayout(merchantId: string): Promise<MallLayoutView> {
      return unwrapData(
        await client.GET('/api/v1/mall/shops/{merchantId}/home-layout', {
          params: { path: { merchantId } },
        }),
      )
    },
    async getShop(merchantId: string): Promise<StoreShopView> {
      return unwrapData(
        await client.GET('/api/v1/mall/shops/{merchantId}', {
          params: { path: { merchantId } },
        }),
      )
    },
    async listShopSpus(
      merchantId: string,
      query?: {
        page?: number
        pageSize?: number
        categoryId?: string
        keyword?: string
        sort?: SpuSortOrder
      },
    ): Promise<SpuPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/shops/{merchantId}/spus', {
          params: { path: { merchantId }, query },
        }),
      )
    },
    async getRegionTree(): Promise<RegionTreeResponse> {
      return unwrapData(await client.GET('/api/v1/mall/regions/tree'))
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

    // Media
    async presignMedia(body: MediaPresignRequest): Promise<MediaPresignResponse> {
      return unwrapData(await client.POST('/api/v1/mall/media/presign', { body }))
    },
    async confirmMedia(body: MediaConfirmRequest): Promise<MediaAssetView> {
      return unwrapData(await client.POST('/api/v1/mall/media/confirm', { body }))
    },
    async streamUploadMedia(
      file: Blob,
      fileName: string,
      contentType: string,
      bizTag = 'storefront',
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
      const query = `?bizTag=${encodeURIComponent(bizTag)}`
      const response = await fetchImpl(buildUrl(`/api/v1/mall/media/stream-upload${query}`), {
        method: 'POST',
        headers,
        body: file,
      })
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

    // Guarantees & Product Reviews
    async listStoreGuarantees(): Promise<GuaranteeServiceListResponse> {
      return unwrapData(await client.GET('/api/v1/mall/guarantees'))
    },
    async listSpuReviews(
      spuId: string,
      query?: {
        rating?: number
        page?: number
        pageSize?: number
      },
    ): Promise<StoreProductReviewPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/spus/{id}/reviews', {
          params: { path: { id: spuId }, query },
        }),
      )
    },
    async createOrderReview(
      orderNo: string,
      body: CreateOrderReviewRequest,
    ): Promise<ProductReviewView> {
      return unwrapData(
        await client.POST('/api/v1/mall/orders/{orderNo}/reviews', {
          params: { path: { orderNo } },
          body,
        }),
      )
    },
    async listMyReviews(query?: {
      orderNo?: string
      page?: number
      pageSize?: number
    }): Promise<ProductReviewPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/reviews/me', {
          params: { query },
        }),
      )
    },

    // B2B2C exclusive shop categories & category-filtered SPU listing
    async listB2b2cShopCategories(merchantId: string): Promise<B2b2cShopCategoryTreeResponse> {
      return unwrapData(
        await client.GET('/api/v1/mall/b2b2c/shops/{merchantId}/categories', {
          params: { path: { merchantId } },
        }),
      )
    },
    async listB2b2cShopSpus(
      merchantId: string,
      query?: {
        merchantCategoryId?: string
        keyword?: string
        sort?: 'NEWEST' | 'PRICE_ASC' | 'PRICE_DESC' | 'SALES_DESC'
        page?: number
        pageSize?: number
      },
    ): Promise<SpuPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/b2b2c/shops/{merchantId}/spus', {
          params: { path: { merchantId }, query },
        }),
      )
    },
  }
}
