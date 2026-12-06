export interface SkuMatrixItem {
  id: string
  skuName: string
  status: string
  availableQty: number
  salePriceCents: number
  marketPriceCents?: number
  spec: Record<string, unknown>
}

export interface SpecDimension {
  key: string
  values: string[]
}

export type ReachabilityMatrix = Record<string, Record<string, boolean>>

export function isSkuInStock(sku: SkuMatrixItem): boolean {
  return sku.status === 'ACTIVE' && sku.availableQty > 0
}

export function normalizeSpecMap(spec: Record<string, unknown> | undefined | null): Record<string, string> {
  if (!spec || typeof spec !== 'object') {
    return {}
  }
  const out: Record<string, string> = {}
  for (const [k, v] of Object.entries(spec)) {
    const key = k.trim()
    if (!key) continue
    out[key] = v === null || v === undefined ? '' : String(v)
  }
  return out
}

export function extractSpecDimensions(skus: readonly SkuMatrixItem[]): SpecDimension[] {
  const map = new Map<string, string[]>()
  for (const sku of skus) {
    const normalized = normalizeSpecMap(sku.spec)
    for (const [key, val] of Object.entries(normalized)) {
      if (!val) continue
      let list = map.get(key)
      if (!list) {
        list = []
        map.set(key, list)
      }
      if (!list.includes(val)) {
        list.push(val)
      }
    }
  }
  return Array.from(map.entries()).map(([key, values]) => ({ key, values }))
}

export function isSpecOptionReachable(
  skus: readonly SkuMatrixItem[],
  selected: Record<string, string>,
  targetKey: string,
  targetValue: string,
): boolean {
  const probe: Record<string, string> = {}
  for (const [k, v] of Object.entries(selected)) {
    if (k !== targetKey && v) {
      probe[k] = v
    }
  }
  probe[targetKey] = targetValue

  return skus.some((sku) => {
    if (!isSkuInStock(sku)) return false
    const specMap = normalizeSpecMap(sku.spec)
    for (const [k, v] of Object.entries(probe)) {
      if (specMap[k] !== v) {
        return false
      }
    }
    return true
  })
}

export function computeReachabilityMatrix(
  skus: readonly SkuMatrixItem[],
  selected: Record<string, string>,
  dimensions: readonly SpecDimension[] = extractSpecDimensions(skus),
): ReachabilityMatrix {
  const matrix: ReachabilityMatrix = {}
  for (const dim of dimensions) {
    const row: Record<string, boolean> = {}
    for (const val of dim.values) {
      row[val] = isSpecOptionReachable(skus, selected, dim.key, val)
    }
    matrix[dim.key] = row
  }
  return matrix
}

export function findExactReachableSku<T extends SkuMatrixItem>(
  skus: readonly T[],
  selected: Record<string, string>,
  dimensions: readonly SpecDimension[] = extractSpecDimensions(skus),
): T | null {
  if (dimensions.length === 0) {
    return skus.find(isSkuInStock) ?? null
  }
  for (const dim of dimensions) {
    if (!selected[dim.key]) {
      return null
    }
  }
  return (
    skus.find((sku) => {
      if (!isSkuInStock(sku)) return false
      const specMap = normalizeSpecMap(sku.spec)
      return dimensions.every((dim) => specMap[dim.key] === selected[dim.key])
    }) ?? null
  )
}

export function toggleSpecSelection(
  skus: readonly SkuMatrixItem[],
  currentSelected: Record<string, string>,
  key: string,
  value: string,
): Record<string, string> {
  if (currentSelected[key] === value) {
    const next = { ...currentSelected }
    delete next[key]
    return next
  }
  if (!isSpecOptionReachable(skus, currentSelected, key, value)) {
    return currentSelected
  }
  return {
    ...currentSelected,
    [key]: value,
  }
}

export function pickInitialSelection(
  skus: readonly SkuMatrixItem[],
  dimensions: readonly SpecDimension[] = extractSpecDimensions(skus),
): Record<string, string> {
  const firstAvailable = skus.find(isSkuInStock)
  if (!firstAvailable) {
    return {}
  }
  const specMap = normalizeSpecMap(firstAvailable.spec)
  const initial: Record<string, string> = {}
  for (const dim of dimensions) {
    if (specMap[dim.key]) {
      initial[dim.key] = specMap[dim.key]
    }
  }
  return initial
}
