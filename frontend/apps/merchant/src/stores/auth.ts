import { computed, ref, shallowRef } from 'vue'
import { defineStore } from 'pinia'
import {
  createMerchantApi,
  type MerchantApi,
  type MerchantLoginRequest,
  type MerchantOperatorView,
  type MerchantRole,
  type MerchantView,
  type SystemModule,
} from '@/api/merchantClient'

let sharedMerchantApi: MerchantApi | undefined

export function configureMerchantApi(api: MerchantApi) {
  sharedMerchantApi = api
}

export function getMerchantApi(): MerchantApi {
  if (!sharedMerchantApi) {
    sharedMerchantApi = createMerchantApi()
  }
  return sharedMerchantApi
}

export const useMerchantAuthStore = defineStore('merchant-auth', () => {
  const api = getMerchantApi()
  const accessToken = ref<string | null>(api.tokenStore.getAccessToken())
  const operator = shallowRef<MerchantOperatorView | null>(null)
  const merchant = shallowRef<MerchantView | null>(null)
  const modules = shallowRef<SystemModule[]>([])
  const moduleChecked = ref(false)
  const b2b2cEnabled = ref(false)
  const probeError = ref('')
  const bootstrapped = ref(false)
  const kickedMessage = ref('')

  let probeFlight: Promise<boolean> | undefined
  let bootstrapFlight: Promise<void> | undefined
  let unauthorizedHandler: (() => void) | undefined

  const isAuthenticated = computed(() => Boolean(accessToken.value))
  const merchantId = computed(() => merchant.value?.merchantId ?? operator.value?.merchantId ?? '')
  const role = computed<MerchantRole | null>(() => operator.value?.roleCode ?? null)
  const hasFinanceAccess = computed(
    () => role.value === 'OWNER' || role.value === 'FINANCE',
  )
  const hasOperationsAccess = computed(
    () => role.value === 'OWNER' || role.value === 'OPERATOR',
  )

  function setUnauthorizedHandler(handler: () => void) {
    unauthorizedHandler = handler
  }

  function clearKickedMessage() {
    kickedMessage.value = ''
  }

  function resetSessionMemory() {
    operator.value = null
    merchant.value = null
    bootstrapped.value = false
    bootstrapFlight = undefined
  }

  function clearSession() {
    api.tokenStore.clear()
    accessToken.value = null
    resetSessionMemory()
  }

  function handleUnauthorized() {
    clearSession()
    kickedMessage.value = '会话已失效或账号/商户已被冻结，请重新登录'
    unauthorizedHandler?.()
  }

  function hasRole(allowedRoles?: readonly MerchantRole[]): boolean {
    if (!allowedRoles || allowedRoles.length === 0) return true
    if (!role.value) return false
    return allowedRoles.includes(role.value)
  }

  async function ensureModuleProbe(force = false): Promise<boolean> {
    if (moduleChecked.value && !force) {
      return b2b2cEnabled.value
    }
    if (probeFlight && !force) {
      return probeFlight
    }
    const task = api
      .probeB2b2cAvailability()
      .then((res) => {
        modules.value = res.modules
        b2b2cEnabled.value = res.b2b2cEnabled
        moduleChecked.value = true
        probeError.value = ''
        return res.b2b2cEnabled
      })
      .catch((error: unknown) => {
        modules.value = []
        b2b2cEnabled.value = false
        moduleChecked.value = true
        probeError.value =
          error instanceof Error ? error.message : '模块状态检测失败，请重试'
        return false
      })
      .finally(() => {
        if (probeFlight === task) {
          probeFlight = undefined
        }
      })

    probeFlight = task
    return task
  }

  async function bootstrap(force = false): Promise<void> {
    if (!accessToken.value) return
    if (bootstrapped.value && !force) return
    if (bootstrapFlight && !force) return bootstrapFlight

    const tokenSnapshot = accessToken.value
    const task = api
      .me()
      .then((meRes) => {
        if (accessToken.value !== tokenSnapshot) return
        operator.value = meRes.operator
        merchant.value = meRes.merchant
        bootstrapped.value = true
      })
      .finally(() => {
        if (bootstrapFlight === task) {
          bootstrapFlight = undefined
        }
      })

    bootstrapFlight = task
    return task
  }

  async function refreshMe(): Promise<void> {
    await bootstrap(true)
  }

  async function login(payload: MerchantLoginRequest): Promise<void> {
    kickedMessage.value = ''
    const res = await api.login(payload)
    api.tokenStore.setSession({
      accessToken: res.accessToken,
      expiresAt: Date.now() + res.expiresIn * 1000,
    })
    accessToken.value = res.accessToken
    resetSessionMemory()
    operator.value = res.operator
    await bootstrap(true)
  }

  async function logout(): Promise<void> {
    try {
      if (accessToken.value) {
        await api.logout()
      }
    } finally {
      clearSession()
      kickedMessage.value = ''
    }
  }

  return {
    accessToken,
    operator,
    merchant,
    modules,
    moduleChecked,
    b2b2cEnabled,
    probeError,
    bootstrapped,
    kickedMessage,
    isAuthenticated,
    merchantId,
    role,
    hasFinanceAccess,
    hasOperationsAccess,
    setUnauthorizedHandler,
    clearKickedMessage,
    handleUnauthorized,
    clearSession,
    hasRole,
    ensureModuleProbe,
    bootstrap,
    refreshMe,
    login,
    logout,
  }
})
