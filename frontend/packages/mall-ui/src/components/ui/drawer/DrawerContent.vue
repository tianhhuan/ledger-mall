<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import DialogContent from '../dialog/DialogContent.vue'
import { cn } from '../../../lib/utils'

defineOptions({ inheritAttrs: false })

const props = withDefaults(
  defineProps<{
    class?: HTMLAttributes['class']
    size?: 'md' | 'lg' | 'xl'
    showClose?: boolean
  }>(),
  { size: 'lg', showClose: true },
)

const sizeClass: Record<'md' | 'lg' | 'xl', string> = {
  md: 'max-w-md',
  lg: 'max-w-xl',
  xl: 'max-w-2xl',
}
</script>

<template>
  <DialogContent
    side="right"
    :show-close="showClose"
    v-bind="$attrs"
    :class="cn('p-0 shadow-floating', sizeClass[size], props.class)"
  >
    <slot />
  </DialogContent>
</template>
