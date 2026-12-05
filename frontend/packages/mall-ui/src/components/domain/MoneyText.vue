<script setup lang="ts">
import { computed, type HTMLAttributes } from 'vue'
import { formatCents } from '@ledgermall/api'
import { cn } from '../../lib/utils'

const props = withDefaults(
  defineProps<{
    cents: number | string | bigint | null | undefined
    symbol?: string
    showPlus?: boolean
    tone?: 'auto' | 'default' | 'positive' | 'negative' | 'muted'
    class?: HTMLAttributes['class']
  }>(),
  {
    symbol: '¥',
    showPlus: false,
    tone: 'default',
  },
)

const formatted = computed(() => {
  try {
    return formatCents(props.cents, {
      symbol: props.symbol,
      showPlus: props.showPlus,
    })
  } catch {
    return String(props.cents ?? '—')
  }
})

const resolvedToneClass = computed(() => {
  if (props.tone === 'positive') return 'text-success'
  if (props.tone === 'negative') return 'text-danger'
  if (props.tone === 'muted') return 'text-muted-foreground'
  if (props.tone === 'auto' && props.cents !== null && props.cents !== undefined && props.cents !== '') {
    try {
      const value = BigInt(props.cents)
      if (value > 0n) return 'text-success'
      if (value < 0n) return 'text-danger'
    } catch {
      return 'text-foreground'
    }
  }
  return 'text-foreground'
})
</script>

<template>
  <span :class="cn('font-medium tabular-nums whitespace-nowrap', resolvedToneClass, props.class)">
    {{ formatted }}
  </span>
</template>
