import { createIdempotencyKey } from '@ledgermall/api'
import { miniappApi as api } from '../api/uniClient'

const VISITOR_STORAGE_KEY = 'ledgermall:miniapp:visitor'

export function miniVisitorId(): string {
  try {
    const existing = uni.getStorageSync(VISITOR_STORAGE_KEY)
    if (typeof existing === 'string' && existing.length > 0) return existing
    const generated = createIdempotencyKey('mvisitor')
    uni.setStorageSync(VISITOR_STORAGE_KEY, generated)
    return generated
  } catch {
    return 'mini-anonymous'
  }
}

export function trackMiniEvent(
  eventType: 'PRODUCT_VIEW' | 'ADD_TO_CART' | 'CHECKOUT_START',
  payload?: { spuId?: string; skuId?: string },
): void {
  if (typeof api.recordAnalyticsEvent !== 'function') return
  void api
    .recordAnalyticsEvent({
      eventId: createIdempotencyKey('mevt'),
      eventType,
      visitorId: miniVisitorId(),
      ...(payload?.spuId ? { spuId: payload.spuId } : {}),
      ...(payload?.skuId ? { skuId: payload.skuId } : {}),
    })
    .catch(() => {})
}
