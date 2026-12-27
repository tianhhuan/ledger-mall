import { nextTick, onBeforeUnmount, ref, shallowRef } from 'vue'
import { buildQrMatrix, createServerClock, formatServerCountdown } from '@ledgermall/api'
import { miniappApi as api } from '../api/uniClient'

type Credential = Awaited<ReturnType<typeof api.issuePickupCredential>>
export const qrSize = 205

// Draw black runs, not individual Vue nodes. Four white modules on every side;
// integer coordinates keep module boundaries sharp at the native canvas size.
function drawQr(id: string, token: string) {
  const matrix = buildQrMatrix(token)
  const scale = Math.floor(qrSize / (matrix.length + 8))
  const inset = Math.floor((qrSize - matrix.length * scale) / 2)
  const canvas = uni.createCanvasContext(id)
  canvas.setFillStyle('#ffffff')
  canvas.fillRect(0, 0, qrSize, qrSize)
  canvas.setFillStyle('#000000')
  matrix.forEach((row, y) => {
    let start = -1
    for (let x = 0; x <= row.length; x++) {
      if (row[x]) {
        if (start < 0) start = x
      } else if (start >= 0) {
        canvas.fillRect(inset + start * scale, inset + y * scale, (x - start) * scale, scale)
        start = -1
      }
    }
  })
  canvas.draw(false)
}

export function usePickupCredential() {
  // Do not pass the plaintext QR token to the template, page data or storage.
  const credential = shallowRef<Pick<Credential, 'shortCode' | 'storeName' | 'storeAddress' | 'maxAttempts'> | null>(null)
  const error = ref('')
  const busy = ref(false)
  const countdown = ref('')
  const canvasId = ref('')
  let revision = 0
  let timer: ReturnType<typeof setTimeout> | undefined
  let flight: Promise<Credential> | undefined

  function clear() {
    revision++
    clearTimeout(timer)
    credential.value = null
    canvasId.value = ''
    countdown.value = ''
    busy.value = false
    error.value = ''
  }

  async function issue(orderNo: string, storeId: string) {
    if (busy.value) return
    clear()
    busy.value = true
    const id = revision
    const owner = api.tokenStore.getAccessToken()
    const current = () => id === revision && owner === api.tokenStore.getAccessToken()
    try {
      // A request started before onHide can still rotate the backend credential.
      // Wait for it before reissuing so that a late request cannot revoke our new QR.
      if (flight) await flight.catch(() => undefined)
      if (!current()) return
      const started = Date.now()
      const request = api.issuePickupCredential(orderNo)
      flight = request
      const value = await request
      if (!current()) return
      if (value.orderNo !== orderNo || value.storeId !== storeId || !value.credentialToken ||
          !/^\d{6}$/.test(value.shortCode) || !Number.isFinite(Date.parse(value.serverTime))) {
        throw new Error('Invalid pickup response')
      }
      const clock = createServerClock(value.serverTime, started)
      const expiresAt = value.expiresAt
      const tick = () => {
        if (id !== revision) return false
        if (!current()) { clear(); return false }
        const left = clock.remainingMs(expiresAt)
        if (left <= 0) {
          clear()
          error.value = '凭证已过期，请刷新后出示'
          return false
        }
        countdown.value = formatServerCountdown(Math.ceil(left / 1000) * 1000)
        timer = setTimeout(tick, left % 1000 || 1000)
        return true
      }
      if (!tick()) return
      const { shortCode, storeName, storeAddress, maxAttempts } = value
      credential.value = { shortCode, storeName, storeAddress, maxAttempts }
      canvasId.value = `pickup-qr-${id}`
      await nextTick()
      if (!current()) return
      try {
        drawQr(canvasId.value, value.credentialToken)
      } catch {
        canvasId.value = '' // Keep the short code available on devices without canvas support.
      }
    } catch {
      if (current()) error.value = '无法获取自提凭证，请检查订单或售后状态后重试'
    } finally {
      if (id === revision) busy.value = false
      if (id === revision || !busy.value) flight = undefined
    }
  }
  onBeforeUnmount(clear)
  return { credential, canvasId, countdown, busy, error, issue, clear }
}
