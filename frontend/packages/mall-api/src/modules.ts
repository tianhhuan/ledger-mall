import type { components as B2b2cComponents } from './generated/b2b2c'

export type SystemModule = B2b2cComponents['schemas']['SystemModule']
export type SystemModuleListResponse = B2b2cComponents['schemas']['SystemModuleListResponse']
export type DeploymentPath = 'b2c' | 'b2b2c' | 'unknown'

export function hasModule(modules: readonly SystemModule[] | undefined | null, key: string): boolean {
  if (!Array.isArray(modules)) {
    return false
  }
  return modules.some((item) => item.key === key && item.enabled === true)
}

export function listEnabledModuleKeys(modules: readonly SystemModule[] | undefined | null): Set<string> {
  if (!Array.isArray(modules)) {
    return new Set()
  }
  return new Set(modules.filter((item) => item.enabled === true).map((item) => item.key))
}

export function detectDeploymentPath(modules: readonly SystemModule[] | undefined | null): DeploymentPath {
  const b2cEnabled = hasModule(modules, 'mall-b2c')
  const b2b2cEnabled = hasModule(modules, 'mall-b2b2c')
  if (b2cEnabled && !b2b2cEnabled) {
    return 'b2c'
  }
  if (b2b2cEnabled && !b2cEnabled) {
    return 'b2b2c'
  }
  return 'unknown'
}
