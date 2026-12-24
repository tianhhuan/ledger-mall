import { unwrapData } from '@ledgermall/api'
import type {
  MallSchemas,
  StorefrontApiContext,
  StorefrontProbeResult,
} from './shared'
import type { SpuPage } from './catalog'

export type MallChannel = MallSchemas['MallChannel']
export type MemberRegisterRequest = MallSchemas['MallMemberRegisterRequest']
export type MemberLoginRequest = MallSchemas['MallMemberLoginRequest']
export type MemberLoginResponse = MallSchemas['MallMemberLoginResponse']
export type MemberView = MallSchemas['MallMemberView']

export type MemberAddressView = MallSchemas['MallMemberAddressView']
export type MemberAddressListResponse = MallSchemas['MallMemberAddressListResponse']
export type SaveMemberAddressRequest = MallSchemas['MallSaveMemberAddressRequest']
export type FavoriteStatusView = MallSchemas['MallFavoriteStatusView']

export type OpsSlotType = MallSchemas['MallOpsSlotType']
export type OpsSlotView = MallSchemas['MallOpsSlotView']
export type OpsSlotListResponse = MallSchemas['MallOpsSlotListResponse']
export type PlatformAgreementView = MallSchemas['MallPlatformAgreementView']
export type PlatformAgreementListResponse = MallSchemas['MallAgreementListResponse']
export type CaptchaIssueResponse = MallSchemas['MallCaptchaIssueResponse']
export type CaptchaVerifyResponse = MallSchemas['MallCaptchaVerifyResponse']
export type CaptchaPolicyView = MallSchemas['MallCaptchaPolicyView']
export type OAuthProvider = MallSchemas['MallOauthProvider']
export type MemberOauthBindingView = MallSchemas['MallMemberOauthBindingView']
export type WechatAuthorizeUrlResponse = MallSchemas['MallWechatAuthorizeUrlResponse']
export type WechatOAuthLoginResponse = MallSchemas['MallWechatOAuthLoginResponse']
export type WechatQuickBindRequest = MallSchemas['MallWechatQuickBindRequest']

export function createStorefrontMemberApi({ client, fetchImpl, buildUrl }: StorefrontApiContext) {
  return {
    /**
     * Probes deployment path at startup strictly via `/api/v1/mall/admin/merchants`:
     * - 401/403 (or 2xx) => `b2b2c` (`b2cLoyaltyEnabled = false`, zero calls to `/api/v1/mall/b2c/*`)
     * - 404 => `b2c` (`b2cLoyaltyEnabled = true`)
     * - Network error / 5xx => throws so UI can show retryable degraded notice
     */
    async probeStorefrontPath(): Promise<StorefrontProbeResult> {
      const res = await fetchImpl(buildUrl('/api/v1/mall/admin/merchants'), {
        method: 'GET',
        headers: { Accept: 'application/json' },
      })

      if (res.status === 401 || res.status === 403 || res.ok) {
        return {
          deploymentPath: 'b2b2c',
          b2cLoyaltyEnabled: false,
        }
      }

      if (res.status === 404) {
        return {
          deploymentPath: 'b2c',
          b2cLoyaltyEnabled: true,
        }
      }

      throw new Error(`部署路径探测失败（HTTP ${res.status}）`)
    },

    // Auth & Member
    async register(body: MemberRegisterRequest): Promise<MemberView> {
      return unwrapData(await client.POST('/api/v1/mall/auth/register', { body }))
    },
    async login(body: MemberLoginRequest): Promise<MemberLoginResponse> {
      return unwrapData(await client.POST('/api/v1/mall/auth/login', { body }))
    },
    async logout(): Promise<void> {
      await client.POST('/api/v1/mall/auth/logout')
    },
    async me(): Promise<MemberView> {
      return unwrapData(await client.GET('/api/v1/mall/members/me'))
    },

    // Member Address Book
    async listAddresses(): Promise<MemberAddressListResponse> {
      return unwrapData(await client.GET('/api/v1/mall/addresses'))
    },
    async createAddress(body: SaveMemberAddressRequest): Promise<MemberAddressView> {
      return unwrapData(await client.POST('/api/v1/mall/addresses', { body }))
    },
    async updateAddress(id: string, body: SaveMemberAddressRequest): Promise<MemberAddressView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/addresses/{id}', {
          params: { path: { id } },
          body,
        }),
      )
    },
    async deleteAddress(id: string): Promise<MemberAddressListResponse> {
      return unwrapData(
        await client.DELETE('/api/v1/mall/addresses/{id}', {
          params: { path: { id } },
        }),
      )
    },
    async setDefaultAddress(id: string): Promise<MemberAddressView> {
      return unwrapData(
        await client.POST('/api/v1/mall/addresses/{id}/default', {
          params: { path: { id } },
        }),
      )
    },

    // Favorites
    async listFavorites(query?: { page?: number; pageSize?: number }): Promise<SpuPage> {
      return unwrapData(
        await client.GET('/api/v1/mall/favorites', {
          params: { query },
        }),
      )
    },
    async getFavoriteStatus(spuId: string): Promise<FavoriteStatusView> {
      return unwrapData(
        await client.GET('/api/v1/mall/favorites/{spuId}', {
          params: { path: { spuId } },
        }),
      )
    },
    async addFavorite(spuId: string): Promise<FavoriteStatusView> {
      return unwrapData(
        await client.PUT('/api/v1/mall/favorites/{spuId}', {
          params: { path: { spuId } },
        }),
      )
    },
    async removeFavorite(spuId: string): Promise<FavoriteStatusView> {
      return unwrapData(
        await client.DELETE('/api/v1/mall/favorites/{spuId}', {
          params: { path: { spuId } },
        }),
      )
    },

    async listArticles(query: { kind?: MallSchemas['MallArticle']['kind']; categoryId?: string; page: number }) {
      return unwrapData(await client.GET('/api/v1/mall/articles', { params: { query } }))
    },
    async getArticle(id: string) {
      return unwrapData(await client.GET('/api/v1/mall/articles/{id}', { params: { path: { id } } }))
    },
    // Slice S3: Ops Slots & Platform Agreements
    async listStoreOpsSlots(slotType?: OpsSlotType): Promise<OpsSlotListResponse> {
      return unwrapData(
        await client.GET('/api/v1/mall/ops/slots', {
          params: { query: slotType ? { slotType } : undefined },
        }),
      )
    },
    async listStoreAgreements(): Promise<PlatformAgreementListResponse> {
      return unwrapData(await client.GET('/api/v1/mall/agreements'))
    },
    async getStoreAgreement(agreementCode: string): Promise<PlatformAgreementView> {
      return unwrapData(
        await client.GET('/api/v1/mall/agreements/{agreementCode}', {
          params: { path: { agreementCode } },
        }),
      )
    },

    // Notifications
    async getNotificationUnreadCount(): Promise<{ unreadCount: number }> {
      return unwrapData(await client.GET('/api/v1/mall/notifications/unread-count'))
    },
    async listNotifications(query?: {
      page?: number
      pageSize?: number
      unreadOnly?: boolean
      eventType?: string
    }) {
      return unwrapData(
        await client.GET('/api/v1/mall/notifications', {
          params: { query },
        }),
      )
    },
    async markNotificationRead(notificationId: string) {
      return unwrapData(
        await client.POST('/api/v1/mall/notifications/{notificationId}/read', {
          params: { path: { notificationId } },
        }),
      )
    },
    async markAllNotificationsRead(eventType?: string): Promise<{ updatedCount: number }> {
      return unwrapData(
        await client.POST('/api/v1/mall/notifications/read-all', {
          body: eventType ? { eventType } : {},
        }),
      )
    },
    async issueCaptcha(): Promise<CaptchaIssueResponse> {
      return unwrapData(await client.GET('/api/v1/mall/captcha'))
    },
    async verifyCaptcha(captchaId: string, captchaCode: string): Promise<CaptchaVerifyResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/captcha/verify', {
          body: { captchaId, captchaCode },
        }),
      )
    },
    async getCaptchaPolicy(): Promise<CaptchaPolicyView> {
      return unwrapData(await client.GET('/api/v1/mall/risk/captcha-policy'))
    },

    // WeChat OAuth2 & Account Binding
    async getWechatAuthorizeUrl(params: {
      redirectUri: string
      scope?: 'snsapi_base' | 'snsapi_userinfo'
      state?: string
    }): Promise<WechatAuthorizeUrlResponse> {
      return unwrapData(
        await client.GET('/api/v1/mall/auth/wechat/authorize-url', {
          params: { query: params },
        }),
      )
    },
    async wechatMpLogin(code: string, channel?: MallChannel): Promise<WechatOAuthLoginResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/auth/wechat/mp/login', {
          body: { code, channel },
        }),
      )
    },
    async wechatMiniappLogin(code: string, channel?: MallChannel): Promise<WechatOAuthLoginResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/auth/wechat/miniapp/login', {
          body: { code, channel },
        }),
      )
    },
    async wechatQuickBind(body: WechatQuickBindRequest): Promise<WechatOAuthLoginResponse> {
      return unwrapData(
        await client.POST('/api/v1/mall/auth/wechat/quick-bind', { body }),
      )
    },
    async listMemberOauthBindings(): Promise<MallSchemas['MallMemberOauthBindingListResponse']> {
      return unwrapData(await client.GET('/api/v1/mall/members/me/oauth-bindings'))
    },
    async bindMemberWechat(code: string, provider: OAuthProvider = 'WECHAT_MP'): Promise<MemberOauthBindingView> {
      return unwrapData(
        await client.POST('/api/v1/mall/members/me/oauth-bindings/wechat', {
          body: { provider, code },
        }),
      )
    },
    async unbindMemberWechat(provider: OAuthProvider): Promise<MallSchemas['MallUnbindOauthResponse']> {
      return unwrapData(
        await client.DELETE('/api/v1/mall/members/me/oauth-bindings/{provider}', {
          params: { path: { provider } },
        }),
      )
    },
  }
}
