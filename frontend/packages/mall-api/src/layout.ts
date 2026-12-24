import type { components as B2b2cComponents } from './generated/b2b2c'

/**
 * Shared Phase G3/G4 home layout types, client-side validation and per-platform
 * target resolution. Both Storefront and the mini-app consume the same G3
 * protocol (schemaVersion 1 component whitelist) so the rendered order always
 * matches the published document.
 */
export type MallLayoutDocument = B2b2cComponents['schemas']['MallLayoutDocument']
export type MallLayoutComponent = MallLayoutDocument['components'][number]
export type MallLayoutItem = NonNullable<MallLayoutComponent['items']>[number]
export type MallLayoutView = B2b2cComponents['schemas']['MallLayoutView']
export type MallLayoutState = B2b2cComponents['schemas']['MallLayoutState']
export type MallLayoutHistoryEntry = MallLayoutState['history'][number]
export type MallLayoutTargetType = NonNullable<MallLayoutItem['target']>

export interface LayoutComponentMeta {
  type: MallLayoutComponent['type']
  label: string
  /** SEARCH renders a search entry without items; every other type needs 1-20 items. */
  search: boolean
  /** CAROUSEL items require a library image (assetId). */
  image: boolean
}

export const LAYOUT_COMPONENT_META: readonly LayoutComponentMeta[] = [
  { type: 'CAROUSEL', label: '轮播图', search: false, image: true },
  { type: 'NAV', label: '金刚导航', search: false, image: false },
  { type: 'SEARCH', label: '搜索框', search: true, image: false },
  { type: 'NOTICE', label: '公告栏', search: false, image: false },
  { type: 'PRODUCT', label: '商品推荐', search: false, image: false },
  { type: 'COUPON', label: '领券专区', search: false, image: false },
  { type: 'SECKILL', label: '秒杀专区', search: false, image: false },
]

export const LAYOUT_TARGET_LABELS: Record<MallLayoutTargetType, string> = {
  PRODUCT: '商品',
  ARTICLE: '文章/公告',
  CATEGORY: '商品分类',
  COUPON: '优惠券',
  SECKILL: '秒杀活动',
  SEARCH: '搜索页',
}

export function layoutComponentMeta(type: MallLayoutComponent['type']): LayoutComponentMeta {
  return LAYOUT_COMPONENT_META.find((meta) => meta.type === type) ?? LAYOUT_COMPONENT_META[0]
}

function isPositiveId(value: unknown): value is string {
  return typeof value === 'string' && /^[1-9][0-9]*$/.test(value)
}

function plainText(value: unknown): boolean {
  return (
    typeof value === 'string'
    && value.length > 0
    && value.length <= 120
    && !/[<>\u0000-\u001f\u007f]/.test(value)
    && !/\b(?:javascript|data|vbscript)\s*:/i.test(value)
  )
}

/**
 * Mirrors the server-side HomeLayoutService whitelist. Returns one human
 * readable message per violation so editors can block saves before round-trip.
 */
export function validateLayoutDocument(document: unknown): string[] {
  const errors: string[] = []
  if (!document || typeof document !== 'object') {
    return ['布局文档无效']
  }
  const doc = document as MallLayoutDocument
  if (doc.schemaVersion !== 1) {
    errors.push('仅支持 schemaVersion 1 的布局协议')
    return errors
  }
  const components = doc.components
  if (!Array.isArray(components) || components.length < 1 || components.length > 30) {
    errors.push('组件数量需在 1 到 30 之间')
    return errors
  }
  const assetIds = new Set<string>()
  for (let c = 0; c < components.length; c++) {
    const component = components[c] as MallLayoutComponent
    const meta = LAYOUT_COMPONENT_META.find((m) => m.type === component?.type)
    const where = `组件 ${c + 1}`
    if (!meta) {
      errors.push(`${where}：未知组件类型`)
      continue
    }
    if (!plainText(component.title)) {
      errors.push(`${where}：标题需为 1-120 字的纯文本`)
    }
    const items = component.items
    if (!Array.isArray(items) || items.length > 20 || (meta.search !== (items.length === 0))) {
      errors.push(`${where}：${meta.search ? '搜索组件不能包含跳转项' : '至少需要 1 项且不超过 20 项'}`)
      continue
    }
    for (let i = 0; i < items.length; i++) {
      const item = items[i] as MallLayoutItem
      const at = `${where} 第 ${i + 1} 项`
      if (!plainText(item.label)) {
        errors.push(`${at}：名称需为 1-120 字的纯文本`)
      }
      const target = item.target
      if (!target || !(target in LAYOUT_TARGET_LABELS)) {
        errors.push(`${at}：非法跳转目标`)
        continue
      }
      const noticeOnly = component.type === 'NOTICE'
      if (noticeOnly && target !== 'ARTICLE') {
        errors.push(`${at}：公告组件仅可跳转文章`)
      }
      if (target === 'SEARCH') {
        if (item.targetId != null) errors.push(`${at}：搜索跳转不能携带目标 ID`)
      } else if (!isPositiveId(item.targetId)) {
        errors.push(`${at}：跳转目标 ID 必须为正整数`)
      }
      if (item.assetId != null) {
        if (!isPositiveId(item.assetId)) {
          errors.push(`${at}：图片 ID 必须为正整数`)
        } else {
          assetIds.add(item.assetId)
        }
      } else if (meta.image) {
        errors.push(`${at}：轮播图必须选择素材库图片`)
      }
    }
  }
  if (assetIds.size > 60) {
    errors.push('单个首页最多引用 60 张素材库图片')
  }
  return errors
}

/** Canonical, platform-neutral description of one layout jump target. */
export interface LayoutTarget {
  kind: MallLayoutTargetType
  id?: string
  keyword?: string
}

/** Adapter that lets the shared visual editor drive the platform or a merchant shop. */
export interface LayoutEditorApi {
  getLayoutState(): Promise<MallLayoutState>
  saveLayoutDraft(body: { version: number; document: MallLayoutDocument }): Promise<MallLayoutView>
  issueLayoutTicket(version: number): Promise<{ ticket: string; expiresAt: string }>
  publishLayout(body: {
    version: number
    liveVersion: number
    restoreVersion?: number
  }): Promise<MallLayoutView>
  listMedia(query: { keyword?: string; category?: string; page: number }): Promise<{
    items: { id: string; fileName: string; url: string }[]
    hasMore: boolean
  }>
}

export function layoutTargetOf(item: MallLayoutItem, fallbackKeyword?: string): LayoutTarget {
  const target = item.target ?? 'SEARCH'
  if (target === 'SEARCH') {
    return { kind: 'SEARCH', keyword: fallbackKeyword ?? item.label }
  }
  return { kind: target, id: item.targetId ?? undefined }
}

/** Web (vue-router) location for a layout target. Returns null when unusable. */
export function layoutTargetWebPath(target: LayoutTarget): string | null {
  switch (target.kind) {
    case 'PRODUCT':
      return target.id ? `/products/${target.id}` : null
    case 'ARTICLE':
      return target.id ? `/articles/${target.id}?kind=ARTICLE` : null
    case 'CATEGORY':
      return target.id ? `/?categoryId=${target.id}` : null
    case 'COUPON':
      return '/coupons'
    case 'SECKILL':
      return target.id ? `/seckill/${target.id}` : '/seckill'
    case 'SEARCH':
      return target.keyword ? `/?keyword=${encodeURIComponent(target.keyword)}` : '/'
  }
}

/** uni-app page URL for a layout target. Returns null when unusable. */
export function layoutTargetMiniappUrl(target: LayoutTarget): string | null {
  switch (target.kind) {
    case 'PRODUCT':
      return target.id ? `/pages/product/detail?id=${target.id}` : null
    case 'ARTICLE':
      return target.id ? `/pages/articles/index?id=${target.id}&kind=ARTICLE` : null
    case 'CATEGORY':
      return target.id ? `/pages/discover/index?categoryId=${target.id}` : '/pages/discover/index'
    case 'COUPON':
      return '/pages/member/coupons'
    case 'SECKILL':
      return '/pages/seckill/index'
    case 'SEARCH':
      return target.keyword
        ? `/pages/discover/index?keyword=${encodeURIComponent(target.keyword)}`
        : '/pages/discover/index'
  }
}
