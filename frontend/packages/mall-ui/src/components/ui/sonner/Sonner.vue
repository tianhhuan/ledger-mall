<script setup lang="ts">
import { Toaster } from 'vue-sonner'
import 'vue-sonner/style.css'

withDefaults(
  defineProps<{
    dark?: boolean
  }>(),
  { dark: false },
)
</script>

<template>
  <Toaster
    position="top-right"
    :theme="dark ? 'dark' : 'light'"
    :toast-options="{
      style: {
        '--normal-bg': 'var(--popover)',
        '--normal-text': 'var(--foreground)',
        '--normal-border': 'var(--border)',
      },
    }"
  />
</template>
