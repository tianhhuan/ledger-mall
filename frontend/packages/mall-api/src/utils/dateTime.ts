export interface FormatUtcDateTimeOptions {
  timeZone?: string
  includeSeconds?: boolean
  fallback?: string
}

export function formatUtcDateTime(
  iso: string | null | undefined,
  options: FormatUtcDateTimeOptions = {},
): string {
  const { timeZone, includeSeconds = true, fallback = '—' } = options
  if (!iso || typeof iso !== 'string') {
    return fallback
  }
  const timestamp = Date.parse(iso)
  if (Number.isNaN(timestamp)) {
    return fallback
  }

  const formatter = new Intl.DateTimeFormat('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    ...(includeSeconds ? { second: '2-digit' } : {}),
    hour12: false,
    ...(timeZone ? { timeZone } : {}),
  })

  const parts = formatter.formatToParts(new Date(timestamp))
  const map = new Map(parts.map((part) => [part.type, part.value]))
  const datePart = `${map.get('year')}-${map.get('month')}-${map.get('day')}`
  const timePart = includeSeconds
    ? `${map.get('hour')}:${map.get('minute')}:${map.get('second')}`
    : `${map.get('hour')}:${map.get('minute')}`
  return `${datePart} ${timePart}`
}
