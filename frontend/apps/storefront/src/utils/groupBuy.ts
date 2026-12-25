export async function copyTextToClipboard(text: string): Promise<boolean> {
  try {
    if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
      return true
    }
  } catch {
    // fall through to legacy fallback
  }
  try {
    if (typeof document !== 'undefined') {
      const input = document.createElement('textarea')
      input.value = text
      input.setAttribute('readonly', '')
      input.style.position = 'fixed'
      input.style.opacity = '0'
      document.body.appendChild(input)
      input.select()
      const ok = document.execCommand('copy')
      document.body.removeChild(input)
      return ok
    }
  } catch {
    // ignore
  }
  return false
}

export function groupBuyShareLink(origin: string, groupNo: string): string {
  return `${origin}/group-buys/groups/${encodeURIComponent(groupNo)}`
}

export function groupBuyStatusLabel(status: string | null | undefined): string {
  switch (status) {
    case 'PENDING': return '待成团'
    case 'SUCCESS': return '已成团'
    case 'FAILED': return '拼团失败'
    default: return status || '—'
  }
}

export function groupBuyParticipantStatusLabel(status: string | null | undefined): string {
  switch (status) {
    case 'RESERVED': return '待支付占位'
    case 'PAID': return '已支付待成团'
    case 'SUCCESS': return '已成团待发货'
    case 'RELEASED': return '未支付已取消/释放'
    case 'REFUNDING': return '退款处理中'
    case 'REFUNDED': return '已退款'
    case 'REFUND_FAILED': return '退款失败待重试'
    default: return status || '—'
  }
}
