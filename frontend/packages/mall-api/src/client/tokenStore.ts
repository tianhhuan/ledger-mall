import type { AuthRealm, RealmSession, RealmTokenStore, StorageLike } from './types'

export const REALM_STORAGE_PREFIX: Record<AuthRealm, string> = {
  admin: 'lm_admin_',
  merchant: 'lm_merchant_',
  member: 'lm_member_',
}

function createMemoryStorage(): StorageLike {
  const map = new Map<string, string>()
  return {
    get length() {
      return map.size
    },
    key(index: number) {
      return Array.from(map.keys())[index] ?? null
    },
    getItem(key: string) {
      return map.get(key) ?? null
    },
    setItem(key: string, value: string) {
      map.set(key, value)
    },
    removeItem(key: string) {
      map.delete(key)
    },
  }
}

function resolveDefaultStorage(): StorageLike {
  if (typeof globalThis !== 'undefined' && 'localStorage' in globalThis && globalThis.localStorage) {
    return globalThis.localStorage
  }
  return createMemoryStorage()
}

export function createRealmTokenStore(realm: AuthRealm, storage: StorageLike = resolveDefaultStorage()): RealmTokenStore {
  const prefix = REALM_STORAGE_PREFIX[realm]
  const sessionKey = `${prefix}session`
  const tokenKey = `${prefix}access_token`

  function getSession(): RealmSession | null {
    try {
      const raw = storage.getItem(sessionKey)
      if (raw) {
        const parsed = JSON.parse(raw) as Partial<RealmSession>
        if (typeof parsed.accessToken === 'string' && parsed.accessToken.length > 0) {
          return {
            accessToken: parsed.accessToken,
            refreshToken: typeof parsed.refreshToken === 'string' ? parsed.refreshToken : undefined,
            sessionId: typeof parsed.sessionId === 'string' ? parsed.sessionId : undefined,
            expiresAt: typeof parsed.expiresAt === 'number' ? parsed.expiresAt : undefined,
          }
        }
      }
      const fallbackToken = storage.getItem(tokenKey)
      return fallbackToken ? { accessToken: fallbackToken } : null
    } catch {
      return null
    }
  }

  function setSession(session: RealmSession): void {
    const normalized: RealmSession = {
      accessToken: session.accessToken,
      ...(session.refreshToken ? { refreshToken: session.refreshToken } : {}),
      ...(session.sessionId ? { sessionId: session.sessionId } : {}),
      ...(session.expiresAt !== undefined ? { expiresAt: session.expiresAt } : {}),
    }
    storage.setItem(sessionKey, JSON.stringify(normalized))
    storage.setItem(tokenKey, session.accessToken)
  }

  function clear(): void {
    // Strictly only clear keys under this realm's namespace prefix.
    const keysToDelete: string[] = []
    for (let i = 0; i < storage.length; i += 1) {
      const key = storage.key(i)
      if (key && key.startsWith(prefix)) {
        keysToDelete.push(key)
      }
    }
    for (const key of keysToDelete) {
      storage.removeItem(key)
    }
    storage.removeItem(sessionKey)
    storage.removeItem(tokenKey)
  }

  return {
    realm,
    prefix,
    getSession,
    setSession,
    getAccessToken: () => getSession()?.accessToken ?? null,
    getRefreshToken: () => getSession()?.refreshToken ?? null,
    getSessionId: () => getSession()?.sessionId ?? null,
    clear,
  }
}
