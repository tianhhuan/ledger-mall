<script setup lang="ts">
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { ArrowLeft, ArrowUpDown, Package, Search, Sparkles, Store, X } from '@lucide/vue'
import {
  Badge,
  Button,
  Card,
  CardContent,
  EmptyState,
  ErrorState,
  Input,
  MoneyText,
  Pagination,
  Select,
  Skeleton,
  cn,
} from '@ledgermall/ui'
import type {
  B2b2cShopCategoryTreeNode,
  SpuSortOrder,
  SpuView,
  StoreShopView,
} from '@/api/storefrontClient'
import { safeCssBgImage, type MallLayoutView } from '@ledgermall/api'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import ShopLayoutBlocks from './ShopLayoutBlocks.vue'

const route = useRoute()
const router = useRouter()
const api = getStorefrontApi()
const auth = useMemberAuthStore()

const merchantId = computed(() => String(route.params.merchantId ?? ''))

const shopLoading = ref(true)
const shopError = ref('')
const shop = shallowRef<StoreShopView | null>(null)

const spusLoading = ref(true)
const spusError = ref('')
const spus = shallowRef<SpuView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 12
const keywordInput = ref('')
const activeKeyword = ref('')
const sortOrder = ref<'NEWEST' | 'PRICE_ASC' | 'PRICE_DESC' | 'SALES_DESC'>('NEWEST')

const shopCategories = shallowRef<B2b2cShopCategoryTreeNode[]>([])
const shopLayout = shallowRef<MallLayoutView | null>(null)
const selectedShopCatL1Id = ref('')
const selectedShopCatL2Id = ref('')
const activeShopCategoryId = computed(() => selectedShopCatL2Id.value || selectedShopCatL1Id.value)
const shopCatL2Options = computed(() => {
  if (!selectedShopCatL1Id.value) return []
  return shopCategories.value.find((c) => c.id === selectedShopCatL1Id.value)?.children ?? []
})

const sortOptions = [
  { label: '最新发布', value: 'NEWEST' },
  { label: '价格从低到高', value: 'PRICE_ASC' },
  { label: '价格从高到低', value: 'PRICE_DESC' },
  { label: '销量优先', value: 'SALES_DESC' },
]

async function loadShop() {
  if (!merchantId.value) return
  shopLoading.value = true
  shopError.value = ''
  try {
    shop.value = await api.getShop(merchantId.value)
  } catch (error) {
    shopError.value = error instanceof Error ? error.message : '加载店铺信息失败'
  } finally {
    shopLoading.value = false
  }
}

async function loadShopCategories() {
  if (!merchantId.value || auth.deploymentPath !== 'b2b2c') {
    shopCategories.value = []
    return
  }
  try {
    const res = await api.listB2b2cShopCategories(merchantId.value)
    shopCategories.value = res.items ?? []
  } catch {
    shopCategories.value = []
  }
}

async function loadSpus() {
  if (!merchantId.value) return
  spusLoading.value = true
  spusError.value = ''
  try {
    const res =
      auth.deploymentPath === 'b2b2c'
        ? await api.listB2b2cShopSpus(merchantId.value, {
            merchantCategoryId: activeShopCategoryId.value || undefined,
            page: page.value,
            pageSize,
            keyword: activeKeyword.value || undefined,
            sort: sortOrder.value,
          })
        : await api.listShopSpus(merchantId.value, {
            page: page.value,
            pageSize,
            keyword: activeKeyword.value || undefined,
            sort: sortOrder.value,
          })
    spus.value = res.items
    total.value = res.total
  } catch (error) {
    spusError.value = error instanceof Error ? error.message : '加载店铺商品失败'
  } finally {
    spusLoading.value = false
  }
}

function selectShopCatL1(id: string) {
  selectedShopCatL1Id.value = id
  selectedShopCatL2Id.value = ''
  page.value = 1
  void loadSpus()
}

function selectShopCatL2(id: string) {
  selectedShopCatL2Id.value = id
  page.value = 1
  void loadSpus()
}

function applySearch() {
  activeKeyword.value = keywordInput.value.trim()
  page.value = 1
  void loadSpus()
}

function resetSearch() {
  keywordInput.value = ''
  activeKeyword.value = ''
  selectedShopCatL1Id.value = ''
  selectedShopCatL2Id.value = ''
  sortOrder.value = 'NEWEST'
  page.value = 1
  void loadSpus()
}

watch(merchantId, () => {
  page.value = 1
  selectedShopCatL1Id.value = ''
  selectedShopCatL2Id.value = ''
  void loadShop()
  void loadShopCategories()
  void loadSpus()
})

watch([page, sortOrder], () => {
  void loadSpus()
})

onMounted(() => {
  void loadShop()
  void loadShopCategories()
  void loadSpus()
  // Published shop layout (Phase G5) replaces the plain ops header; version 0 keeps the original
  void api
    .getShopHomeLayout(merchantId.value)
    .then((layout) => {
      if (layout.version > 0 && layout.document) shopLayout.value = layout
    })
    .catch(() => {})
})
</script>

<template>
  <div class="space-y-6">
    <div>
      <Button type="button" variant="ghost" size="sm" @click="router.push('/')">
        <ArrowLeft class="size-4" />
        返回商城首页
      </Button>
    </div>

    <Skeleton v-if="shopLoading" class="h-36 w-full rounded-2xl" />
    <ErrorState v-else-if="shopError" :message="shopError" @retry="loadShop" />

    <!-- Published shop layout (Phase G5): rendered in document order -->
    <ShopLayoutBlocks
      v-else-if="shop && shopLayout"
      :layout="shopLayout"
      :merchant-id="merchantId"
      @category="selectShopCatL1"
      @search="(kw: string) => { keywordInput = kw; applySearch() }"
    />

    <section
      v-else-if="shop"
      data-testid="shop-header-card"
      class="overflow-hidden rounded-2xl border border-border bg-card shadow-panel"
    >
      <div
        v-if="safeCssBgImage(shop.bannerUrl)"
        class="h-32 w-full bg-muted bg-cover bg-center"
        :style="{ backgroundImage: safeCssBgImage(shop.bannerUrl) }"
      />
      <div class="flex flex-col gap-4 p-5 sm:flex-row sm:items-center sm:justify-between sm:p-6">
        <div class="flex items-center gap-4">
          <div class="grid size-16 shrink-0 place-items-center overflow-hidden rounded-2xl border border-border bg-muted">
            <img
              v-if="shop.logoUrl"
              :src="shop.logoUrl"
              :alt="shop.merchantName"
              class="h-full w-full object-cover"
            >
            <Store v-else class="size-7 text-primary" />
          </div>
          <div class="space-y-1">
            <div class="flex flex-wrap items-center gap-2">
              <h1 class="text-xl font-semibold text-foreground" data-testid="shop-merchant-name">
                {{ shop.merchantName }}
              </h1>
              <Badge :variant="shop.merchantType === 'SELF_OPERATED' ? 'default' : 'info'">
                {{ shop.merchantType === 'SELF_OPERATED' ? '平台自营' : '入驻商户' }}
              </Badge>
            </div>
            <p class="text-xs text-muted-foreground">
              {{ shop.shopDescription || '严选品质保障 · 资金全程托管 · 支持标准售后保障' }}
            </p>
          </div>
        </div>

        <div class="flex flex-wrap items-center gap-6 text-xs text-muted-foreground tabular-nums">
          <div>
            <p>在售商品</p>
            <p class="mt-0.5 text-lg font-semibold text-foreground" data-testid="shop-onsale-count">
              {{ shop.onSaleSpuCount }}
            </p>
          </div>
          <div>
            <p>累计销量</p>
            <p class="mt-0.5 text-lg font-semibold text-foreground" data-testid="shop-total-sold">
              {{ shop.totalSoldQty }}
            </p>
          </div>
        </div>
      </div>
    </section>

    <!-- Shop 2-Level Custom Category Bar (B2B2C exclusive) -->
    <div
      v-if="auth.deploymentPath === 'b2b2c' && shopCategories.length > 0"
      data-testid="shop-category-filter"
      class="space-y-2 rounded-2xl border border-border bg-card p-4"
    >
      <div class="flex flex-wrap items-center gap-1.5">
        <span class="mr-1 text-xs font-medium text-muted-foreground">店铺分类</span>
        <button
          type="button"
          :class="cn(
            'rounded-full px-3 py-1 text-xs font-medium transition-colors',
            !selectedShopCatL1Id
              ? 'bg-primary text-primary-foreground'
              : 'bg-muted text-muted-foreground hover:text-foreground',
          )"
          @click="selectShopCatL1('')"
        >
          全部商品
        </button>
        <button
          v-for="cat in shopCategories"
          :key="cat.id"
          type="button"
          :data-testid="`shop-cat-l1-${cat.id}`"
          :class="cn(
            'rounded-full px-3 py-1 text-xs font-medium transition-colors',
            selectedShopCatL1Id === cat.id
              ? 'bg-primary text-primary-foreground'
              : 'bg-muted text-muted-foreground hover:text-foreground',
          )"
          @click="selectShopCatL1(cat.id)"
        >
          {{ cat.name }}
        </button>
      </div>
      <div v-if="shopCatL2Options.length > 0" class="flex flex-wrap items-center gap-1.5">
        <span class="mr-1 text-xs font-medium text-muted-foreground">二级分类</span>
        <button
          type="button"
          :class="cn(
            'rounded-full px-2.5 py-0.5 text-xs transition-colors',
            !selectedShopCatL2Id
              ? 'bg-accent font-medium text-accent-foreground'
              : 'bg-secondary/70 text-muted-foreground hover:text-foreground',
          )"
          @click="selectShopCatL2('')"
        >
          全部
        </button>
        <button
          v-for="sub in shopCatL2Options"
          :key="sub.id"
          type="button"
          :data-testid="`shop-cat-l2-${sub.id}`"
          :class="cn(
            'rounded-full px-2.5 py-0.5 text-xs transition-colors',
            selectedShopCatL2Id === sub.id
              ? 'bg-accent font-medium text-accent-foreground'
              : 'bg-secondary/70 text-muted-foreground hover:text-foreground',
          )"
          @click="selectShopCatL2(sub.id)"
        >
          {{ sub.name }}
        </button>
      </div>
    </div>

    <!-- Search & Sort Bar -->
    <div class="flex flex-col gap-3 rounded-2xl border border-border bg-card p-4 sm:flex-row sm:items-center sm:justify-between">
      <form class="flex w-full max-w-md items-center gap-2" @submit.prevent="applySearch">
        <div class="relative flex-1">
          <Search class="pointer-events-none absolute top-3 left-3 size-4 text-muted-foreground" />
          <Input
            v-model="keywordInput"
            type="search"
            placeholder="在店内搜索商品..."
            class="pl-9"
            data-testid="shop-search-input"
          />
        </div>
        <Button type="submit" data-testid="shop-search-btn">搜索</Button>
        <Button
          v-if="activeKeyword || activeShopCategoryId || sortOrder !== 'NEWEST'"
          type="button"
          variant="ghost"
          size="icon"
          aria-label="重置筛选"
          @click="resetSearch"
        >
          <X class="size-4" />
        </Button>
      </form>

      <div class="flex items-center gap-2">
        <ArrowUpDown class="size-4 text-muted-foreground" />
        <Select
          v-model="sortOrder"
          :options="sortOptions"
          class="w-40"
          data-testid="shop-sort-select"
        />
      </div>
    </div>

    <div v-if="spusLoading" class="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
      <Card v-for="n in 8" :key="n" class="overflow-hidden rounded-2xl border border-border">
        <Skeleton class="h-44 w-full rounded-none" />
        <CardContent class="space-y-2.5 p-4">
          <Skeleton class="h-4 w-3/4" />
          <Skeleton class="h-4 w-1/2" />
        </CardContent>
      </Card>
    </div>

    <ErrorState v-else-if="spusError" :message="spusError" @retry="loadSpus" />

    <EmptyState
      v-else-if="spus.length === 0"
      title="店铺暂无上架商品"
      description="当前筛选条件下暂无在售商品。"
    >
      <template #action>
        <Button type="button" variant="outline" size="sm" @click="resetSearch">
          查看店铺全部商品
        </Button>
      </template>
    </EmptyState>

    <template v-else>
      <div class="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
        <RouterLink
          v-for="spu in spus"
          :key="spu.id"
          :to="`/products/${spu.id}`"
          :data-testid="`shop-product-card-${spu.id}`"
          class="group block no-underline"
        >
          <Card class="h-full overflow-hidden rounded-2xl border border-border transition-all duration-200 hover:-translate-y-0.5 hover:border-primary/40 hover:shadow-panel">
            <div class="relative aspect-[4/3] w-full overflow-hidden bg-muted/60">
              <img
                v-if="spu.mainImageUrl"
                :src="spu.mainImageUrl"
                :alt="spu.title"
                class="h-full w-full object-cover transition-transform duration-300 group-hover:scale-[1.03]"
              >
              <div v-else class="flex h-full w-full items-center justify-center bg-gradient-to-br from-muted to-secondary/60 text-muted-foreground">
                <Package class="size-10 opacity-45" />
              </div>
              <div class="absolute top-2.5 left-2.5">
                <Badge variant="outline" class="bg-card/90 backdrop-blur-md">
                  <Sparkles class="size-3 text-primary" />
                  <span>店铺精选</span>
                </Badge>
              </div>
            </div>
            <CardContent class="flex flex-col gap-2 p-4">
              <h2 class="line-clamp-2 text-sm font-semibold text-foreground group-hover:text-primary">
                {{ spu.title }}
              </h2>
              <p v-if="spu.subtitle" class="line-clamp-1 text-xs text-muted-foreground">
                {{ spu.subtitle }}
              </p>
              <div v-if="(spu.guarantees ?? []).length > 0" class="flex flex-wrap gap-1">
                <Badge
                  v-for="g in (spu.guarantees ?? []).slice(0, 3)"
                  :key="g.id"
                  variant="info"
                  class="px-1.5 py-0 text-[10px]"
                >
                  {{ g.name }}
                </Badge>
              </div>
              <div class="mt-auto flex items-baseline justify-between pt-2">
                <MoneyText :cents="spu.minPriceCents" class="text-base font-semibold text-foreground" />
                <Badge variant="outline" class="text-[10px]">
                  {{ spu.itemType === 'VIRTUAL' ? '虚拟商品' : '实物商品' }}
                </Badge>
              </div>
            </CardContent>
          </Card>
        </RouterLink>
      </div>
      <Pagination v-model:page="page" :total="total" :page-size="pageSize" />
    </template>
  </div>
</template>
