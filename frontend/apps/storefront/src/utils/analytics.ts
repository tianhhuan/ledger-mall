import { createIdempotencyKey } from '@ledgermall/api'
import type { AnalyticsClientEventType, StorefrontApi } from '@/api/storefrontClient'

const VISITOR_STORAGE_KEY = 'ledgermall:storefront:visitor'

export function storefrontVisitorId(): string {
  try {
    if (typeof localStorage !== 'undefined') {
      const existing = localStorage.getItem(VISITOR_STORAGE_KEY)
      if (existing) return existing
      const generated = createIdempotencyKey('visitor')
      localStorage.setItem(VISITOR_STORAGE_KEY, generated)
      return generated
    }
  } catch {
    // fall through to ephemeral visitor id
  }
  return 'visitor-anonymous'
}

export function trackStorefrontEvent(
  api: Pick<StorefrontApi, 'recordAnalyticsEvent'>,
  eventType: AnalyticsClientEventType,
  payload?: { spuId?: string; skuId?: string },
): void {
  if (typeof api.recordAnalyticsEvent !== 'function') return
  void api
    .recordAnalyticsEvent({
      eventId: createIdempotencyKey('evt'),
      eventType,
      visitorId: storefrontVisitorId(),
      ...(payload?.spuId ? { spuId: payload.spuId } : {}),
      ...(payload?.skuId ? { skuId: payload.skuId } : {}),
    })
    .catch(() => {})
}
