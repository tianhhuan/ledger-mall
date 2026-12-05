<script setup lang="ts">
import { computed, inject, type HTMLAttributes } from 'vue'
import { cn } from '../../../lib/utils'
import { TABS_CONTEXT_KEY } from './context'

const props = defineProps<{
  value: string
  class?: HTMLAttributes['class']
}>()

const ctx = inject(TABS_CONTEXT_KEY)
const isActive = computed(() => ctx?.activeValue.value === props.value)
</script>

<template>
  <div v-if="isActive" role="tabpanel" :class="cn('outline-none', props.class)">
    <slot />
  </div>
</template>
