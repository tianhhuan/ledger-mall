<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import { cn } from '../../../lib/utils'

const props = defineProps<{
  class?: HTMLAttributes['class']
}>()
</script>

<template>
  <div
    role="tablist"
    :class="cn(
      'inline-flex flex-wrap items-center gap-1 rounded-xl border border-border bg-muted/70 p-1 text-muted-foreground',
      props.class,
    )"
  >
    <slot />
  </div>
</template>
