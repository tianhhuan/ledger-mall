<script setup lang="ts">
import { computed } from 'vue'
import { ReviewManagementCenter } from '@ledgermall/ui'
import { useAuthStore } from '@/stores/auth'
import { getAdminApi } from '@/stores/auth'

const api = getAdminApi()
const auth = useAuthStore()
const canReply = computed(() => auth.hasPermission('mall:review:write'))
const canModerate = computed(() => auth.hasPermission('mall:review:write'))

function list(query: Parameters<typeof api.listReviews>[0]) {
  return api.listReviews(query)
}
function reply(reviewNo: string, text: string) {
  return api.replyReview(reviewNo, text)
}
function updateStatus(reviewNo: string, status: 'PUBLISHED' | 'HIDDEN') {
  return api.updateReviewStatus(reviewNo, status)
}
</script>
<template>
  <div class="space-y-4">
    <div>
      <h1 class="text-2xl font-semibold tracking-tight text-foreground">评价管理中心</h1>
      <p class="mt-1 text-sm text-muted-foreground">平台跨商品评价查询、回复与显示状态管理（公开列表仅展示 PUBLISHED）。</p>
    </div>
    <ReviewManagementCenter
      title="平台评价管理"
      variant="admin"
      :list-reviews="list"
      :reply-review="reply"
      :update-review-status="updateStatus"
      :can-reply="canReply"
      :can-moderate="canModerate"
      :show-filters="true"
    />
  </div>
</template>
