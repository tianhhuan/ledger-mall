<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import { AlertCircle, RefreshCw } from '@lucide/vue'
import { Button } from '../ui/button'
import { cn } from '../../lib/utils'

const props = withDefaults(
  defineProps<{
    title?: string
    message?: string
    retryLabel?: string
    retrying?: boolean
    class?: HTMLAttributes['class']
  }>(),
  {
    title: '加载失败',
    message: '请求接口时遇到异常，请稍后重试。',
    retryLabel: '重新加载',
    retrying: false,
  },
)

const emit = defineEmits<{
  retry: []
}>()
</script>

<template>
  <div
    role="alert"
    :class="cn('flex flex-col items-center justify-center rounded-xl border border-danger/25 bg-danger/5 px-6 py-10 text-center', props.class)"
  >
    <span class="mb-3 grid size-11 place-items-center rounded-full bg-danger/12 text-danger">
      <AlertCircle class="size-5" />
    </span>
    <p class="text-sm font-semibold text-foreground">{{ title }}</p>
    <p class="mt-1 max-w-md text-xs text-muted-foreground">{{ message }}</p>
    <Button type="button" variant="outline" size="sm" class="mt-4" :disabled="retrying" @click="emit('retry')">
      <RefreshCw :class="cn('size-3.5', retrying && 'animate-spin')" />
      {{ retryLabel }}
    </Button>
  </div>
</template>
