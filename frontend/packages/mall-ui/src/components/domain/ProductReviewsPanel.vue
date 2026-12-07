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
}

withDefaults(
  defineProps<{
    title?: string
    reviews: readonly ProductReviewPanelItem[]
    canReply?: boolean
    canModerate?: boolean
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
            @click="emit('toggle-status', rev)"
          >
            {{ rev.status === 'PUBLISHED' ? '隐藏评价' : '恢复展示' }}
          </Button>
        </div>
        <p class="text-foreground">{{ rev.content || '（未填写文字内容）' }}</p>
        <p v-if="rev.merchantReply" class="rounded bg-muted/50 px-2.5 py-1.5 text-muted-foreground">
          {{ replyPrefix }}{{ rev.merchantReply }}
        </p>
        <div v-else-if="canReply" class="flex items-center gap-2">
          <Input
            v-model="replyDrafts[rev.reviewNo]"
            :placeholder="replyPlaceholder"
            class="h-8 text-xs"
          />
          <Button type="button" size="sm" @click="submitReply(rev.reviewNo)">回复</Button>
        </div>
      </div>
    </div>
  </div>
</template>
