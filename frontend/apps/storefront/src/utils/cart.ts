import type { CartItemView, DeploymentPath } from '@/api/storefrontClient'

export interface CartMerchantGroup {
  merchantId: string
  merchantLabel: string
  items: CartItemView[]
  selectedCount: number
  selectedSubtotalCents: number
}

export interface CartSummary {
  totalCount: number
  selectedCount: number
  selectedSubtotalCents: number
  distinctMerchantCount: number
}

export function formatMerchantLabel(
  merchantId: string,
  deploymentPath: DeploymentPath | 'unknown',
): string {
  if (deploymentPath === 'b2c' && merchantId === '1') {
    return '平台自营'
  }
  return `商户 #${merchantId}`
}

export function groupCartItemsByMerchant(
  items: readonly CartItemView[],
  deploymentPath: DeploymentPath | 'unknown' = 'b2b2c',
): CartMerchantGroup[] {
  const map = new Map<string, CartItemView[]>()
  for (const item of items) {
    const key = item.merchantId || '1'
    const list = map.get(key)
    if (list) {
      list.push(item)
    } else {
      map.set(key, [item])
    }
  }

  const groups: CartMerchantGroup[] = []
  for (const [merchantId, groupItems] of map.entries()) {
    let selectedCount = 0
    let selectedSubtotalCents = 0
    for (const item of groupItems) {
      if (item.selected && item.available) {
        selectedCount += item.quantity
        selectedSubtotalCents += item.unitPriceCents * item.quantity
      }
    }
    groups.push({
      merchantId,
      merchantLabel: formatMerchantLabel(merchantId, deploymentPath),
      items: groupItems,
      selectedCount,
      selectedSubtotalCents,
    })
  }
  return groups
}

export function summarizeCartItems(items: readonly CartItemView[]): CartSummary {
  let totalCount = 0
  let selectedCount = 0
  let selectedSubtotalCents = 0
  const selectedMerchants = new Set<string>()

  for (const item of items) {
    totalCount += item.quantity
    if (item.selected && item.available) {
      selectedCount += item.quantity
      selectedSubtotalCents += item.unitPriceCents * item.quantity
      selectedMerchants.add(item.merchantId)
    }
  }

  return {
    totalCount,
    selectedCount,
    selectedSubtotalCents,
    distinctMerchantCount: selectedMerchants.size,
  }
}
