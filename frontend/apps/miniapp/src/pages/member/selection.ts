import { miniappApi as api } from '../../api/uniClient'

type Selection = { addressId: string } | { couponNo: string }
// One-shot result, never persisted. Discard on session change, cancel or page unload.
let result: { token: string; value: Selection } | undefined
export function returnSelection(value: Selection) {
  const token = api.tokenStore.getAccessToken()
  if (!token) return
  result = { token, value }
  uni.navigateBack({ fail: () => { result = undefined } })
}
export function takeSelection() {
  const pending = result
  result = undefined
  return pending?.token === api.tokenStore.getAccessToken() ? pending?.value : undefined
}
