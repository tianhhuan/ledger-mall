<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import { cn } from '../../../lib/utils'

const props = defineProps<{ class?: HTMLAttributes['class'] }>()
</script>

<template>
  <th :class="cn('px-4 py-3 font-medium whitespace-nowrap', props.class)">
    <slot />
  </th>
</template>
