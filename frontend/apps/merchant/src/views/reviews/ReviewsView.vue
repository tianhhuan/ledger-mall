<script setup lang="ts">
import { computed } from 'vue'
import { ReviewManagementCenter } from '@ledgermall/ui'
import { getMerchantApi, useMerchantAuthStore } from '@/stores/auth'

const api = getMerchantApi()
const auth = useMerchantAuthStore()
const canReply = computed(() => auth.hasOperationsAccess)

function list(query: Parameters<typeof api.listReviews>[0]) {
  return api.listReviews(query)
}
function reply(reviewNo: string, text: string) {
  return api.replyReview(reviewNo, text)
}
</script>
<template>
  <div class="space-y-4">
    <div>
      <h1 class="text-2xl font-semibold tracking-tight text-foreground">店铺评价管理</h1>
      <p class="mt-1 text-sm text-muted-foreground">商户仅可查看与回复本店商品评价，不能更改平台展示状态。</p>
    </div>
    <ReviewManagementCenter
      title="本店评价管理"
      variant="merchant"
      :list-reviews="list"
      :reply-review="reply"
      :can-reply="canReply"
      :can-moderate="false"
      :show-filters="true"
    />
  </div>
</template>
