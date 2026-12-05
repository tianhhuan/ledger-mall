<script setup lang="ts">
import { computed, inject, type HTMLAttributes } from 'vue'
import { cn } from '../../../lib/utils'
import { TABS_CONTEXT_KEY } from './context'

const props = defineProps<{
  value: string
  disabled?: boolean
  class?: HTMLAttributes['class']
}>()

const ctx = inject(TABS_CONTEXT_KEY)
const isActive = computed(() => ctx?.activeValue.value === props.value)
</script>

<template>
  <button
    type="button"
    role="tab"
    :aria-selected="isActive"
    :data-state="isActive ? 'active' : 'inactive'"
    :disabled="disabled"
    :class="cn(
      'inline-flex items-center gap-1.5 rounded-lg px-3.5 py-1.5 text-sm font-medium transition-all outline-none disabled:pointer-events-none disabled:opacity-50',
      isActive
        ? 'bg-card text-foreground shadow-sm'
        : 'text-muted-foreground hover:text-foreground',
      props.class,
    )"
    @click="ctx?.setActive(value)"
  >
    <slot />
  </button>
</template>
