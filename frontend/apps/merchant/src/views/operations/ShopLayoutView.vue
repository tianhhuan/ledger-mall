<script setup lang="ts">
import { LayoutEditor } from '@ledgermall/ui'
import type { LayoutEditorApi } from '@ledgermall/api'
import { getMerchantApi } from '@/stores/auth'

// Shop (merchant-scoped) layout editor reusing the shared G3/G4 editor.
const source = getMerchantApi()
const api: LayoutEditorApi = {
  getLayoutState: source.getShopHomeLayout,
  saveLayoutDraft: source.saveShopHomeLayout,
  issueLayoutTicket: source.issueShopLayoutTicket,
  publishLayout: source.publishShopHomeLayout,
  listMedia: source.listMedia,
}
</script>

<template>
  <LayoutEditor :api="api" :can-write="true" />
</template>
