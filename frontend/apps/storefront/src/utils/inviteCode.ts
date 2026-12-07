import type { LocationQuery } from 'vue-router'
import type { StorefrontApi } from '@/api/storefrontClient'

export const PENDING_INVITE_CODE_KEY = 'lm_pending_invite_code'
let memoryPendingInviteCode = ''

export function extractInviteCodeFromQuery(query: LocationQuery | Record<string, unknown>): string {
  const raw = query.inviteCode
  const value = Array.isArray(raw) ? raw[0] : raw
  return typeof value === 'string' ? value.trim() : ''
}

export function savePendingInviteCode(code: string): void {
  const trimmed = code.trim()
  if (!trimmed) return
  memoryPendingInviteCode = trimmed
  try {
    if (typeof window !== 'undefined' && window.localStorage && typeof window.localStorage.setItem === 'function') {
      window.localStorage.setItem(PENDING_INVITE_CODE_KEY, trimmed)
    }
  } catch {
    // Ignore storage quota errors
  }
}

export function getPendingInviteCode(): string {
  try {
    if (typeof window !== 'undefined' && window.localStorage && typeof window.localStorage.getItem === 'function') {
      const stored = window.localStorage.getItem(PENDING_INVITE_CODE_KEY)?.trim()
      if (stored) return stored
    }
  } catch {
    // Ignore storage read errors
  }
  return memoryPendingInviteCode
}

export function clearPendingInviteCode(): void {
  memoryPendingInviteCode = ''
  try {
    if (typeof window !== 'undefined' && window.localStorage && typeof window.localStorage.removeItem === 'function') {
      window.localStorage.removeItem(PENDING_INVITE_CODE_KEY)
    }
  } catch {
    // Ignore storage remove errors
  }
}

export function captureInviteCodeFromQuery(query: LocationQuery | Record<string, unknown>): string {
  const code = extractInviteCodeFromQuery(query)
  if (code) {
    savePendingInviteCode(code)
  }
  return code
}

/**
 * Attempts to bind a previously captured referrer inviteCode after authentication.
 * Clears the stored invite code on success or deterministic business rejection (4xx)
 * so it will not loop on subsequent navigations.
 */
export async function bindPendingInviteCodeIfAny(
  api: Pick<StorefrontApi, 'bindDistributorReferrer'>,
): Promise<boolean> {
  const code = getPendingInviteCode()
  if (!code) return false
  try {
    await api.bindDistributorReferrer({ inviteCode: code })
    clearPendingInviteCode()
    return true
  } catch (error: unknown) {
    const status = (error as { status?: number } | null)?.status
    if (typeof status === 'number' && status >= 400 && status < 500 && status !== 401) {
      clearPendingInviteCode()
    }
    return false
  }
}
