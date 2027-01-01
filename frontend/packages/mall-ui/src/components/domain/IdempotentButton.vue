<script setup lang="ts">
import { computed, ref, type HTMLAttributes } from 'vue'
import { Loader2 } from '@lucide/vue'
import type { VariantProps } from 'class-variance-authority'
import { Button, buttonVariants } from '../ui/button'

type ButtonVariants = VariantProps<typeof buttonVariants>

const props = withDefaults(
  defineProps<{
    action?: () => Promise<unknown> | unknown
    loading?: boolean
    disabled?: boolean
    variant?: ButtonVariants['variant']
    size?: ButtonVariants['size']
    type?: 'button' | 'submit' | 'reset'
    class?: HTMLAttributes['class']
  }>(),
  {
    loading: false,
    disabled: false,
    variant: 'default',
    size: 'default',
    type: 'button',
  },
)

const emit = defineEmits<{
  click: [event: MouseEvent]
  error: [error: unknown]
}>()

const internalBusy = ref(false)
const isBusy = computed(() => props.loading || internalBusy.value)
const isDisabled = computed(() => props.disabled || isBusy.value)

async function handleClick(event: MouseEvent) {
  if (isDisabled.value) {
    event.preventDefault()
    return
  }
  emit('click', event)
  if (!props.action) return
  internalBusy.value = true
  try {
    await props.action()
  } catch (err) {
    emit('error', err)
  } finally {
    internalBusy.value = false
  }
}
</script>

<template>
  <Button
    :type="type"
    :variant="variant"
    :size="size"
    :disabled="isDisabled"
    :aria-busy="isBusy"
    :class="props.class"
    @click="handleClick"
  >
    <Loader2 v-if="isBusy" class="size-4 animate-spin" aria-hidden="true" />
    <slot :busy="isBusy" />
  </Button>
</template>
