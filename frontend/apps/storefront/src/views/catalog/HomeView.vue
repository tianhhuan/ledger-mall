<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { ArrowUpDown, Flame, Package, Search, Sparkles, Store, X } from '@lucide/vue'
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
  CategoryTreeNode,
  OpsSlotView,
  SearchFacetsView,
  SearchSuggestItemView,
  SeckillActivityDetailView,
  SpuSortOrder,
  SpuView,
} from '@/api/storefrontClient'
import { safeInternalPath, type MallLayoutView } from '@ledgermall/api'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import HomeLayoutBlocks from './HomeLayoutBlocks.vue'

const api = getStorefrontApi()
const auth = useMemberAuthStore()
const route = useRoute()
const router = useRouter()

const categoriesLoading = ref(true)
const categories = shallowRef<CategoryTreeNode[]>([])
const selectedL1Id = ref<string>('')
const selectedL2Id = ref<string>('')
const selectedL3Id = ref<string>('')

const keywordInput = ref('')
const activeKeyword = ref('')
const minPriceYuan = ref('')
const maxPriceYuan = ref('')
const selectedMerchantId = ref('')
const selectedGuaranteeId = ref('')
const sortOrder = ref<SpuSortOrder>('COMPREHENSIVE')
const page = ref(1)

const sortOptions = [
  { label: '综合排序', value: 'COMPREHENSIVE' },
  { label: '最新发布', value: 'NEWEST' },
  { label: '销量优先', value: 'SALES_DESC' },
  { label: '好评优先', value: 'RATING_DESC' },
  { label: '价格从低到高', value: 'PRICE_ASC' },
  { label: '价格从高到低', value: 'PRICE_DESC' },
]
const pageSize = 12
const total = ref(0)
const spus = shallowRef<SpuView[]>([])
const facets = shallowRef<SearchFacetsView>({ categories: [], merchants: [], guarantees: [] })
const suggestions = shallowRef<SearchSuggestItemView[]>([])
const showSuggestions = ref(false)
const searchHistory = ref<string[]>([])
const SEARCH_HISTORY_KEY = 'ledgermall_search_history'
const loading = ref(true)
const loadingMore = ref(false)
const errorMessage = ref('')
const categorySectionRef = ref<HTMLElement | null>(null)
const opsSlots = shallowRef<OpsSlotView[]>([])
const seckillActivities = shallowRef<SeckillActivityDetailView[]>([])
const homeLayout = shallowRef<MallLayoutView | null>(null)

const bannerSlots = computed(() => opsSlots.value.filter((s) => s.slotType === 'BANNER'))
const kingkongSlots = computed(() => opsSlots.value.filter((s) => s.slotType === 'KINGKONG'))
const featuredSlots = computed(() => opsSlots.value.filter((s) => s.slotType === 'FEATURED'))
const hotSearchSlots = computed(() => opsSlots.value.filter((s) => s.slotType === 'HOT_SEARCH'))

const activeL1 = computed(() =>
  categories.value.find((c) => c.id === selectedL1Id.value) ?? null,
)
const l2Options = computed(() => activeL1.value?.children ?? [])
const activeL2 = computed(() =>
  l2Options.value.find((c) => c.id === selectedL2Id.value) ?? null,
)
const l3Options = computed(() => activeL2.value?.children ?? [])

const activeCategoryId = computed(
  () => selectedL3Id.value || selectedL2Id.value || selectedL1Id.value || undefined,
)

function selectL1(id: string) {
  selectedL1Id.value = id
  selectedL2Id.value = ''
  selectedL3Id.value = ''
  page.value = 1
}

function selectL2(id: string) {
  selectedL2Id.value = id
  selectedL3Id.value = ''
  page.value = 1
}

function selectL3(id: string) {
  selectedL3Id.value = id
  page.value = 1
}

function loadSearchHistory() {
  try {
    const raw = window.localStorage.getItem(SEARCH_HISTORY_KEY)
    if (raw) {
      const parsed = JSON.parse(raw)
      if (Array.isArray(parsed)) {
        searchHistory.value = parsed.filter((x): x is string => typeof x === 'string').slice(0, 8)
      }
    }
  } catch {
    searchHistory.value = []
  }
}

function recordSearchHistory(kw: string) {
  const trimmed = kw.trim()
  if (!trimmed) return
  const next = [trimmed, ...searchHistory.value.filter((item) => item !== trimmed)].slice(0, 8)
  searchHistory.value = next
  try {
    window.localStorage.setItem(SEARCH_HISTORY_KEY, JSON.stringify(next))
  } catch {
    // ignore storage quota errors
  }
}

function clearSearchHistory() {
  searchHistory.value = []
  try {
    window.localStorage.removeItem(SEARCH_HISTORY_KEY)
  } catch {
    // ignore
  }
}

function applyKeywordQuick(kw: string) {
  keywordInput.value = kw
  activeKeyword.value = kw.trim()
  showSuggestions.value = false
  recordSearchHistory(activeKeyword.value)
  page.value = 1
  void fetchSpus()
}

function applySearch() {
  activeKeyword.value = keywordInput.value.trim()
  showSuggestions.value = false
  recordSearchHistory(activeKeyword.value)
  page.value = 1
  void fetchSpus()
}

function resetFilters() {
  selectedL1Id.value = ''
  selectedL2Id.value = ''
  selectedL3Id.value = ''
  selectedMerchantId.value = ''
  selectedGuaranteeId.value = ''
  minPriceYuan.value = ''
  maxPriceYuan.value = ''
  keywordInput.value = ''
  activeKeyword.value = ''
  showSuggestions.value = false
  sortOrder.value = 'COMPREHENSIVE'
  page.value = 1
  void fetchSpus()
}

function parseYuanToCents(raw: string): number | undefined {
  const trimmed = raw.trim()
  if (!trimmed) return undefined
  const num = Number(trimmed)
  if (!Number.isFinite(num) || num < 0) return undefined
  return Math.round(num * 100)
}

async function fetchCategories() {
  categoriesLoading.value = true
  try {
    categories.value = await api.listCategories()
  } catch {
    categories.value = []
  } finally {
    categoriesLoading.value = false
  }
}

function resetPageAndFetch() {
  if (page.value !== 1) {
    page.value = 1
    // watch(page) will trigger fetchSpus(false)
    return
  }
  void fetchSpus(false)
}

let spuRequestSeq = 0
let suggestRequestSeq = 0

async function fetchSpus(append = false) {
  const seq = ++spuRequestSeq
  if (append) {
    loadingMore.value = true
  } else {
    loading.value = true
  }
  errorMessage.value = ''
  try {
    const query = {
      page: page.value,
      pageSize,
      categoryId: activeCategoryId.value,
      merchantId: selectedMerchantId.value || undefined,
      keyword: activeKeyword.value || undefined,
      minPriceCents: parseYuanToCents(minPriceYuan.value),
      maxPriceCents: parseYuanToCents(maxPriceYuan.value),
      guaranteeId: selectedGuaranteeId.value || undefined,
      sort: sortOrder.value,
    }
    if (typeof api.searchSpus === 'function') {
      const res = await api.searchSpus(query)
      if (seq !== spuRequestSeq) return
      spus.value = append ? [...spus.value, ...(res?.items ?? [])] : (res?.items ?? [])
      total.value = res?.total ?? 0
      facets.value = res?.facets ?? { categories: [], merchants: [], guarantees: [] }
    } else {
      const res = await api.listSpus(query)
      if (seq !== spuRequestSeq) return
      spus.value = append ? [...spus.value, ...(res?.items ?? [])] : (res?.items ?? [])
      total.value = res?.total ?? 0
      facets.value = { categories: [], merchants: [], guarantees: [] }
    }
  } catch (error) {
    if (seq !== spuRequestSeq) return
    errorMessage.value = error instanceof Error ? error.message : '加载商品列表失败'
  } finally {
    if (seq === spuRequestSeq) {
      loading.value = false
      loadingMore.value = false
    }
  }
}

const hasMoreSpus = computed(() => spus.value.length < total.value)

function loadMoreSpus() {
  if (loadingMore.value || !hasMoreSpus.value) return
  loadingMore.value = true
  page.value += 1
  void fetchSpus(true)
}

let suggestTimer: ReturnType<typeof setTimeout> | null = null
watch(keywordInput, (val) => {
  if (suggestTimer) clearTimeout(suggestTimer)
  const kw = val.trim()
  if (!kw || typeof api.suggestSpus !== 'function') {
    suggestRequestSeq++
    suggestions.value = []
    showSuggestions.value = false
    return
  }
  const reqSeq = ++suggestRequestSeq
  suggestTimer = setTimeout(() => {
    void api
      .suggestSpus({ keyword: kw, limit: 6 })
      .then((res) => {
        if (reqSeq !== suggestRequestSeq) return
        suggestions.value = res.items
        showSuggestions.value = res.items.length > 0
      })
      .catch(() => {
        if (reqSeq !== suggestRequestSeq) return
        suggestions.value = []
        showSuggestions.value = false
      })
  }, 200)
})

onUnmounted(() => {
  if (suggestTimer) {
    clearTimeout(suggestTimer)
    suggestTimer = null
  }
  spuRequestSeq++
  suggestRequestSeq++
})

watch(activeCategoryId, () => {
  resetPageAndFetch()
})

watch(sortOrder, () => {
  resetPageAndFetch()
})

watch(page, (nextPage, prevPage) => {
  if (loadingMore.value) return
  if (nextPage !== prevPage) {
    void fetchSpus(false)
  }
})

watch(
  () => route.query.tab,
  (tab) => {
    if (tab === 'category' && categorySectionRef.value && typeof categorySectionRef.value.scrollIntoView === 'function') {
      categorySectionRef.value.scrollIntoView({ behavior: 'smooth', block: 'start' })
    }
  },
)

onMounted(() => {
  loadSearchHistory()
  void fetchCategories()
  void fetchSpus()
  if (typeof api.getHomeLayout === 'function') {
    void api
      .getHomeLayout()
      .then((layout) => {
        // Only a published layout takes over; version 0 keeps the ops/slots fallback.
        if (layout.version > 0 && layout.document) homeLayout.value = layout
      })
      .catch(() => {})
  }
  void api
    .listStoreOpsSlots()
    .then((res) => {
      opsSlots.value = res.items
    })
    .catch(() => {})
  void api
    .listStoreSeckillActivities()
    .then((res) => {
      seckillActivities.value = res.items
    })
    .catch(() => {})
  const queryCategoryId = typeof route.query.categoryId === 'string' ? route.query.categoryId : ''
  if (queryCategoryId) preselectCategory(queryCategoryId)
  const queryKeyword = typeof route.query.keyword === 'string' ? route.query.keyword : ''
  if (queryKeyword) {
    applyKeywordQuick(queryKeyword)
  }
})

function preselectCategory(categoryId: string) {
  const walk = (nodes: CategoryTreeNode[], trail: string[]): string[] | null => {
    for (const node of nodes) {
      const path = [...trail, node.id]
      if (node.id === categoryId) return path
      const found = walk(node.children ?? [], path)
      if (found) return found
    }
    return null
  }
  const path = walk(categories.value, [])
  if (!path) return
  selectedL1Id.value = path[0] ?? ''
  selectedL2Id.value = path[1] ?? ''
  selectedL3Id.value = path[2] ?? ''
  page.value = 1
}
</script>

<template>
  <div class="space-y-6">
    <nav class="flex gap-5 text-sm font-medium text-primary" aria-label="商城资讯">
      <RouterLink to="/articles?kind=NOTICE">商城公告</RouterLink>
      <RouterLink to="/articles?kind=ARTICLE">精选文章</RouterLink>
      <RouterLink to="/articles?kind=HELP">帮助中心</RouterLink>
    </nav>
    <!-- Published home layout (Phase G3/G4): rendered in document order -->
    <HomeLayoutBlocks
      v-if="homeLayout"
      :layout="homeLayout"
      @search="applyKeywordQuick"
    />
    <!-- Hero / Search Banner -->
    <section class="rounded-2xl border border-border bg-card p-5 shadow-panel sm:p-6">
      <div class="flex flex-col gap-4 lg:flex-row lg:items-center lg:justify-between">
        <div class="space-y-1">
          <div class="inline-flex items-center gap-1.5 rounded-full bg-accent px-2.5 py-0.5 text-[11px] font-medium text-accent-foreground">
            <Sparkles class="size-3" />
            <span>{{ auth.deploymentPath === 'b2b2c' ? '多商户品质严选' : '自营正品直供' }}</span>
          </div>
          <h1 class="text-xl font-semibold tracking-tight text-foreground sm:text-2xl">
            探索精选好物
          </h1>
          <p class="text-xs text-muted-foreground sm:text-sm">
            精准分账保障 · 多级类目筛选 · 实时库存透明可见
          </p>
        </div>

        <div class="flex w-full flex-wrap items-center gap-2 lg:w-auto">
          <form class="flex w-full max-w-md items-center gap-2 sm:w-80" @submit.prevent="applySearch">
            <div class="relative flex-1">
              <Search class="pointer-events-none absolute top-3 left-3 size-4 text-muted-foreground" />
              <Input
                v-model="keywordInput"
                type="search"
                placeholder="搜索商品名称或关键字..."
                class="pl-9"
                data-testid="catalog-search-input"
                @focus="showSuggestions = suggestions.length > 0"
              />
              <div
                v-if="showSuggestions && suggestions.length > 0"
                class="absolute top-full right-0 left-0 z-30 mt-1 overflow-hidden rounded-xl border border-border bg-card shadow-lg"
                data-testid="search-suggestions"
              >
                <button
                  v-for="item in suggestions"
                  :key="item.spuId"
                  type="button"
                  class="flex w-full items-center justify-between px-3 py-2 text-left text-xs hover:bg-muted"
                  @click="applyKeywordQuick(item.title)"
                >
                  <span class="truncate font-medium text-foreground">{{ item.title }}</span>
                  <MoneyText :cents="item.minPriceCents" class="ml-2 shrink-0 text-primary" />
                </button>
              </div>
            </div>
            <Button type="submit" data-testid="catalog-search-btn">搜索</Button>
            <Button
              v-if="activeCategoryId || activeKeyword || selectedMerchantId || selectedGuaranteeId || minPriceYuan || maxPriceYuan || sortOrder !== 'COMPREHENSIVE'"
              type="button"
              variant="ghost"
              size="icon"
              aria-label="重置筛选"
              @click="resetFilters"
            >
              <X class="size-4" />
            </Button>
          </form>

          <div class="flex items-center gap-1.5">
            <ArrowUpDown class="size-4 text-muted-foreground" />
            <Select
              v-model="sortOrder"
              :options="sortOptions"
              class="w-36"
              data-testid="catalog-sort-select"
            />
          </div>
        </div>
      </div>

      <!-- Hot Search Keywords & Local Search History -->
      <div
        v-if="hotSearchSlots.length > 0 || searchHistory.length > 0"
        class="mt-3 flex flex-wrap items-center gap-2 text-xs"
        data-testid="search-hot-and-history"
      >
        <template v-if="hotSearchSlots.length > 0">
          <span class="font-medium text-muted-foreground">热搜:</span>
          <button
            v-for="hot in hotSearchSlots"
            :key="hot.id"
            type="button"
            class="rounded-full bg-primary/10 px-2.5 py-0.5 text-primary transition-colors hover:bg-primary/20"
            @click="applyKeywordQuick(hot.title)"
          >
            {{ hot.title }}
          </button>
        </template>
        <template v-if="searchHistory.length > 0">
          <span class="ml-1 font-medium text-muted-foreground">历史:</span>
          <button
            v-for="hist in searchHistory"
            :key="hist"
            type="button"
            class="rounded-full bg-muted px-2.5 py-0.5 text-muted-foreground transition-colors hover:text-foreground"
            @click="applyKeywordQuick(hist)"
          >
            {{ hist }}
          </button>
          <button
            type="button"
            class="text-[11px] text-muted-foreground underline hover:text-foreground"
            @click="clearSearchHistory"
          >
            清空
          </button>
        </template>
      </div>

      <!-- Faceted Filters: Price Range / Guarantees / Merchants -->
      <div class="mt-3 flex flex-wrap items-center gap-3 border-t border-border/60 pt-3 text-xs">
        <div class="flex items-center gap-1.5">
          <span class="font-medium text-muted-foreground">价格区间(元)</span>
          <Input
            v-model="minPriceYuan"
            type="number"
            min="0"
            placeholder="最低"
            class="h-7 w-20 text-xs"
            @keyup.enter="applySearch"
          />
          <span class="text-muted-foreground">-</span>
          <Input
            v-model="maxPriceYuan"
            type="number"
            min="0"
            placeholder="最高"
            class="h-7 w-20 text-xs"
            @keyup.enter="applySearch"
          />
          <Button type="button" variant="outline" size="sm" class="h-7 px-2 text-xs" @click="applySearch">
            应用
          </Button>
        </div>

        <div v-if="(facets?.guarantees?.length ?? 0) > 0" class="flex flex-wrap items-center gap-1.5">
          <span class="font-medium text-muted-foreground">服务保障</span>
          <button
            v-for="g in facets.guarantees"
            :key="g.id"
            type="button"
            :class="cn(
              'rounded-full px-2.5 py-0.5 transition-colors',
              selectedGuaranteeId === g.id
                ? 'bg-primary text-primary-foreground'
                : 'bg-muted text-muted-foreground hover:text-foreground',
            )"
            @click="selectedGuaranteeId = selectedGuaranteeId === g.id ? '' : g.id; page = 1; void fetchSpus()"
          >
            {{ g.name }} ({{ g.count }})
          </button>
        </div>

        <div v-if="(facets?.merchants?.length ?? 0) > 1" class="flex flex-wrap items-center gap-1.5">
          <span class="font-medium text-muted-foreground">店铺</span>
          <button
            v-for="m in facets.merchants"
            :key="m.id"
            type="button"
            :class="cn(
              'rounded-full px-2.5 py-0.5 transition-colors',
              selectedMerchantId === m.id
                ? 'bg-primary text-primary-foreground'
                : 'bg-muted text-muted-foreground hover:text-foreground',
            )"
            @click="selectedMerchantId = selectedMerchantId === m.id ? '' : m.id; page = 1; void fetchSpus()"
          >
            {{ m.name }} ({{ m.count }})
          </button>
        </div>
      </div>

      <!-- 3-Level Category Filter Bar -->
      <div
        v-if="!categoriesLoading && categories.length > 0"
        ref="categorySectionRef"
        class="mt-5 space-y-2.5 border-t border-border pt-4"
        data-testid="home-category-section"
      >
        <div class="flex flex-wrap items-center gap-1.5">
          <span class="mr-1 text-xs font-medium text-muted-foreground">一级类目</span>
          <button
            type="button"
            :class="cn(
              'rounded-full px-3 py-1 text-xs font-medium transition-colors',
              !selectedL1Id
                ? 'bg-primary text-primary-foreground'
                : 'bg-muted text-muted-foreground hover:text-foreground',
            )"
            @click="selectL1('')"
          >
            全部商品
          </button>
          <button
            v-for="cat in categories"
            :key="cat.id"
            type="button"
            :data-testid="`cat-l1-${cat.id}`"
            :class="cn(
              'rounded-full px-3 py-1 text-xs font-medium transition-colors',
              selectedL1Id === cat.id
                ? 'bg-primary text-primary-foreground'
                : 'bg-muted text-muted-foreground hover:text-foreground',
            )"
            @click="selectL1(cat.id)"
          >
            {{ cat.name }}
          </button>
        </div>

        <div v-if="l2Options.length > 0" class="flex flex-wrap items-center gap-1.5">
          <span class="mr-1 text-xs font-medium text-muted-foreground">二级类目</span>
          <button
            type="button"
            :class="cn(
              'rounded-full px-2.5 py-0.5 text-xs transition-colors',
              !selectedL2Id
                ? 'bg-accent font-medium text-accent-foreground'
                : 'bg-secondary/70 text-muted-foreground hover:text-foreground',
            )"
            @click="selectL2('')"
          >
            全部
          </button>
          <button
            v-for="sub in l2Options"
            :key="sub.id"
            type="button"
            :class="cn(
              'rounded-full px-2.5 py-0.5 text-xs transition-colors',
              selectedL2Id === sub.id
                ? 'bg-accent font-medium text-accent-foreground'
                : 'bg-secondary/70 text-muted-foreground hover:text-foreground',
            )"
            @click="selectL2(sub.id)"
          >
            {{ sub.name }}
          </button>
        </div>

        <div v-if="l3Options.length > 0" class="flex flex-wrap items-center gap-1.5">
          <span class="mr-1 text-xs font-medium text-muted-foreground">三级类目</span>
          <button
            type="button"
            :class="cn(
              'rounded-full px-2.5 py-0.5 text-xs transition-colors',
              !selectedL3Id
                ? 'bg-accent font-medium text-accent-foreground'
                : 'bg-secondary/70 text-muted-foreground hover:text-foreground',
            )"
            @click="selectL3('')"
          >
            全部
          </button>
          <button
            v-for="leaf in l3Options"
            :key="leaf.id"
            type="button"
            :class="cn(
              'rounded-full px-2.5 py-0.5 text-xs transition-colors',
              selectedL3Id === leaf.id
                ? 'bg-accent font-medium text-accent-foreground'
                : 'bg-secondary/70 text-muted-foreground hover:text-foreground',
            )"
            @click="selectL3(leaf.id)"
          >
            {{ leaf.name }}
          </button>
        </div>
      </div>

      <!-- Hot Search Keywords & Local Search History -->
      <div
        v-if="hotSearchSlots.length > 0 || searchHistory.length > 0"
        class="mt-3 flex flex-wrap items-center gap-2 text-xs"
        data-testid="search-hot-and-history"
      >
        <template v-if="hotSearchSlots.length > 0">
          <span class="font-medium text-muted-foreground">热搜:</span>
          <button
            v-for="hot in hotSearchSlots"
            :key="hot.id"
            type="button"
            class="rounded-full bg-primary/10 px-2.5 py-0.5 text-primary transition-colors hover:bg-primary/20"
            @click="applyKeywordQuick(hot.title)"
          >
            {{ hot.title }}
          </button>
        </template>
        <template v-if="searchHistory.length > 0">
          <span class="ml-1 font-medium text-muted-foreground">历史:</span>
          <button
            v-for="hist in searchHistory"
            :key="hist"
            type="button"
            class="rounded-full bg-muted px-2.5 py-0.5 text-muted-foreground transition-colors hover:text-foreground"
            @click="applyKeywordQuick(hist)"
          >
            {{ hist }}
          </button>
          <button
            type="button"
            class="text-[11px] text-muted-foreground underline hover:text-foreground"
            @click="clearSearchHistory"
          >
            清空
          </button>
        </template>
      </div>

      <!-- Faceted Filters: Price Range / Guarantees / Merchants -->
      <div class="mt-3 flex flex-wrap items-center gap-3 border-t border-border/60 pt-3 text-xs">
        <div class="flex items-center gap-1.5">
          <span class="font-medium text-muted-foreground">价格区间(元)</span>
          <Input
            v-model="minPriceYuan"
            type="number"
            min="0"
            placeholder="最低"
            class="h-7 w-20 text-xs"
            @keyup.enter="applySearch"
          />
          <span class="text-muted-foreground">-</span>
          <Input
            v-model="maxPriceYuan"
            type="number"
            min="0"
            placeholder="最高"
            class="h-7 w-20 text-xs"
            @keyup.enter="applySearch"
          />
          <Button type="button" variant="outline" size="sm" class="h-7 px-2 text-xs" @click="applySearch">
            应用
          </Button>
        </div>

        <div v-if="(facets?.guarantees?.length ?? 0) > 0" class="flex flex-wrap items-center gap-1.5">
          <span class="font-medium text-muted-foreground">服务保障</span>
          <button
            v-for="g in facets.guarantees"
            :key="g.id"
            type="button"
            :class="cn(
              'rounded-full px-2.5 py-0.5 transition-colors',
              selectedGuaranteeId === g.id
                ? 'bg-primary text-primary-foreground'
                : 'bg-muted text-muted-foreground hover:text-foreground',
            )"
            @click="selectedGuaranteeId = selectedGuaranteeId === g.id ? '' : g.id; page = 1; void fetchSpus()"
          >
            {{ g.name }} ({{ g.count }})
          </button>
        </div>

        <div v-if="(facets?.merchants?.length ?? 0) > 1" class="flex flex-wrap items-center gap-1.5">
          <span class="font-medium text-muted-foreground">店铺</span>
          <button
            v-for="m in facets.merchants"
            :key="m.id"
            type="button"
            :class="cn(
              'rounded-full px-2.5 py-0.5 transition-colors',
              selectedMerchantId === m.id
                ? 'bg-primary text-primary-foreground'
                : 'bg-muted text-muted-foreground hover:text-foreground',
            )"
            @click="selectedMerchantId = selectedMerchantId === m.id ? '' : m.id; page = 1; void fetchSpus()"
          >
            {{ m.name }} ({{ m.count }})
          </button>
        </div>
      </div>
    </section>

    <!-- Structured Light Ops Slots (Banner / Kingkong / Featured) -->
    <section
      v-if="bannerSlots.length > 0 || kingkongSlots.length > 0 || featuredSlots.length > 0"
      class="space-y-4"
      data-testid="home-ops-slots"
    >
      <div v-if="bannerSlots.length > 0" class="grid gap-3 md:grid-cols-2">
        <RouterLink
          v-for="banner in bannerSlots"
          :key="banner.id"
          :to="banner.spuId ? `/products/${banner.spuId}` : (safeInternalPath(banner.linkUrl) ?? '/')"
          class="group flex items-center justify-between rounded-2xl border border-primary/20 bg-gradient-to-r from-primary/10 to-accent/20 p-4 transition-all hover:border-primary/50"
        >
          <div class="space-y-1">
            <Badge variant="default" class="text-[10px]">活动专题</Badge>
            <div class="text-base font-semibold text-foreground group-hover:text-primary">{{ banner.title }}</div>
            <div v-if="banner.subtitle" class="text-xs text-muted-foreground">{{ banner.subtitle }}</div>
          </div>
          <span class="text-xs font-medium text-primary">立即前往 →</span>
        </RouterLink>
      </div>

      <div v-if="kingkongSlots.length > 0" class="flex flex-wrap gap-2">
        <RouterLink
          v-for="item in kingkongSlots"
          :key="item.id"
          :to="item.spuId ? `/products/${item.spuId}` : (safeInternalPath(item.linkUrl) ?? '/')"
          class="inline-flex items-center gap-1.5 rounded-xl border border-border bg-card px-3.5 py-2 text-xs font-medium text-foreground shadow-sm hover:border-primary/40 hover:text-primary"
        >
          <Sparkles class="size-3.5 text-primary" />
          <span>{{ item.title }}</span>
        </RouterLink>
      </div>

      <div v-if="featuredSlots.length > 0" class="grid gap-3 sm:grid-cols-3">
        <RouterLink
          v-for="feat in featuredSlots"
          :key="feat.id"
          :to="feat.spuId ? `/products/${feat.spuId}` : (safeInternalPath(feat.linkUrl) ?? '/')"
          class="rounded-xl border border-border bg-card p-3.5 hover:border-primary/40"
        >
          <div class="text-xs font-semibold text-foreground">{{ feat.title }}</div>
          <div v-if="feat.subtitle" class="mt-0.5 text-[11px] text-muted-foreground">{{ feat.subtitle }}</div>
        </RouterLink>
      </div>
    </section>

    <!-- Seckill Flash Zone -->
    <section
      v-if="seckillActivities.length > 0"
      class="rounded-2xl border border-danger/30 bg-danger/5 p-4 shadow-panel"
      data-testid="home-seckill-zone"
    >
      <div class="mb-3 flex items-center justify-between">
        <div class="flex items-center gap-2">
          <Flame class="size-4 text-danger" />
          <h2 class="text-sm font-semibold text-foreground">限时秒杀专场</h2>
        </div>
        <RouterLink to="/seckill" class="text-xs font-medium text-danger hover:underline">查看全部秒杀 →</RouterLink>
      </div>
      <div class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
        <RouterLink
          v-for="act in seckillActivities.slice(0, 3)"
          :key="act.activity.id"
          :to="`/seckill/${act.activity.id}`"
          class="flex items-center justify-between rounded-xl border border-border bg-card p-3 transition-colors hover:border-danger/40"
        >
          <div>
            <div class="text-xs font-semibold text-foreground">{{ act.activity.title }}</div>
            <div class="text-[11px] text-muted-foreground">{{ act.items.length }} 款秒杀商品限量抢购</div>
          </div>
          <Badge variant="outline" class="border-danger/40 text-danger">去抢购</Badge>
        </RouterLink>
      </div>
    </section>

    <!-- Loading Skeleton -->
    <div v-if="loading" class="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
      <Card v-for="n in 8" :key="n" class="overflow-hidden rounded-2xl border border-border">
        <Skeleton class="h-44 w-full rounded-none" />
        <CardContent class="space-y-2.5 p-4">
          <Skeleton class="h-4 w-3/4" />
          <Skeleton class="h-3 w-1/2" />
          <Skeleton class="h-5 w-1/3" />
        </CardContent>
      </Card>
    </div>

    <!-- Error State -->
    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchSpus" />

    <!-- Empty State -->
    <EmptyState
      v-else-if="spus.length === 0"
      title="暂无符合条件的商品"
      description="请尝试切换类目筛选条件或清除搜索关键字。"
    >
      <template #action>
        <Button type="button" variant="outline" size="sm" @click="resetFilters">
          查看全部商品
        </Button>
      </template>
    </EmptyState>

    <!-- Product Grid -->
    <template v-else>
      <div class="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
        <RouterLink
          v-for="spu in spus"
          :key="spu.id"
          :to="`/products/${spu.id}`"
          :data-testid="`product-card-${spu.id}`"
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

              <div class="absolute top-2.5 left-2.5 flex items-center gap-1.5">
                <button
                  type="button"
                  :data-testid="`card-shop-link-${spu.id}`"
                  class="inline-flex items-center gap-1 rounded-full bg-card/90 px-2.5 py-0.5 text-[11px] font-medium text-foreground shadow-sm backdrop-blur-md transition-colors hover:bg-primary hover:text-primary-foreground"
                  @click.prevent="router.push(`/shops/${spu.merchantId}`)"
                >
                  <Store class="size-3" />
                  <span>{{ auth.deploymentPath === 'b2b2c' ? `商户 #${spu.merchantId}` : '平台自营' }}</span>
                </button>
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
                <div class="flex items-baseline gap-1">
                  <MoneyText :cents="spu.minPriceCents" class="text-base font-semibold text-foreground" />
                  <span v-if="spu.maxPriceCents > spu.minPriceCents" class="text-xs text-muted-foreground">
                    起
                  </span>
                </div>
                <Badge variant="outline" class="text-[10px]">
                  {{ spu.itemType === 'VIRTUAL' ? '虚拟商品' : '实物商品' }}
                </Badge>
              </div>
            </CardContent>
          </Card>
        </RouterLink>
      </div>

      <div class="mt-2 flex justify-center md:hidden">
        <Button
          v-if="hasMoreSpus"
          type="button"
          variant="outline"
          class="w-full"
          :disabled="loadingMore"
          data-testid="mobile-load-more-btn"
          @click="loadMoreSpus"
        >
          {{ loadingMore ? '加载中...' : `加载更多商品 (${spus.length}/${total})` }}
        </Button>
        <span v-else class="text-xs text-muted-foreground">已展示全部 {{ total }} 件商品</span>
      </div>

      <div class="hidden md:block">
        <Pagination
          v-model:page="page"
          :total="total"
          :page-size="pageSize"
        />
      </div>
    </template>
  </div>
</template>
