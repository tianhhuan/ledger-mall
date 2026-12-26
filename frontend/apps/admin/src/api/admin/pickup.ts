import { unwrapData } from '@ledgermall/api'
import type { AdminApiContext, AdminSchemas } from './shared'

export type PickupStoreStatus = AdminSchemas['MallPickupStoreStatus']
export type PickupStaffStatus = AdminSchemas['MallPickupStaffStatus']
export type PickupStaffRole = AdminSchemas['MallPickupStaffRole']
export type PickupBusinessHoursView = AdminSchemas['MallPickupBusinessHoursView']
export type PickupStaffView = AdminSchemas['MallPickupStaffView']
export type PickupStoreView = AdminSchemas['MallPickupStoreView']
export type PickupStorePage = AdminSchemas['MallPickupStorePage']
export type PickupStoreCreateRequest = AdminSchemas['MallPickupStoreCreateRequest']
export type PickupStoreUpdateRequest = AdminSchemas['MallPickupStoreUpdateRequest']
export type PickupStoreProductsRequest = AdminSchemas['MallPickupStoreProductsRequest']
export type PickupStaffCreateRequest = AdminSchemas['MallPickupStaffCreateRequest']
export type PickupStaffUpdateRequest = AdminSchemas['MallPickupStaffUpdateRequest']
export type PickupSettingView = AdminSchemas['MallPickupSettingView']
export type PickupSettingUpdateRequest = AdminSchemas['MallPickupSettingUpdateRequest']

export function createAdminPickupApi({ client }: AdminApiContext) {
  return {
    async lookupPickupVerification(body: AdminSchemas['MallPickupVerificationRequest']) {
      return unwrapData(await client.POST('/api/v1/mall/admin/pickup/verification/lookup', { body }))
    },
    async confirmPickupVerification(body: AdminSchemas['MallPickupConfirmationRequest']) {
      return unwrapData(await client.POST('/api/v1/mall/admin/pickup/verification/confirm', { body }))
    },
    async listPickupVerificationLogs(query?: { storeId?: string; page?: number; pageSize?: number }) {
      return unwrapData(await client.GET('/api/v1/mall/admin/pickup/verification/logs', { params: { query } }))
    },
    async getPickupSetting(): Promise<PickupSettingView> {
      return unwrapData(await client.GET('/api/v1/mall/admin/pickup/settings'))
    },
    async updatePickupSetting(body: PickupSettingUpdateRequest): Promise<PickupSettingView> {
      return unwrapData(await client.PUT('/api/v1/mall/admin/pickup/settings', { body }))
    },
    async listPickupStores(query?: {
      merchantId?: string
      status?: PickupStoreStatus
      page?: number
      pageSize?: number
    }): Promise<PickupStorePage> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/pickup/stores', { params: { query } }),
      )
    },
    async createPickupStore(body: PickupStoreCreateRequest): Promise<PickupStoreView> {
      return unwrapData(await client.POST('/api/v1/mall/admin/pickup/stores', { body }))
    },
    async getPickupStore(storeId: string): Promise<PickupStoreView> {
      return unwrapData(
        await client.GET('/api/v1/mall/admin/pickup/stores/{storeId}', {
          params: { path: { storeId } },
        }),
      )
    },
    async updatePickupStore(storeId: string, body: PickupStoreUpdateRequest): Promise<PickupStoreView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/pickup/stores/{storeId}', {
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
        await client.PUT('/api/v1/mall/admin/pickup/stores/{storeId}/products', {
          params: { path: { storeId } },
          body,
        }),
      )
    },
    async createPickupStaff(storeId: string, body: PickupStaffCreateRequest): Promise<PickupStaffView> {
      return unwrapData(
        await client.POST('/api/v1/mall/admin/pickup/stores/{storeId}/staff', {
          params: { path: { storeId } },
          body,
        }),
      )
    },
    async updatePickupStaff(staffId: string, body: PickupStaffUpdateRequest): Promise<PickupStaffView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/admin/pickup/staff/{staffId}', {
          params: { path: { staffId } },
          body,
        }),
      )
    },
    async disablePickupStaff(staffId: string): Promise<PickupStaffView> {
      return unwrapData(
        await client.DELETE('/api/v1/mall/admin/pickup/staff/{staffId}', {
          params: { path: { staffId } },
        }),
      )
    },
  }
}
