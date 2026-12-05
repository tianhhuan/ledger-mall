<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import { Inbox } from '@lucide/vue'
import { cn } from '../../lib/utils'

const props = withDefaults(
  defineProps<{
    title?: string
    description?: string
    class?: HTMLAttributes['class']
  }>(),
  {
    title: '暂无数据',
    description: '当前条件下没有可展示的记录。',
  },
)
</script>

<template>
  <div :class="cn('flex flex-col items-center justify-center rounded-xl border border-dashed border-border bg-card/60 px-6 py-12 text-center', props.class)">
    <span class="mb-3 grid size-11 place-items-center rounded-full bg-muted text-muted-foreground">
      <slot name="icon">
        <Inbox class="size-5" />
      </slot>
    </span>
    <p class="text-sm font-medium text-foreground">{{ title }}</p>
    <p v-if="description" class="mt-1 max-w-md text-xs text-muted-foreground">{{ description }}</p>
    <div v-if="$slots.action" class="mt-4">
      <slot name="action" />
    </div>
  </div>
</template>
