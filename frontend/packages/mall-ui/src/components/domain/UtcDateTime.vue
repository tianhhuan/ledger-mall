<script setup lang="ts">
import { computed, type HTMLAttributes } from 'vue'
import { formatUtcDateTime } from '@ledgermall/api'
import { cn } from '../../lib/utils'

const props = withDefaults(
  defineProps<{
    value: string | null | undefined
    includeSeconds?: boolean
    timeZone?: string
    class?: HTMLAttributes['class']
  }>(),
  { includeSeconds: true },
)

const formatted = computed(() =>
  formatUtcDateTime(props.value, {
    includeSeconds: props.includeSeconds,
    timeZone: props.timeZone,
  }),
)
</script>

<template>
  <time
    :datetime="value ?? undefined"
    :title="value ?? undefined"
    :class="cn('font-mono text-xs text-muted-foreground tabular-nums whitespace-nowrap', props.class)"
  >
    {{ formatted }}
  </time>
</template>
