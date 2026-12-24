<script setup lang="ts">
import { computed } from 'vue'
import { LayoutEditor } from '@ledgermall/ui'
import type { LayoutEditorApi } from '@ledgermall/api'
import { getAdminApi, useAuthStore } from '@/stores/auth'

// Platform (merchant_id = 0) home layout editor reusing the shared G3/G4 editor.
const source = getAdminApi()
const api: LayoutEditorApi = {
  getLayoutState: source.getHomeLayout,
  saveLayoutDraft: source.saveHomeLayout,
  issueLayoutTicket: source.issueLayoutTicket,
  publishLayout: source.publishHomeLayout,
  listMedia: source.listMedia,
}
const auth = useAuthStore()
const canWrite = computed(() => auth.hasPermission('mall:ops-config:write'))
</script>

<template>
  <LayoutEditor :api="api" :can-write="canWrite" />
</template>
