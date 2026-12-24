<script setup lang="ts">
import { onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { Button, Card, ErrorState, Input, Pagination, ProductReviewsPanel, Select, Skeleton, toast, type ProductReviewPanelItem } from '@ledgermall/ui'
import type { ProductReviewPanelItem as PanelItem } from './ProductReviewsPanel.vue'

export interface ReviewCenterItem extends ProductReviewPanelItem {
  spuTitle?: string | null
  createdAt?: string
  images?: string[]
}
export interface ReviewCenterQuery {
  page: number
  pageSize: number
  spuId?: string
  merchantId?: string
  status?: 'PUBLISHED' | 'HIDDEN'
  rating?: number
  replied?: boolean
  from?: string
  to?: string
}

const props = withDefaults(defineProps<{
  title?: string
  variant?: 'admin' | 'merchant'
  listReviews: (query: ReviewCenterQuery) => Promise<{ items: ReviewCenterItem[]; total: number; page?: number; pageSize?: number }>
  replyReview: (reviewNo: string, reply: string) => Promise<unknown>
  updateReviewStatus?: (reviewNo: string, status: 'PUBLISHED' | 'HIDDEN') => Promise<unknown>
  canReply?: boolean
  canModerate?: boolean
  showFilters?: boolean
  fixedSpuId?: string
  fixedMerchantId?: string
  pageSize?: number
}>(), {
  title: '评价管理中心',
  variant: 'admin',
  canReply: true,
  canModerate: false,
  showFilters: true,
  pageSize: 10,
})

const items = shallowRef<ReviewCenterItem[]>([])
const total = ref(0)
const page = ref(1)
const loading = ref(false)
const errorMessage = ref('')
const busyReviews = ref<string[]>([])
const filters = reactive({
  rating: '',
  replied: '',
  status: '' as '' | 'PUBLISHED' | 'HIDDEN',
  from: '',
  to: '',
})

function toIso(local: string): string | undefined {
  if (!local) return undefined
  const parsed = new Date(local)
  if (Number.isNaN(parsed.getTime())) return undefined
  return parsed.toISOString()
}

async function loadReviews() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await props.listReviews({
      page: page.value,
      pageSize: props.pageSize,
      spuId: props.fixedSpuId || undefined,
      merchantId: props.fixedMerchantId || undefined,
      status: props.showFilters && filters.status ? filters.status : undefined,
      rating: props.showFilters && filters.rating ? Number(filters.rating) : undefined,
      replied: props.showFilters && filters.replied !== '' ? filters.replied === 'true' : undefined,
      from: props.showFilters ? toIso(filters.from) : undefined,
      to: props.showFilters ? toIso(filters.to) : undefined,
    })
    items.value = res.items
    total.value = res.total
    if (res.page) page.value = res.page
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载评价列表失败'
    items.value = []
  } finally {
    loading.value = false
  }
}

function applyFilters() {
  page.value = 1
  void loadReviews()
}

function resetFilters() {
  filters.rating = ''
  filters.replied = ''
  filters.status = ''
  filters.from = ''
  filters.to = ''
  applyFilters()
}

async function handleReply(reviewNo: string, replyText: string) {
  const reply = replyText.trim()
  if (!reply) {
    toast.warning('请输入回复内容')
    return
  }
  if (busyReviews.value.includes(reviewNo)) return
  busyReviews.value = [...busyReviews.value, reviewNo]
  try {
    await props.replyReview(reviewNo, reply)
    toast.success('评价回复已提交')
    await loadReviews()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '回复评价失败')
  } finally {
    busyReviews.value = busyReviews.value.filter((x) => x !== reviewNo)
  }
}

async function handleToggleStatus(item: PanelItem) {
  if (!props.updateReviewStatus || !item.status) return
  if (busyReviews.value.includes(item.reviewNo)) return
  const next = item.status === 'PUBLISHED' ? 'HIDDEN' : 'PUBLISHED'
  busyReviews.value = [...busyReviews.value, item.reviewNo]
  try {
    await props.updateReviewStatus(item.reviewNo, next)
    toast.success(next === 'HIDDEN' ? '评价已隐藏（买家公开列表不可见）' : '评价已恢复展示')
    await loadReviews()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '更新评价状态失败')
  } finally {
    busyReviews.value = busyReviews.value.filter((x) => x !== item.reviewNo)
  }
}

watch(() => [props.fixedSpuId, props.fixedMerchantId], () => {
  page.value = 1
  void loadReviews()
})

onMounted(() => { void loadReviews() })

defineExpose({ refresh: loadReviews })
</script>

<template>
  <Card class="rounded-2xl border border-border shadow-panel" data-testid="review-management-center">
    <div class="space-y-4 p-4">
      <div class="flex flex-wrap items-center justify-between gap-2">
        <div>
          <h2 class="text-base font-semibold text-foreground">{{ title }}</h2>
          <p class="text-xs text-muted-foreground">
            跨商品分页、星级、是否回复与时间筛选；{{ variant === 'admin' ? '平台可管理显示状态' : '商户仅可查看与回复本店评价' }}
          </p>
        </div>
        <Button type="button" size="sm" variant="outline" :disabled="loading" data-testid="review-refresh-btn" @click="loadReviews">
          刷新
        </Button>
      </div>
      <div v-if="showFilters" class="grid gap-2 sm:grid-cols-6" data-testid="review-filters">
        <Select
          v-model="filters.rating"
          data-testid="review-filter-rating"
          :options="[
            { label: '全部星级', value: '' },
            { label: '5 星', value: '5' },
            { label: '4 星', value: '4' },
            { label: '3 星', value: '3' },
            { label: '2 星', value: '2' },
            { label: '1 星', value: '1' },
          ]"
        />
        <Select
          v-model="filters.replied"
          data-testid="review-filter-replied"
          :options="[
            { label: '全部回复状态', value: '' },
            { label: '已回复', value: 'true' },
            { label: '未回复', value: 'false' },
          ]"
        />
        <Select
          v-if="variant === 'admin'"
          v-model="filters.status"
          data-testid="review-filter-status"
          :options="[
            { label: '全部展示状态', value: '' },
            { label: '公开 (PUBLISHED)', value: 'PUBLISHED' },
            { label: '隐藏 (HIDDEN)', value: 'HIDDEN' },
          ]"
        />
        <Input v-model="filters.from" type="datetime-local" data-testid="review-filter-from" />
        <Input v-model="filters.to" type="datetime-local" data-testid="review-filter-to" />
        <div class="flex gap-2">
          <Button type="button" class="flex-1" data-testid="review-apply-filter" @click="applyFilters">筛选</Button>
          <Button type="button" variant="outline" data-testid="review-reset-filter" @click="resetFilters">重置</Button>
        </div>
      </div>
      <div v-if="loading" class="space-y-2">
        <Skeleton class="h-16 w-full" />
      </div>
      <ErrorState v-else-if="errorMessage" :description="errorMessage" @retry="loadReviews" />
      <template v-else>
        <ProductReviewsPanel
          :title="title"
          :reviews="items"
          :can-reply="canReply"
          :can-moderate="canModerate && variant === 'admin' && !!updateReviewStatus"
          :busy-reviews="busyReviews"
          show-sku-name
          show-status
          :variant="variant"
          @reply="handleReply"
          @toggle-status="handleToggleStatus"
        />
        <Pagination
          v-if="total > pageSize"
          v-model:page="page"
          :total="total"
          :page-size="pageSize"
          @update:page="loadReviews"
        />
      </template>
    </div>
  </Card>
</template>
