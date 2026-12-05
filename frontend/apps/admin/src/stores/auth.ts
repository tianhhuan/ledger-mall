import { computed, ref, shallowRef } from 'vue'
import { defineStore } from 'pinia'
import {
  detectDeploymentPath,
  hasModule,
  listEnabledModuleKeys,
  type DeploymentPath,
} from '@ledgermall/api'
import {
  createAdminApi,
  type AdminApi,
  type CurrentUserResponse,
  type LoginRequest,
  type SystemModule,
} from '@/api/adminClient'

let sharedAdminApi: AdminApi | undefined

export function configureAdminApi(api: AdminApi) {
  sharedAdminApi = api
}

export function getAdminApi(): AdminApi {
  if (!sharedAdminApi) {
    sharedAdminApi = createAdminApi()
  }
  return sharedAdminApi
}

export const useAuthStore = defineStore('admin-auth', () => {
  const api = getAdminApi()
  const accessToken = ref<string | null>(api.tokenStore.getAccessToken())
  const user = shallowRef<CurrentUserResponse | null>(null)
  const modules = shallowRef<SystemModule[]>([])
  const bootstrapped = ref(false)

  let bootstrapFlight: Promise<void> | undefined
  let unauthorizedHandler: (() => void) | undefined

  const isAuthenticated = computed(() => Boolean(accessToken.value))
  const isSuperAdmin = computed(() => user.value?.profile.isSuperAdmin === true)
  const permissions = computed<readonly string[]>(() => user.value?.permissions ?? [])
  const enabledModuleKeys = computed<ReadonlySet<string>>(() => listEnabledModuleKeys(modules.value))
  const deploymentPath = computed<DeploymentPath>(() => detectDeploymentPath(modules.value))

  function setUnauthorizedHandler(handler: () => void) {
    unauthorizedHandler = handler
  }

  function resetMemoryState() {
    user.value = null
    modules.value = []
    bootstrapped.value = false
    bootstrapFlight = undefined
  }

  function clearSession() {
    api.tokenStore.clear()
    accessToken.value = null
    resetMemoryState()
  }

  function handleUnauthorized() {
    clearSession()
    unauthorizedHandler?.()
  }

  function hasPermission(permission?: string): boolean {
    if (!permission) return true
    if (isSuperAdmin.value) return true
    return permissions.value.includes(permission)
  }

  function isModuleEnabled(moduleKey?: string): boolean {
    if (!moduleKey) return true
    return hasModule(modules.value, moduleKey)
  }

  async function bootstrap(force = false): Promise<void> {
    if (!accessToken.value) return
    if (bootstrapped.value && !force) return
    if (bootstrapFlight) return bootstrapFlight

    const tokenSnapshot = accessToken.value
    const task = Promise.all([api.me(), api.listSystemModules()])
      .then(([currentUser, systemModules]) => {
        if (accessToken.value !== tokenSnapshot) return
        user.value = currentUser
        modules.value = systemModules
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

  async function login(payload: LoginRequest): Promise<void> {
    const tokens = await api.login(payload)
    api.tokenStore.setSession({
      accessToken: tokens.accessToken,
      refreshToken: tokens.refreshToken,
      sessionId: tokens.sessionId,
      expiresAt: Date.now() + tokens.accessTokenExpiresIn * 1000,
    })
    accessToken.value = tokens.accessToken
    resetMemoryState()
    await bootstrap(true)
  }

  async function logout(): Promise<void> {
    try {
      if (accessToken.value) {
        await api.logout()
      }
    } finally {
      clearSession()
    }
  }

  return {
    accessToken,
    user,
    modules,
    bootstrapped,
    isAuthenticated,
    isSuperAdmin,
    permissions,
    enabledModuleKeys,
    deploymentPath,
    setUnauthorizedHandler,
    handleUnauthorized,
    clearSession,
    hasPermission,
    isModuleEnabled,
    bootstrap,
    login,
    logout,
  }
})
