export interface ServerClockSnapshot {
  /** Current server-aligned epoch milliseconds. */
  nowMs: () => number
  /** Remaining milliseconds until the given ISO timestamp, clamped at zero. */
  remainingMs: (expiresAt: string | null | undefined) => number
}

/**
 * Builds a server-time based clock from a response serverTime snapshot.
 * Local clock drift after receipt is applied relative to the captured receive time,
 * keeping countdowns authoritative to the backend instead of the device clock.
 */
export function createServerClock(
  serverTime: string | null | undefined,
  receivedAtMs: number = Date.now(),
): ServerClockSnapshot {
  const parsed = serverTime ? Date.parse(serverTime) : Number.NaN
  const offsetMs = Number.isNaN(parsed) ? 0 : parsed - receivedAtMs
  const nowMs = () => Date.now() + offsetMs
  return {
    nowMs,
    remainingMs(expiresAt) {
      if (!expiresAt) return 0
      const target = Date.parse(expiresAt)
      if (Number.isNaN(target)) return 0
      return Math.max(0, target - nowMs())
    },
  }
}

export function formatServerCountdown(remainingMsValue: number): string {
  if (!Number.isFinite(remainingMsValue) || remainingMsValue <= 0) return '00:00:00'
  let totalSeconds = Math.floor(remainingMsValue / 1000)
  const days = Math.floor(totalSeconds / 86_400)
  totalSeconds -= days * 86_400
  const hours = Math.floor(totalSeconds / 3600)
  totalSeconds -= hours * 3600
  const minutes = Math.floor(totalSeconds / 60)
  const seconds = totalSeconds - minutes * 60
  const hh = String(hours + days * 24).padStart(2, '0')
  return `${hh}:${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')}`
}
