<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import { cn } from '../../../lib/utils'

const props = defineProps<{
  class?: HTMLAttributes['class']
  rows?: number
}>()

const value = defineModel<string>({ default: '' })
</script>

<template>
  <textarea
    v-model="value"
    :rows="rows ?? 3"
    :class="cn(
      'min-h-[84px] w-full min-w-0 rounded-md border border-input bg-card px-3 py-2 text-sm text-foreground placeholder:text-muted-foreground outline-none transition-colors focus-visible:border-ring disabled:cursor-not-allowed disabled:opacity-50',
      props.class,
    )"
  />
</template>
