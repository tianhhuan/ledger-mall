<script setup lang="ts">
import { RouterView } from 'vue-router'
import { Sonner } from '@ledgermall/ui'
import { useSettingsStore } from '@/stores/settings'

const { preferences } = useSettingsStore()
</script>

<template>
  <RouterView />
  <Sonner :dark="preferences.dark" />
</template>
