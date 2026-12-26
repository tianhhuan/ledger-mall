import { unwrapData } from '@ledgermall/api'
import type { MerchantApiContext, MerchantSchemas } from './shared'

export type PickupStoreStatus = MerchantSchemas['MallPickupStoreStatus']
export type PickupStaffStatus = MerchantSchemas['MallPickupStaffStatus']
export type PickupStaffRole = MerchantSchemas['MallPickupStaffRole']
export type PickupBusinessHoursView = MerchantSchemas['MallPickupBusinessHoursView']
export type PickupStaffView = MerchantSchemas['MallPickupStaffView']
export type PickupStoreView = MerchantSchemas['MallPickupStoreView']
export type PickupStorePage = MerchantSchemas['MallPickupStorePage']
export type PickupStoreCreateRequest = MerchantSchemas['MallPickupStoreCreateRequest']
export type PickupStoreUpdateRequest = MerchantSchemas['MallPickupStoreUpdateRequest']
export type PickupStoreProductsRequest = MerchantSchemas['MallPickupStoreProductsRequest']
export type PickupStaffCreateRequest = MerchantSchemas['MallPickupStaffCreateRequest']
export type PickupStaffUpdateRequest = MerchantSchemas['MallPickupStaffUpdateRequest']
export type PickupSettingView = MerchantSchemas['MallPickupSettingView']
export type PickupVerificationRequest = MerchantSchemas['MallPickupVerificationRequest']
export type PickupVerificationPreviewView = MerchantSchemas['MallPickupVerificationPreviewView']
export type PickupVerificationLogView = MerchantSchemas['MallPickupVerificationLogView']
export type PickupVerificationLogPage = MerchantSchemas['MallPickupVerificationLogPage']
export type PickupOrderDetailView = MerchantSchemas['MallOrderDetailView']

export function createMerchantPickupApi({ client }: MerchantApiContext) {
  return {
    async getPickupSetting(): Promise<PickupSettingView> {
      return unwrapData(await client.GET('/api/v1/mall/merchant/pickup/settings'))
    },
    async listPickupStores(query?: {
      status?: PickupStoreStatus
      page?: number
      pageSize?: number
    }): Promise<PickupStorePage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/pickup/stores', { params: { query } }),
      )
    },
    async createPickupStore(body: PickupStoreCreateRequest): Promise<PickupStoreView> {
      return unwrapData(await client.POST('/api/v1/mall/merchant/pickup/stores', { body }))
    },
    async getPickupStore(storeId: string): Promise<PickupStoreView> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/pickup/stores/{storeId}', {
          params: { path: { storeId } },
        }),
      )
    },
    async updatePickupStore(storeId: string, body: PickupStoreUpdateRequest): Promise<PickupStoreView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/merchant/pickup/stores/{storeId}', {
          params: { path: { storeId } },
          body,
        }),
      )
    },
    async replacePickupStoreProducts(
      storeId: string,
      body: PickupStoreProductsRequest,
    ): Promise<PickupStoreView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/merchant/pickup/stores/{storeId}/products', {
          params: { path: { storeId } },
          body,
        }),
      )
    },
    async createPickupStaff(storeId: string, body: PickupStaffCreateRequest): Promise<PickupStaffView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/pickup/stores/{storeId}/staff', {
          params: { path: { storeId } },
          body,
        }),
      )
    },
    async updatePickupStaff(staffId: string, body: PickupStaffUpdateRequest): Promise<PickupStaffView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/merchant/pickup/staff/{staffId}', {
          params: { path: { staffId } },
          body,
        }),
      )
    },
    async disablePickupStaff(staffId: string): Promise<PickupStaffView> {
      return unwrapData(
        await client.DELETE('/api/v1/mall/merchant/pickup/staff/{staffId}', {
          params: { path: { staffId } },
        }),
      )
    },
    async lookupPickupVerification(body: PickupVerificationRequest): Promise<PickupVerificationPreviewView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/pickup/verification/lookup', { body }),
      )
    },
    async confirmPickupVerification(body: MerchantSchemas['MallPickupConfirmationRequest']): Promise<PickupOrderDetailView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/pickup/verification/confirm', { body }),
      )
    },
    async listPickupVerificationLogs(query?: {
      storeId?: string
      page?: number
      pageSize?: number
    }): Promise<PickupVerificationLogPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/pickup/verification/logs', {
          params: { query },
        }),
      )
    },
  }
}
