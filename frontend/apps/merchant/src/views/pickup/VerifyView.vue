<script setup lang="ts">
import { PickupVerification } from '@ledgermall/ui'
import { getMerchantApi } from '@/stores/auth'

const api = getMerchantApi()
</script>

<template>
  <PickupVerification realm="merchant" :api="api" />
</template>
