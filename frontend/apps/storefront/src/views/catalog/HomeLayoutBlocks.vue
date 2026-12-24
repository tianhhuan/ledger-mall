<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { Badge, MoneyText } from '@ledgermall/ui'
import {
  layoutTargetOf,
  layoutTargetWebPath,
  type MallLayoutItem,
  type MallLayoutView,
} from '@ledgermall/api'
import { getStorefrontApi } from '@/stores/auth'

/**
 * Renders a published home layout (Phase G3 protocol) with live business data:
 * product prices/stock, coupon availability and seckill status come from the
 * real-time storefront APIs. Items or whole components whose underlying data
 * is unavailable (unpublished article, off-shelf product, expired activity)
 * are skipped so a single failure never breaks the home page.
 */
const props = defineProps<{ layout: MallLayoutView }>()
const emit = defineEmits<{ search: [keyword: string] }>()

const api = getStorefrontApi()

interface NavEntry { label: string; path: string }
interface CarouselEntry { label: string; path: string; imageUrl: string }
interface ProductEntry { spuId: string; title: string; minPriceCents: number; stock: number; imageUrl?: string }
interface CouponEntry { templateId: string; name: string; thresholdCents: number; discountCents: number }
interface SeckillEntry { activityId: string; title: string; items: number; endAt: string }
interface BlockData {
  index: number
  type: string
  title: string
  nav?: NavEntry[]
  carousel?: CarouselEntry[]
  products?: ProductEntry[]
  coupons?: CouponEntry[]
  seckill?: SeckillEntry[]
  notice?: NavEntry[]
}

const blocks = ref<BlockData[]>([])
const keyword = ref('')

const images = computed(() => props.layout.images ?? {})

function targetPath(item: MallLayoutItem, labelFallback?: string): string | null {
  return layoutTargetWebPath(layoutTargetOf(item, labelFallback))
}

async function resolveBlock(index: number, type: string, title: string, items: MallLayoutItem[]): Promise<BlockData | null> {
  if (type === 'SEARCH') {
    return { index, type, title }
  }
  if (type === 'NAV') {
    const nav: NavEntry[] = []
    for (const item of items) {
      const path = targetPath(item, item.label)
      if (path) nav.push({ label: item.label, path })
    }
    return nav.length > 0 ? { index, type, title, nav } : null
  }
  if (type === 'CAROUSEL') {
    const carousel: CarouselEntry[] = []
    for (const item of items) {
      const path = targetPath(item, item.label)
      const url = item.assetId ? images.value[item.assetId] : undefined
      if (path && url) carousel.push({ label: item.label, path, imageUrl: url })
    }
    if (carousel.length === 0) return null
    return { index, type, title, carousel }
  }
  if (type === 'NOTICE') {
    const notice: NavEntry[] = []
    for (const item of items) {
      const path = targetPath(item, item.label)
      if (!path || !item.targetId) continue
      try {
        const article = await api.getArticle(item.targetId)
        notice.push({ label: article.title, path })
      } catch {
        // Unpublished or removed article -> skip this entry
      }
    }
    return notice.length > 0 ? { index, type, title, notice } : null
  }
  if (type === 'PRODUCT') {
    const products: ProductEntry[] = []
    for (const item of items) {
      if (!item.targetId) continue
      try {
        const detail = await api.getSpuDetail(item.targetId)
        const skus = detail.skus ?? []
        const stock = skus.reduce((sum, sku) => sum + (sku.availableQty ?? 0), 0)
        if (stock <= 0) continue
        products.push({
          spuId: detail.spu.id,
          title: detail.spu.title,
          minPriceCents: detail.spu.minPriceCents,
          stock,
          imageUrl: detail.spu.mainImageUrl ?? undefined,
        })
      } catch {
        // Off-shelf or removed product -> skip this entry
      }
    }
    return products.length > 0 ? { index, type, title, products } : null
  }
  if (type === 'COUPON') {
    const coupons: CouponEntry[] = []
    let templates: Awaited<ReturnType<typeof api.listCouponTemplates>>['items'] = []
    try {
      templates = (await api.listCouponTemplates({ page: 1, pageSize: 50 })).items
    } catch {
      templates = []
    }
    for (const item of items) {
      if (!item.targetId) continue
      const template = templates.find((t) => t.id === item.targetId)
      if (!template || template.status !== 'ACTIVE' || template.issuedQty >= template.totalQuota) continue
      coupons.push({
        templateId: template.id,
        name: template.name,
        thresholdCents: template.thresholdCents,
        discountCents: template.discountValue,
      })
    }
    return coupons.length > 0 ? { index, type, title, coupons } : null
  }
  if (type === 'SECKILL') {
    const seckill: SeckillEntry[] = []
    for (const item of items) {
      if (!item.targetId) continue
      try {
        const detail = await api.getStoreSeckillActivity(item.targetId)
        if (detail.items.length === 0) continue
        seckill.push({
          activityId: detail.activity.id,
          title: detail.activity.title,
          items: detail.items.length,
          endAt: detail.activity.endAt,
        })
      } catch {
        // Unknown or finished activity -> skip this entry
      }
    }
    return seckill.length > 0 ? { index, type, title, seckill } : null
  }
  return null
}

onMounted(async () => {
  const document = props.layout.document
  if (!document) return
  const resolved: BlockData[] = []
  const components = document.components ?? []
  await Promise.all(components.map(async (component, index) => {
    try {
      const block = await resolveBlock(index, component.type, component.title, component.items ?? [])
      if (block) resolved[index] = block
    } catch {
      // Single component failure never breaks the home page
    }
  }))
  blocks.value = resolved.filter(Boolean)
})

function submitSearch() {
  const kw = keyword.value.trim()
  emit('search', kw)
}
</script>

<template>
  <section data-testid="home-layout-blocks" class="space-y-5">
    <template v-for="block in blocks" :key="block.index">
      <!-- Carousel -->
      <div v-if="block.type === 'CAROUSEL'" class="grid gap-3 md:grid-cols-2" :data-testid="`layout-block-carousel`">
        <RouterLink
          v-for="(entry, i) in block.carousel"
          :key="i"
          :to="entry.path"
          class="group relative overflow-hidden rounded-2xl border border-border"
        >
          <img :src="entry.imageUrl" :alt="entry.label" class="h-40 w-full object-cover transition-transform duration-300 group-hover:scale-[1.02]" />
          <span class="absolute bottom-2 left-2 rounded-full bg-card/90 px-3 py-1 text-xs font-medium shadow-sm">{{ entry.label }}</span>
        </RouterLink>
      </div>

      <!-- King-kong navigation -->
      <nav v-else-if="block.type === 'NAV'" class="flex flex-wrap gap-2" :data-testid="`layout-block-nav`">
        <RouterLink
          v-for="(entry, i) in block.nav"
          :key="i"
          :to="entry.path"
          class="inline-flex items-center rounded-xl border border-border bg-card px-3.5 py-2 text-xs font-medium text-foreground shadow-sm transition-colors hover:border-primary/40 hover:text-primary"
        >
          {{ entry.label }}
        </RouterLink>
      </nav>

      <!-- Search entry -->
      <form
        v-else-if="block.type === 'SEARCH'"
        class="flex items-center gap-2"
        :data-testid="`layout-block-search`"
        @submit.prevent="submitSearch"
      >
        <input
          v-model="keyword"
          type="search"
          placeholder="搜索商品..."
          class="flex-1 rounded-xl border border-border bg-card px-3 py-2 text-sm"
          :data-testid="`layout-search-input`"
        />
        <button type="submit" class="rounded-xl bg-primary px-4 py-2 text-sm font-medium text-primary-foreground" :data-testid="`layout-search-btn`">
          搜索
        </button>
      </form>

      <!-- Notice board -->
      <div v-else-if="block.type === 'NOTICE'" class="rounded-2xl border border-border bg-card p-4" :data-testid="`layout-block-notice`">
        <h2 class="mb-2 text-sm font-semibold">{{ block.title }}</h2>
        <RouterLink v-for="(entry, i) in block.notice" :key="i" :to="entry.path" class="block border-b py-2 text-sm text-muted-foreground last:border-0 hover:text-primary">
          {{ entry.label }}
        </RouterLink>
      </div>

      <!-- Product shelf with real-time price & stock -->
      <div v-else-if="block.type === 'PRODUCT'" class="space-y-3" :data-testid="`layout-block-product`">
        <h2 class="text-sm font-semibold">{{ block.title }}</h2>
        <div class="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-4">
          <RouterLink
            v-for="entry in block.products"
            :key="entry.spuId"
            :to="`/products/${entry.spuId}`"
            class="block rounded-2xl border border-border bg-card p-3 transition-colors hover:border-primary/40"
          >
            <img v-if="entry.imageUrl" :src="entry.imageUrl" :alt="entry.title" class="mb-2 h-28 w-full rounded-lg object-cover" />
            <div class="line-clamp-2 text-xs font-medium">{{ entry.title }}</div>
            <div class="mt-1 flex items-center justify-between">
              <MoneyText :cents="entry.minPriceCents" class="text-sm font-semibold text-primary" />
              <span class="text-[10px] text-muted-foreground">库存 {{ entry.stock }}</span>
            </div>
          </RouterLink>
        </div>
      </div>

      <!-- Coupon zone -->
      <div v-else-if="block.type === 'COUPON'" class="space-y-3" :data-testid="`layout-block-coupon`">
        <h2 class="text-sm font-semibold">{{ block.title }}</h2>
        <div class="flex flex-wrap gap-3">
          <div
            v-for="entry in block.coupons"
            :key="entry.templateId"
            class="flex items-center gap-3 rounded-xl border border-primary/30 bg-primary/5 p-3"
          >
            <div>
              <div class="text-xs font-semibold">{{ entry.name }}</div>
              <div class="text-[11px] text-muted-foreground">满 {{ (entry.thresholdCents / 100).toFixed(0) }} 减 {{ (entry.discountCents / 100).toFixed(0) }}</div>
            </div>
            <RouterLink :to="'/coupons'" class="rounded-lg bg-primary px-3 py-1.5 text-xs font-medium text-primary-foreground">去领取</RouterLink>
          </div>
        </div>
      </div>

      <!-- Seckill zone -->
      <div v-else-if="block.type === 'SECKILL'" class="space-y-3" :data-testid="`layout-block-seckill`">
        <h2 class="text-sm font-semibold">{{ block.title }}</h2>
        <div class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          <RouterLink
            v-for="entry in block.seckill"
            :key="entry.activityId"
            :to="`/seckill/${entry.activityId}`"
            class="flex items-center justify-between rounded-xl border border-danger/30 bg-danger/5 p-3 hover:border-danger/50"
          >
            <div>
              <div class="text-xs font-semibold">{{ entry.title }}</div>
              <div class="text-[11px] text-muted-foreground">{{ entry.items }} 款商品限量抢</div>
            </div>
            <Badge variant="outline" class="border-danger/40 text-danger">去抢购</Badge>
          </RouterLink>
        </div>
      </div>
    </template>
  </section>
</template>
