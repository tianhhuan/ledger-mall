<script setup lang="ts">
import { provide, type HTMLAttributes } from 'vue'
import { cn } from '../../../lib/utils'
import { TABS_CONTEXT_KEY } from './context'

const props = defineProps<{
  class?: HTMLAttributes['class']
}>()

const model = defineModel<string>({ default: '' })

provide(TABS_CONTEXT_KEY, {
  activeValue: model,
  setActive(next: string) {
    model.value = next
  },
})
</script>

<template>
  <div :class="cn('space-y-4', props.class)">
    <slot />
  </div>
</template>
