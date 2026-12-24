import { ref } from 'vue'
import { miniappApi as api } from '../../api/uniClient'

export function useHistory() {
  const words = ref<string[]>([])
  const error = ref(false)
  let owner: string | null | undefined
  let key = ''
  let revision = 0
  let pending: string[] = []

  function save(next: string[]) {
    words.value = next
    try {
      if (next.length) uni.setStorageSync(key, next)
      else uni.removeStorageSync(key)
      error.value = false
    } catch {
      error.value = true
    }
  }

  function remember(word: string) {
    if (!word || owner !== api.tokenStore.getAccessToken()) return
    if (!key) {
      pending = [...pending, word].slice(-8)
      return
    }
    save([word, ...words.value.filter(w => w !== word)].slice(0, 8))
  }

  async function refresh() {
    const current = ++revision
    const token = api.tokenStore.getAccessToken()
    if (owner === token && key && !error.value) return
    if (owner !== token) pending = []
    owner = token
    words.value = []
    key = ''
    error.value = false
    try {
      const member = token ? await api.currentMember() : null
      if (current !== revision) return
      if (token !== api.tokenStore.getAccessToken()) return refresh()
      key = `lm_search:${api.tenantId}:${member ? 'member:' + member.id : 'guest'}`
      const stored: unknown = uni.getStorageSync(key)
      if (Array.isArray(stored)) {
        words.value = stored.filter((w): w is string => typeof w === 'string').slice(0, 8)
      }
      pending.splice(0).forEach(remember)
    } catch {
      if (current !== revision) return
      if (token !== api.tokenStore.getAccessToken()) return refresh()
      error.value = true
    }
  }

  function remove(word?: string) {
    if (key && owner === api.tokenStore.getAccessToken()) {
      save(word ? words.value.filter(w => w !== word) : [])
    }
  }
  return { words, error, remember, refresh, remove }
}
