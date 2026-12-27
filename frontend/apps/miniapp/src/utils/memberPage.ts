import { onHide, onShow, onUnload } from '@dcloudio/uni-app'
import { ref } from 'vue'
import { miniappApi as api } from '../api/uniClient'

// Keep the native page and its route parameters alive across authentication.
export function useMemberPage(load: (current: () => boolean) => Promise<void>, reset: () => void,
                              locked = () => false, dispose?: () => void) {
  const signedIn = ref(false)
  const busy = ref(false)
  const error = ref('')
  let owner: string | null = null
  let revision = 0
  function sync() {
    const token = api.tokenStore.getAccessToken()
    if (token !== owner) {
      revision++
      reset()
      busy.value = false
      error.value = ''
      owner = token
    }
    signedIn.value = Boolean(token)
  }
  async function run(action: typeof load, replace = false) {
    sync()
    if (!signedIn.value || (busy.value && !replace)) return
    const id = ++revision
    const current = () => id === revision && owner === api.tokenStore.getAccessToken()
    busy.value = true
    error.value = ''
    try {
      await action(current)
    } catch (e) {
      if (current()) error.value = e instanceof Error ? e.message : '操作失败，请重试'
    } finally {
      if (id === revision) {
        busy.value = false
        sync()
      }
    }
  }
  function reload() {
    sync()
    if (!locked()) return run(load, true)
  }
  onShow(reload)
  function deactivate() {
    revision++
    busy.value = false
    dispose?.()
  }
  if (dispose) onHide(deactivate)
  onUnload(deactivate)
  return { signedIn, busy, error, reload, run }
}
