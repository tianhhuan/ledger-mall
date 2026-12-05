<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import { cn } from '../../../lib/utils'

export interface SelectOption {
  label: string
  value: string | number
  disabled?: boolean
}

const props = defineProps<{
  class?: HTMLAttributes['class']
  options?: readonly SelectOption[]
  disabled?: boolean
}>()

const model = defineModel<string | number>({ default: '' })
</script>

<template>
  <select
    v-model="model"
    :disabled="disabled"
    :class="cn(
      'h-10 w-full min-w-0 rounded-md border border-input bg-card px-3 text-sm text-foreground outline-none transition-colors focus-visible:border-ring disabled:cursor-not-allowed disabled:opacity-50',
      props.class,
    )"
  >
    <slot>
      <option
        v-for="opt in options"
        :key="String(opt.value)"
        :value="opt.value"
        :disabled="opt.disabled"
      >
        {{ opt.label }}
      </option>
    </slot>
  </select>
</template>
