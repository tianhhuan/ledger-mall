import { computed, ref, shallowRef } from 'vue'
import { defineStore } from 'pinia'
import {
  createStorefrontApi,
  type DeploymentPath,
  type MemberLoginRequest,
  type MemberRegisterRequest,
  type MemberView,
  type StorefrontApi,
} from '@/api/storefrontClient'

let sharedStorefrontApi: StorefrontApi | undefined

export function configureStorefrontApi(api: StorefrontApi) {
  sharedStorefrontApi = api
}

export function getStorefrontApi(): StorefrontApi {
  if (!sharedStorefrontApi) {
    sharedStorefrontApi = createStorefrontApi()
  }
  return sharedStorefrontApi
}

export const useMemberAuthStore = defineStore('member-auth', () => {
  const api = getStorefrontApi()
  const accessToken = ref<string | null>(api.tokenStore.getAccessToken())
  const member = shallowRef<MemberView | null>(null)
  const deploymentPath = ref<DeploymentPath | 'unknown'>('unknown')
  const b2cLoyaltyEnabled = ref(false)
  const pathChecked = ref(false)
  const probeError = ref('')
  const bootstrapped = ref(false)
  const kickedMessage = ref('')

  let probeFlight: Promise<boolean> | undefined
  let bootstrapFlight: Promise<void> | undefined
  let unauthorizedHandler: (() => void) | undefined

  const isAuthenticated = computed(() => Boolean(accessToken.value))

  function setUnauthorizedHandler(handler: () => void) {
    unauthorizedHandler = handler
  }

  function clearKickedMessage() {
    kickedMessage.value = ''
  }

  function resetSessionMemory() {
    member.value = null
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
    kickedMessage.value = '登录会话已失效，请重新登录'
    unauthorizedHandler?.()
  }

  async function ensurePathProbe(force = false): Promise<boolean> {
    if (pathChecked.value && !force) {
      return b2cLoyaltyEnabled.value
    }
    if (probeFlight && !force) {
      return probeFlight
    }
    const task = api
      .probeStorefrontPath()
      .then((res) => {
        deploymentPath.value = res.deploymentPath
        b2cLoyaltyEnabled.value = res.b2cLoyaltyEnabled
        pathChecked.value = true
        probeError.value = ''
        return res.b2cLoyaltyEnabled
      })
      .catch((error: unknown) => {
        deploymentPath.value = 'unknown'
        b2cLoyaltyEnabled.value = false
        pathChecked.value = false
        probeError.value =
          error instanceof Error ? error.message : '服务路径探测失败，请检查网络后重试'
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
        member.value = meRes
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

  async function register(payload: MemberRegisterRequest): Promise<MemberView> {
    return api.register({
      channel: 'H5',
      ...payload,
    })
  }

  async function login(payload: MemberLoginRequest): Promise<void> {
    kickedMessage.value = ''
    const res = await api.login({
      channel: 'H5',
      ...payload,
    })
    api.tokenStore.setSession({
      accessToken: res.accessToken,
      expiresAt: Date.now() + res.expiresIn * 1000,
    })
    accessToken.value = res.accessToken
    resetSessionMemory()
    member.value = res.member
    bootstrapped.value = true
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
    member,
    deploymentPath,
    b2cLoyaltyEnabled,
    pathChecked,
    probeError,
    bootstrapped,
    kickedMessage,
    isAuthenticated,
    setUnauthorizedHandler,
    clearKickedMessage,
    handleUnauthorized,
    clearSession,
    ensurePathProbe,
    bootstrap,
    register,
    login,
    logout,
  }
})
