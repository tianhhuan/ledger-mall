<script setup lang="ts">
import { ref, watch } from 'vue'
import { ApiError } from '@ledgermall/api'
import {
  Button,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  IdempotentButton,
  Input,
  Select,
  Textarea,
  toast,
} from '@ledgermall/ui'
import type { OrderItemView } from '@/api/storefrontClient'
import { getStorefrontApi } from '@/stores/auth'

const props = defineProps<{
  open: boolean
  orderNo: string
  targetItem: OrderItemView | null
}>()

const emit = defineEmits<{
  'update:open': [open: boolean]
  submitted: []
}>()

const api = getStorefrontApi()

const reviewError = ref('')
const reviewRating = ref<string>('5')
const reviewContent = ref('')
const reviewImagesText = ref('')
const reviewAnonymous = ref(false)

watch(
  () => props.open,
  (isOpen) => {
    if (!isOpen) return
    reviewError.value = ''
    reviewRating.value = '5'
    reviewContent.value = ''
    reviewImagesText.value = ''
    reviewAnonymous.value = false
  },
)

async function handleSubmitReview() {
  if (!props.targetItem || !props.orderNo) return
  reviewError.value = ''
  const images = reviewImagesText.value
    .split(/[\n,]/)
    .map((u) => u.trim())
    .filter((u) => u.length > 0)
    .slice(0, 9)
  try {
    await api.createOrderReview(props.orderNo, {
      orderItemId: props.targetItem.id,
      rating: Number(reviewRating.value) || 5,
      content: reviewContent.value.trim() || null,
      images: images.length > 0 ? images : null,
      isAnonymous: reviewAnonymous.value,
    })
    toast.success('商品评价提交成功')
    emit('update:open', false)
    emit('submitted')
  } catch (error) {
    if (error instanceof ApiError) {
      reviewError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    reviewError.value = error instanceof Error ? error.message : '提交商品评价失败'
  }
}
</script>

<template>
  <Dialog :open="open" @update:open="emit('update:open', $event)">
    <DialogContent class="max-w-md">
      <DialogHeader>
        <DialogTitle>发表商品评价</DialogTitle>
        <DialogDescription>
          {{ targetItem ? `${targetItem.spuTitle} · ${targetItem.skuName}` : '' }}
        </DialogDescription>
      </DialogHeader>
      <div class="space-y-4">
        <div class="space-y-1.5">
          <label class="block text-xs font-medium text-foreground">综合评分</label>
          <Select v-model="reviewRating" data-testid="review-rating-select">
            <option value="5">5 星 · 非常满意</option>
            <option value="4">4 星 · 满意</option>
            <option value="3">3 星 · 一般</option>
            <option value="2">2 星 · 不太满意</option>
            <option value="1">1 星 · 非常不满意</option>
          </Select>
        </div>
        <div class="space-y-1.5">
          <label class="block text-xs font-medium text-foreground">评价内容（选填）</label>
          <Textarea
            v-model="reviewContent"
            :rows="3"
            placeholder="分享商品品质、规格或使用体验..."
            data-testid="review-content-input"
          />
        </div>
        <div class="space-y-1.5">
          <label class="block text-xs font-medium text-foreground">图片 URL（每行或逗号分隔，选填）</label>
          <Input
            v-model="reviewImagesText"
            placeholder="https://example.com/photo1.jpg"
            data-testid="review-images-input"
          />
        </div>
        <label class="flex items-center gap-2 text-xs text-foreground">
          <input v-model="reviewAnonymous" type="checkbox" data-testid="review-anonymous-checkbox">
          <span>匿名发表评价（隐藏真实会员昵称）</span>
        </label>
        <p v-if="reviewError" role="alert" class="text-xs text-danger">{{ reviewError }}</p>
      </div>
      <DialogFooter>
        <Button type="button" variant="outline" @click="emit('update:open', false)">取消</Button>
        <IdempotentButton :action="handleSubmitReview" data-testid="submit-review-btn">
          提交评价
        </IdempotentButton>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
