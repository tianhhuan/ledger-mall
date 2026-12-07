<script setup lang="ts">
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import { ArrowLeft, FileText } from '@lucide/vue'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  EmptyState,
  ErrorState,
  Skeleton,
  UtcDateTime,
} from '@ledgermall/ui'
import type { PlatformAgreementView } from '@/api/storefrontClient'
import { getStorefrontApi } from '@/stores/auth'

const route = useRoute()
const api = getStorefrontApi()

const loading = ref(true)
const errorMessage = ref('')
const agreements = shallowRef<PlatformAgreementView[]>([])
const selectedCode = ref('')

const activeAgreement = computed(() =>
  agreements.value.find((a) => a.agreementCode === selectedCode.value) ?? agreements.value[0] ?? null,
)

async function fetchAgreements() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listStoreAgreements()
    agreements.value = res.items
    const paramCode = typeof route.params.code === 'string' ? route.params.code : ''
    selectedCode.value = paramCode || res.items[0]?.agreementCode || ''
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载平台协议失败'
  } finally {
    loading.value = false
  }
}

watch(
  () => route.params.code,
  (code) => {
    if (typeof code === 'string' && code) {
      selectedCode.value = code
    }
  },
)

onMounted(() => {
  void fetchAgreements()
})
</script>

<template>
  <div class="mx-auto max-w-3xl space-y-6">
    <div class="flex items-center justify-between">
      <RouterLink to="/" class="inline-flex items-center gap-1.5 text-xs font-medium text-muted-foreground hover:text-foreground">
        <ArrowLeft class="size-3.5" /> 返回商城首页
      </RouterLink>
      <div class="flex flex-wrap gap-2">
        <Button
          v-for="ag in agreements"
          :key="ag.agreementCode"
          type="button"
          size="sm"
          :variant="activeAgreement?.agreementCode === ag.agreementCode ? 'default' : 'outline'"
          @click="selectedCode = ag.agreementCode"
        >
          {{ ag.title }}
        </Button>
      </div>
    </div>

    <Skeleton v-if="loading" class="h-64 w-full rounded-2xl" />
    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchAgreements" />
    <EmptyState v-else-if="!activeAgreement" title="暂无已发布协议" description="平台尚未发布公开协议条款。" />
    <Card v-else class="rounded-2xl border border-border shadow-panel">
      <CardHeader>
        <div class="flex items-center justify-between gap-2">
          <CardTitle class="flex items-center gap-2 text-lg">
            <FileText class="size-5 text-primary" />
            <span>{{ activeAgreement.title }}</span>
          </CardTitle>
          <Badge variant="outline">{{ activeAgreement.versionNo }}</Badge>
        </div>
        <CardDescription v-if="activeAgreement.publishedAt" class="text-xs">
          生效发布时间：<UtcDateTime :value="activeAgreement.publishedAt" />
        </CardDescription>
      </CardHeader>
      <CardContent>
        <div class="whitespace-pre-wrap text-sm leading-relaxed text-foreground" data-testid="agreement-content">
          {{ activeAgreement.content }}
        </div>
      </CardContent>
    </Card>
  </div>
</template>
