import { ApiError } from '../client'

const SAFE_HTTP_PROTOCOLS = new Set(['http:', 'https:'])

/**
 * Validates that a URL is a safe http(s) URL (or a safe root-relative path) and
 * rejects dangerous schemes such as `javascript:`, `data:`, or `vbscript:`.
 */
export function safeHttpUrl(raw: unknown): string | undefined {
  if (typeof raw !== 'string') return undefined
  const trimmed = raw.trim()
  if (!trimmed) return undefined
  if (trimmed.startsWith('/')) {
    if (trimmed.startsWith('//') || trimmed.startsWith('/\\')) return undefined
    return trimmed
  }
  try {
    const parsed = new URL(trimmed)
    if (!SAFE_HTTP_PROTOCOLS.has(parsed.protocol)) return undefined
    return parsed.href
  } catch {
    return undefined
  }
}

/**
 * Returns a safely escaped CSS `url("...")` value for backgroundImage bindings,
 * or `undefined` if the URL is not a safe http(s)/root-relative URL.
 */
export function safeCssBgImage(raw: unknown): string | undefined {
  const safe = safeHttpUrl(raw)
  if (!safe) return undefined
  const escaped = safe.replace(/["\\\r\n\f]/g, (ch) => encodeURIComponent(ch))
  return `url("${escaped}")`
}

/**
 * Validates a safe internal SPA path (starts with `/` and is not protocol-relative `//` or `/\`).
 */
export function safeInternalPath(raw: unknown): string | undefined {
  if (typeof raw !== 'string') return undefined
  const trimmed = raw.trim()
  if (!trimmed.startsWith('/') || trimmed.startsWith('//') || trimmed.startsWith('/\\')) {
    return undefined
  }
  return trimmed
}

/**
 * Determines whether a client should rotate an Idempotency-Key after an error.
 * Confirmed 4xx business rejections (validation, captcha, quota) rotate the key;
 * network errors and 5xx responses keep the same key so retries deduplicate safely.
 */
export function shouldRotateIdempotencyKey(error: unknown): boolean {
  return error instanceof ApiError && error.status >= 400 && error.status < 500
}
