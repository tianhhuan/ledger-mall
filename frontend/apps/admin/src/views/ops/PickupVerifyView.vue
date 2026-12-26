<script setup lang="ts">
import { PickupVerification } from '@ledgermall/ui'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const api = getAdminApi()
const auth = useAuthStore()
</script>

<template>
  <PickupVerification v-if="auth.hasPermission('mall:pickup:verify')" realm="admin" :api="api" />
  <p v-else role="alert">没有自营门店核销权限</p>
</template>
