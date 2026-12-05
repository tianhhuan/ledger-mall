export function maskBankAccount(account: string | null | undefined, fallback = '—'): string {
  if (!account || typeof account !== 'string') {
    return fallback
  }
  const compact = account.replace(/\s+/g, '')
  if (!compact) {
    return fallback
  }
  if (compact.length <= 4) {
    return '*'.repeat(compact.length)
  }
  if (compact.length <= 8) {
    return `${compact.slice(0, 2)}${'*'.repeat(compact.length - 4)}${compact.slice(-2)}`
  }
  const head = compact.slice(0, 4)
  const tail = compact.slice(-4)
  const maskedMiddle = '*'.repeat(Math.max(4, compact.length - 8))
  return `${head} ${maskedMiddle} ${tail}`
}
