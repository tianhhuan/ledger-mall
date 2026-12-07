import { hasModule, unwrapData } from '@ledgermall/api'
import type {
  MerchantApiContext,
  MerchantSchemas,
  ModuleProbeResult,
  SystemModuleListResponse,
} from './shared'

export type MerchantRole = MerchantSchemas['MallB2b2cMerchantRole']
export type ApplicationStatus = MerchantSchemas['MallB2b2cApplicationStatus']
export type SubmitApplicationRequest = MerchantSchemas['MallB2b2cSubmitApplicationRequest']
export type ApplicationView = MerchantSchemas['MallB2b2cApplicationView']
export type ApplicationResult = MerchantSchemas['MallB2b2cApplicationResult']

export type MerchantLoginRequest = MerchantSchemas['MallMerchantLoginRequest']
export type MerchantLoginResponse = MerchantSchemas['MallMerchantLoginResponse']
export type MerchantMeResponse = MerchantSchemas['MallMerchantMeResponse']
export type MerchantOperatorView = MerchantSchemas['MallMerchantOperatorView']
export type CreateOperatorRequest = MerchantSchemas['MallMerchantCreateOperatorRequest']
export type UpdateOperatorStatusRequest = MerchantSchemas['MallMerchantUpdateOperatorStatusRequest']
export type MerchantView = MerchantSchemas['MallB2b2cMerchantView']
export type LedgerBalanceView = MerchantSchemas['MallB2b2cLedgerBalanceView']

export function createMerchantAuthApi({ client, fetchImpl, buildUrl }: MerchantApiContext) {
  return {
    /**
     * Probes deployment path at startup without triggering merchant token eviction
     * and without calling any `/api/v1/mall/merchant/*` or onboarding endpoint.
     */
    async probeB2b2cAvailability(): Promise<ModuleProbeResult> {
      const modulesRes = await fetchImpl(buildUrl('/api/v1/system/modules'), {
        method: 'GET',
        headers: { Accept: 'application/json' },
      })

      if (modulesRes.ok) {
        const body = (await modulesRes.json()) as Partial<SystemModuleListResponse>
        const modules = Array.isArray(body.items) ? body.items : []
        return {
          b2b2cEnabled: hasModule(modules, 'mall-b2b2c'),
          modules,
          source: 'system-modules',
        }
      }

      // Real ledger-gate Fat-Jars require Admin bearerAuth on `/api/v1/system/modules` (401).
      // Fall back to safe non-merchant route existence probing:
      // - Path A (b2c) mounts `/api/v1/mall/b2c/loyalty/me` (401 without member token)
      // - Path B (b2b2c) mounts `/api/v1/mall/admin/merchants` (401 without admin token) and returns 404 on b2c route
      if (modulesRes.status === 401 || modulesRes.status === 403) {
        const b2cRes = await fetchImpl(buildUrl('/api/v1/mall/b2c/loyalty/me'), {
          method: 'GET',
          headers: { Accept: 'application/json' },
        })
        if (b2cRes.status !== 404) {
          return {
            b2b2cEnabled: false,
            modules: [],
            source: 'route-probe',
          }
        }
        const b2b2cRes = await fetchImpl(buildUrl('/api/v1/mall/admin/merchants'), {
          method: 'GET',
          headers: { Accept: 'application/json' },
        })
        return {
          b2b2cEnabled: b2b2cRes.status !== 404,
          modules: [],
          source: 'route-probe',
        }
      }

      throw new Error(`模块探测失败（HTTP ${modulesRes.status}）`)
    },

    // Public onboarding
    async submitOnboardingApplication(body: SubmitApplicationRequest): Promise<ApplicationResult> {
      return unwrapData(
        await client.POST('/api/v1/mall/b2b2c/onboarding/applications', { body }),
      )
    },

    // Merchant auth
    async login(body: MerchantLoginRequest): Promise<MerchantLoginResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/auth/login', { body }),
      )
    },
    async logout(): Promise<void> {
      await client.POST('/api/v1/mall/merchant/auth/logout')
    },
    async me(): Promise<MerchantMeResponse> {
      return unwrapData(await client.GET('/api/v1/mall/merchant/me'))
    },

    // Sub-operators (OWNER only)
    async createOperator(body: CreateOperatorRequest): Promise<MerchantOperatorView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/operators', { body }),
      )
    },
    async updateOperatorStatus(
      operatorId: string,
      body: UpdateOperatorStatusRequest,
    ): Promise<MerchantOperatorView> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/operators/{operatorId}/status', {
          params: { path: { operatorId } },
          body,
        }),
      )
    },

    // Notifications
    async getNotificationUnreadCount(): Promise<{ unreadCount: number }> {
      return unwrapData(await client.GET('/api/v1/mall/merchant/notifications/unread-count'))
    },
    async listNotifications(query?: {
      page?: number
      pageSize?: number
      unreadOnly?: boolean
      eventType?: string
    }) {
      return unwrapData(
        await client.GET('/api/v1/mall/merchant/notifications', {
          params: { query },
        }),
      )
    },
    async markNotificationRead(notificationId: string) {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/notifications/{notificationId}/read', {
          params: { path: { notificationId } },
        }),
      )
    },
    async markAllNotificationsRead(eventType?: string): Promise<{ updatedCount: number }> {
      return unwrapData(
        await client.POST('/api/v1/mall/merchant/notifications/read-all', {
          body: eventType ? { eventType } : {},
        }),
      )
    },
  }
}
