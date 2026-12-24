<script setup lang="ts">
import { reactive } from 'vue'
import { Badge, Button, Input, StatusBadge } from '@ledgermall/ui'

export interface ProductReviewPanelItem {
  reviewNo: string
  memberNickname: string
  skuName?: string
  rating: number
  isAuto?: boolean
  status?: string
  content?: string | null
  merchantReply?: string | null
  images?: string[]
}

const props = withDefaults(
  defineProps<{
    title?: string
    reviews: readonly ProductReviewPanelItem[]
    canReply?: boolean
    canModerate?: boolean
    busyReviews?: readonly string[]
    showSkuName?: boolean
    showStatus?: boolean
    replyPlaceholder?: string
    replyPrefix?: string
    variant?: 'admin' | 'merchant'
  }>(),
  {
    title: '商品评价管理',
    canReply: true,
    canModerate: false,
    showSkuName: false,
    showStatus: true,
    replyPlaceholder: '输入回复内容',
    replyPrefix: '回复：',
    variant: 'admin',
  },
)

const emit = defineEmits<{
  reply: [reviewNo: string, replyText: string]
  'toggle-status': [review: ProductReviewPanelItem]
}>()

const replyDrafts = reactive<Record<string, string>>({})
const failedImages = reactive<Record<string, boolean>>({})

function imageKey(reviewNo: string, url: string) {
  return `${reviewNo}|${url}`
}
function isBusy(reviewNo: string) {
  return props.busyReviews?.includes(reviewNo) ?? false
}

function submitReply(reviewNo: string) {
  emit('reply', reviewNo, replyDrafts[reviewNo] ?? '')
}
</script>

<template>
  <div
    class="space-y-3 rounded-xl border border-border text-xs"
    :class="variant === 'admin' ? 'bg-card p-4' : 'p-3'"
  >
    <p class="font-semibold text-foreground">{{ title }}（{{ reviews.length }} 条）</p>
    <div v-if="reviews.length === 0" class="text-muted-foreground">暂无商品评价</div>
    <div v-else class="space-y-2.5">
      <div
        v-for="rev in reviews"
        :key="rev.reviewNo"
        :data-testid="`review-item-${rev.reviewNo}`"
        class="space-y-2 rounded-lg border border-border p-3"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex flex-wrap items-center gap-2">
            <span class="font-medium text-foreground">
              {{ rev.memberNickname }}
              <template v-if="showSkuName && rev.skuName"> · {{ rev.skuName }}</template>
            </span>
            <Badge variant="outline">{{ rev.rating }} ★</Badge>
            <Badge v-if="rev.isAuto" variant="neutral">系统默认</Badge>
            <StatusBadge v-if="showStatus && rev.status" :status="rev.status" />
          </div>
          <Button
            v-if="canModerate && rev.status"
            type="button"
            size="sm"
            variant="ghost"
            :disabled="isBusy(rev.reviewNo)"
            :data-testid="`review-status-btn-${rev.reviewNo}`"
            @click="emit('toggle-status', rev)"
          >
            {{ rev.status === 'PUBLISHED' ? '隐藏评价' : '恢复展示' }}
          </Button>
        </div>
        <p class="text-foreground">{{ rev.content || '（未填写文字内容）' }}</p>
        <div v-if="rev.images && rev.images.length > 0" class="flex flex-wrap gap-2" data-testid="review-images">
          <template v-for="url in rev.images" :key="url">
            <img
              v-if="!failedImages[imageKey(rev.reviewNo, url)]"
              :src="url"
              alt="评价图片"
              class="h-14 w-14 rounded object-cover"
              @error="failedImages[imageKey(rev.reviewNo, url)] = true"
            />
            <span v-else class="rounded bg-muted px-2 py-1 text-[11px] text-muted-foreground" data-testid="review-image-failed">图片加载失败</span>
          </template>
        </div>
        <p v-if="rev.merchantReply" class="rounded bg-muted/50 px-2.5 py-1.5 text-muted-foreground">
          {{ replyPrefix }}{{ rev.merchantReply }}
        </p>
        <div v-else-if="canReply" class="flex items-center gap-2">
          <Input
            v-model="replyDrafts[rev.reviewNo]"
            :placeholder="replyPlaceholder"
            class="h-8 text-xs"
            :data-testid="`review-reply-input-${rev.reviewNo}`"
          />
          <Button
            type="button"
            size="sm"
            :disabled="isBusy(rev.reviewNo)"
            :data-testid="`review-reply-btn-${rev.reviewNo}`"
            @click="submitReply(rev.reviewNo)"
          >
            {{ isBusy(rev.reviewNo) ? '回复中…' : '回复' }}
          </Button>
        </div>
      </div>
    </div>
  </div>
</template>
