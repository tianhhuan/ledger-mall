<script setup lang="ts">
import { computed } from 'vue'
import { ChevronLeft, ChevronRight } from '@lucide/vue'
import { Button } from '../button'

const props = withDefaults(
  defineProps<{
    page: number
    pageSize: number
    total: number
    disabled?: boolean
  }>(),
  { disabled: false },
)

const emit = defineEmits<{
  'update:page': [page: number]
  change: [page: number]
}>()

const totalPages = computed(() => Math.max(1, Math.ceil(props.total / Math.max(1, props.pageSize))))

function go(next: number) {
  if (props.disabled) return
  if (next < 1 || next > totalPages.value || next === props.page) return
  emit('update:page', next)
  emit('change', next)
}
</script>

<template>
  <div
    v-if="total > pageSize"
    class="flex flex-wrap items-center justify-between gap-3 border-t border-border px-5 py-3 text-xs text-muted-foreground"
  >
    <span class="tabular-nums">共 {{ total }} 条 · 第 {{ page }} / {{ totalPages }} 页</span>
    <div class="flex items-center gap-2">
      <Button
        type="button"
        variant="outline"
        size="sm"
        :disabled="disabled || page <= 1"
        @click="go(page - 1)"
      >
        <ChevronLeft class="size-3.5" />
        上一页
      </Button>
      <Button
        type="button"
        variant="outline"
        size="sm"
        :disabled="disabled || page >= totalPages"
        @click="go(page + 1)"
      >
        下一页
        <ChevronRight class="size-3.5" />
      </Button>
    </div>
  </div>
</template>
