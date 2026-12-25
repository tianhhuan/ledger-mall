import { unwrapData } from '@ledgermall/api'
import type { MallSchemas, StorefrontApiContext } from './shared'

export type PickupOptionsView = MallSchemas['MallPickupOptionsView']
export type PickupStoreView = MallSchemas['MallPickupStoreView']
export type PickupStoreSnapshotView = MallSchemas['MallPickupStoreSnapshotView']
export type PickupBusinessHoursView = MallSchemas['MallPickupBusinessHoursView']
export type FulfillmentType = MallSchemas['MallFulfillmentType']
export type PickupCredentialView = MallSchemas['MallPickupCredentialView']

export function createStorefrontPickupApi({ client }: StorefrontApiContext) {
  return {
    async getPickupOptions(query?: { merchantId?: string; spuIds?: string }): Promise<PickupOptionsView> {
      return unwrapData(
        await client.GET('/api/v1/mall/pickup/options', { params: { query } }),
      )
    },
    async issuePickupCredential(orderNo: string): Promise<PickupCredentialView> {
      return unwrapData(
        await client.POST('/api/v1/mall/orders/{orderNo}/pickup-credential', {
          params: { path: { orderNo } },
        }),
      )
    },
  }
}
