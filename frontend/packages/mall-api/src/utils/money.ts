export interface FormatCentsOptions {
  symbol?: string
  showPlus?: boolean
  grouping?: boolean
  fallback?: string
}

const CENTS_INT_PATTERN = /^-?\d+$/
const YUAN_INPUT_PATTERN = /^(-?)(\d+)(?:\.(\d{1,2}))?$/

function toBigIntCents(cents: number | string | bigint): bigint {
  if (typeof cents === 'bigint') {
    return cents
  }
  if (typeof cents === 'number') {
    if (!Number.isSafeInteger(cents)) {
      throw new RangeError(`Expected safe integer cents, received: ${cents}`)
    }
    return BigInt(cents)
  }
  const trimmed = cents.trim()
  if (!CENTS_INT_PATTERN.test(trimmed)) {
    throw new TypeError(`Invalid integer cents string: ${cents}`)
  }
  return BigInt(trimmed)
}

function addGrouping(integerDigits: string): string {
  return integerDigits.replace(/\B(?=(\d{3})+(?!\d))/g, ',')
}

export function formatCents(
  cents: number | string | bigint | null | undefined,
  options: FormatCentsOptions = {},
): string {
  const { symbol = '¥', showPlus = false, grouping = true, fallback = '—' } = options
  if (cents === null || cents === undefined || cents === '') {
    return fallback
  }

  const value = toBigIntCents(cents)
  const negative = value < 0n
  const abs = negative ? -value : value
  const yuan = abs / 100n
  const fen = (abs % 100n).toString().padStart(2, '0')
  const intText = grouping ? addGrouping(yuan.toString()) : yuan.toString()
  const sign = negative ? '-' : showPlus && value > 0n ? '+' : ''

  return `${sign}${symbol}${intText}.${fen}`
}

export function parseYuanToCentsBigInt(input: string): bigint {
  const trimmed = input.trim()
  const match = YUAN_INPUT_PATTERN.exec(trimmed)
  if (!match) {
    throw new TypeError(`Invalid yuan amount format: "${input}"`)
  }
  const negative = match[1] === '-'
  const yuanPart = BigInt(match[2]!)
  const fenPart = BigInt((match[3] ?? '').padEnd(2, '0'))
  const total = yuanPart * 100n + fenPart
  return negative && total !== 0n ? -total : total
}

export function parseYuanToCents(input: string): number {
  const cents = parseYuanToCentsBigInt(input)
  if (cents < BigInt(Number.MIN_SAFE_INTEGER) || cents > BigInt(Number.MAX_SAFE_INTEGER)) {
    throw new RangeError(`Amount out of safe integer range: "${input}"`)
  }
  return Number(cents)
}
