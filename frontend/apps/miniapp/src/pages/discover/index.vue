<template>
  <view class="page">
    <view class="panel">
      <view class="row">
        <input class="query" v-model="draft" :maxlength="100" placeholder="输入商品关键词" confirm-type="search"
          @confirm="search()" />
        <button size="mini" class="primary" @tap="search()">搜索</button>
      </view>
      <view v-for="item in suggestions" :key="item.spuId" class="suggestion" @tap="search(item.title)">
        {{ item.title }} · ¥{{ formatCents(item.minPriceCents) }}
      </view>
      <view v-if="suggestError" class="hint" @tap="input(draft)">建议加载失败，点击重试</view>
      <view v-if="hot.length" class="row">
        <text>热搜</text>
        <text v-for="word in hot" :key="word" class="chip" @tap="search(word)">{{ word }}</text>
      </view>
      <view v-if="words.length" class="row">
        <text>最近</text>
        <view v-for="word in words" :key="word" class="chip">
          <text @tap="search(word)">{{ word }}</text><text class="delete" @tap="remove(word)">×</text>
        </view>
        <text class="clear" @tap="remove()">清空</text>
      </view>
      <view v-if="historyError" class="hint" @tap="refresh">历史记录读写失败，点击重载</view>
    </view>
    <view class="panel">
      <view v-if="metaError" class="hint" @tap="loadMeta">分类或热搜加载失败，点击重试</view>
      <picker :range="categories" range-key="label" :value="categoryIndex" @change="selectCategory(Number($event.detail.value))">
        <view class="category">分类 · {{ categories[categoryIndex].label }} ▾</view>
      </picker>
      <view class="row">
        <text v-for="sort in sorts" :key="sort.value" class="sort" :class="{ active: query.sort === sort.value }"
          @tap="apply({ sort: sort.value })">{{ sort.label }}</text>
      </view>
      <view class="row">
        <input class="amount" type="digit" placeholder="最低价 ¥" v-model="low" />
        <text>—</text>
        <input class="amount" type="digit" placeholder="最高价 ¥" v-model="high" />
        <button size="mini" @tap="filterPrice">筛选</button>
        <text class="clear" @tap="reset">重置</text>
      </view>
    </view>
    <view class="summary">{{ query.keyword || '全部商品' }} · {{ total }} 件</view>
    <view class="grid">
      <view v-for="product in products" :key="product.id" class="card" @tap="open(product.id)">
        <image v-if="product.mainImageUrl" :src="product.mainImageUrl" mode="aspectFill" lazy-load />
        <view class="title">{{ product.title }}</view>
        <text class="price">¥{{ formatCents(product.minPriceCents ?? 0) }}</text>
      </view>
    </view>
    <view v-if="loading" class="hint">加载中…</view>
    <button v-else-if="failed" @tap="more">加载失败，点击重试</button>
    <view v-else-if="!products.length" class="hint">没有找到商品，试试其他关键词或重置筛选</view>
    <button v-else-if="hasMore" @tap="more">加载更多</button>
    <view v-else class="hint">已全部加载</view>
  </view>
</template>

<script setup lang="ts">
import { onLoad, onReachBottom, onShow, onUnload } from '@dcloudio/uni-app'
import { computed, ref, watch } from 'vue'
import { formatCents } from '@ledgermall/api'
import { miniappApi as api, type B2b2cComponents, type SearchQuery } from '../../api/uniClient'
import { useHistory } from './history'

type Schema = B2b2cComponents['schemas']
const sorts = [
  { value: 'COMPREHENSIVE', label: '综合' }, { value: 'NEWEST', label: '新品' },
  { value: 'SALES_DESC', label: '销量' }, { value: 'RATING_DESC', label: '评分' },
  { value: 'PRICE_ASC', label: '价格↑' }, { value: 'PRICE_DESC', label: '价格↓' },
] as const
const { words, error: historyError, refresh, remember, remove } = useHistory()
const hot = ref<string[]>([])
const categories = ref([{ id: '', label: '全部分类' }])
const metaError = ref(false)
let metaLoading = false
async function loadMeta() {
  if (metaLoading) return
  metaLoading = true
  metaError.value = false
  await Promise.all([
    api.categories().then(({ items }) => {
      const next = [{ id: '', label: '全部分类' }]
      function visit(nodes: Schema['MallCategoryTreeNode'][], prefix: string) {
        for (const node of nodes) {
          const label = prefix + node.name
          next.push({ id: node.id, label })
          visit(node.children, label + ' / ')
        }
      }
      visit(items, '')
      categories.value = next
    }).catch(() => { metaError.value = true }),
    api.listOpsSlots('HOT_SEARCH').then(({ items }) => {
      hot.value = [...new Set(items.map(item => item.title.trim()).filter(Boolean))]
    }).catch(() => { metaError.value = true }),
  ])
  metaLoading = false
}

const query = ref<SearchQuery>({ sort: 'COMPREHENSIVE' })
const categoryIndex = computed(() => Math.max(0, categories.value.findIndex(c => c.id === query.value.categoryId)))
const products = ref<Schema['MallSpuView'][]>([])
const total = ref(0)
const loading = ref(false)
const failed = ref(false)
const hasMore = ref(true)
let generation = 0
let page = 0
async function more() {
  if (loading.value || !hasMore.value) return
  const request = generation
  loading.value = true
  failed.value = false
  try {
    const res = await api.searchSpus({ ...query.value, page: page + 1, pageSize: 20 })
    if (request !== generation) return
    const seen = new Set(products.value.map(p => p.id))
    for (const item of res.items) {
      if (!seen.has(item.id)) products.value.push(item)
      seen.add(item.id)
    }
    total.value = res.total
    page = res.page
    hasMore.value = res.items.length > 0 && page * res.pageSize < res.total
  } catch {
    if (request === generation) failed.value = true
  } finally {
    if (request === generation) loading.value = false
  }
}
function apply(changes: SearchQuery) {
  generation++
  query.value = { ...query.value, ...changes }
  page = total.value = 0
  products.value = []
  loading.value = false
  hasMore.value = true
  uni.pageScrollTo({ scrollTop: 0, duration: 0 })
  void more()
}
function selectCategory(index: number) {
  apply({ categoryId: categories.value[index].id || undefined })
}
const low = ref('')
const high = ref('')
function cents(value: string) {
  if (!value) return undefined
  if (!/^\d{1,12}(\.\d{1,2})?$/.test(value)) throw new Error()
  const [whole, fraction = ''] = value.split('.')
  return Number(whole + fraction.padEnd(2, '0'))
}
function filterPrice() {
  try {
    const minPriceCents = cents(low.value)
    const maxPriceCents = cents(high.value)
    if (maxPriceCents !== undefined && maxPriceCents < (minPriceCents ?? 0)) throw new Error()
    apply({ minPriceCents, maxPriceCents })
  } catch {
    uni.showToast({ title: '请填写有效价格区间，最多两位小数', icon: 'none' })
  }
}
const draft = ref('')
const suggestions = ref<Schema['MallSearchSuggestItemView'][]>([])
const suggestError = ref(false)
let timer: ReturnType<typeof setTimeout> | undefined
let sequence = 0
function cancel() {
  sequence++
  clearTimeout(timer)
  suggestions.value = []
  suggestError.value = false
}
watch(draft, input, { flush: 'sync' })
function input(value: string) {
  cancel()
  const keyword = value.trim()
  if (!keyword) return
  const request = sequence
  timer = setTimeout(async () => {
    try {
      const res = await api.suggestSpus(keyword)
      if (request === sequence) suggestions.value = res.items
    } catch {
      if (request === sequence) suggestError.value = true
    }
  }, 220)
}
function search(value = draft.value) {
  draft.value = value.trim().slice(0, 100)
  cancel()
  remember(draft.value)
  apply({ keyword: draft.value || undefined })
}
function reset() {
  cancel()
  low.value = high.value = draft.value = ''
  query.value = {}
  apply({ sort: 'COMPREHENSIVE' })
}
function open(id: string) {
  // Keep this page (including native scroll offset) on the navigation stack.
  uni.navigateTo({ url: `/pages/product/detail?id=${encodeURIComponent(id)}` })
}
onLoad((options) => {
  const keyword = typeof options?.keyword === 'string' ? options.keyword : ''
  const categoryId = typeof options?.categoryId === 'string' ? options.categoryId : ''
  void loadMeta()
  if (keyword || categoryId) {
    apply({
      keyword: keyword || undefined,
      categoryId: categoryId || undefined,
      sort: 'COMPREHENSIVE',
    })
  } else {
    void more()
  }
})
onShow(refresh)
onReachBottom(() => { if (!failed.value) void more() })
onUnload(() => { cancel(); generation++ })
</script>

<style scoped>
.page { padding: 24rpx; font-size: 26rpx; }
.panel, .card { border-radius: 20rpx; background: white; padding: 20rpx; margin-bottom: 18rpx; }
.row { display: flex; align-items: center; flex-wrap: wrap; gap: 14rpx; }
.row + .row, .category + .row { margin-top: 20rpx; }
.query, .amount { flex: 1; min-width: 0; background: #f1f5f9; border-radius: 12rpx; padding: 14rpx; }
.primary { background: #0f766e; color: white; }
.category { padding-bottom: 20rpx; font-weight: bold; }
.chip { background: #f0fdfa; color: #115e59; border-radius: 24rpx; padding: 10rpx 16rpx; overflow-wrap: anywhere; }
.delete { padding: 10rpx 4rpx 10rpx 18rpx; }
.sort { flex: auto; text-align: center; padding: 8rpx 0; }
.active, .clear { color: #0f766e; font-weight: bold; }
.suggestion, .summary { padding: 20rpx 0; }
.grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16rpx; }
.card { overflow: hidden; margin: 0; }
.card image { width: 100%; height: 260rpx; border-radius: 12rpx; }
.title { margin: 12rpx 0; word-break: break-all; }
.price { color: #dc2626; font-size: 30rpx; font-weight: bold; }
.hint { color: #64748b; text-align: center; padding: 32rpx 0; }
</style>
