import { shallowRef } from 'vue'
import { defineStore } from 'pinia'
import type { PlaceOrderResponse } from '@/api/storefrontClient'

const STORAGE_PREFIX = 'lm_member_pay_session_'

export const usePaySessionStore = defineStore('storefront-pay-session', () => {
  const activePlacement = shallowRef<PlaceOrderResponse | null>(null)

  function savePlacement(res: PlaceOrderResponse) {
    activePlacement.value = res
    try {
      if (typeof localStorage !== 'undefined') {
        localStorage.setItem(`${STORAGE_PREFIX}${res.payOrder.payOrderNo}`, JSON.stringify(res))
      }
    } catch {
      // Ignore storage quota errors
    }
  }

  function loadPlacement(payOrderNo: string): PlaceOrderResponse | null {
    if (activePlacement.value?.payOrder.payOrderNo === payOrderNo) {
      return activePlacement.value
    }
    try {
      if (typeof localStorage !== 'undefined') {
        const raw = localStorage.getItem(`${STORAGE_PREFIX}${payOrderNo}`)
        if (raw) {
          const parsed = JSON.parse(raw) as PlaceOrderResponse
          if (parsed?.payOrder?.payOrderNo === payOrderNo) {
            activePlacement.value = parsed
            return parsed
          }
        }
      }
    } catch {
      // Ignore storage parse errors
    }
    return null
  }

  function clearPlacement(payOrderNo?: string) {
    if (!payOrderNo || activePlacement.value?.payOrder.payOrderNo === payOrderNo) {
      activePlacement.value = null
    }
    if (payOrderNo) {
      try {
        if (typeof localStorage !== 'undefined') {
          localStorage.removeItem(`${STORAGE_PREFIX}${payOrderNo}`)
        }
      } catch {
        // Ignore storage errors
      }
    }
  }

  return {
    activePlacement,
    savePlacement,
    loadPlacement,
    clearPlacement,
  }
})
