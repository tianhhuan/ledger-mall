<script setup lang="ts">
import { onMounted, ref, shallowRef } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { Flame, RefreshCw, Users } from '@lucide/vue'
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
  MoneyText,
  Skeleton,
  UtcDateTime,
} from '@ledgermall/ui'
import type { GroupBuyActivityDetailView } from '@/api/storefrontClient'
import { getStorefrontApi } from '@/stores/auth'

const router = useRouter()
const api = getStorefrontApi()
const loading = ref(true)
const errorMessage = ref('')
const activities = shallowRef<GroupBuyActivityDetailView[]>([])

async function fetchActivities() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listStoreGroupBuyActivities()
    activities.value = res.items.filter((d) => d.items.length > 0)
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载拼团活动失败'
  } finally {
    loading.value = false
  }
}

function goProduct(spuId: string, skuId: string) {
  void router.push({ path: `/products/${spuId}`, query: { groupBuySkuId: skuId } })
}

onMounted(() => {
  void fetchActivities()
})
</script>

<template>
  <div class="space-y-5" data-testid="storefront-group-buy-zone">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="flex items-center gap-2 text-xl font-semibold tracking-tight text-foreground">
          <Flame class="size-5 text-danger" />
          <span>拼团专区</span>
        </h1>
        <p class="mt-0.5 text-xs text-muted-foreground">
          开团邀请好友参团，人数达标即成团；到期未成团自动原路退款并释放库存。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <RouterLink to="/group-buys/mine">
          <Button type="button" variant="outline" size="sm" data-testid="group-buy-zone-mine-link">我的拼团</Button>
        </RouterLink>
        <Button type="button" variant="ghost" size="sm" @click="fetchActivities">
          <RefreshCw class="mr-1.5 size-3.5" /> 刷新
        </Button>
      </div>
    </div>

    <div v-if="loading" class="space-y-3">
      <Skeleton class="h-44 w-full rounded-2xl" />
    </div>
    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchActivities" />
    <EmptyState
      v-else-if="activities.length === 0"
      title="暂无进行中的拼团活动"
      description="活动开启买家入口后会在这里展示。"
    />
    <template v-else>
      <Card
        v-for="detail in activities"
        :key="detail.activity.id"
        class="rounded-2xl border border-border shadow-panel"
        :data-testid="`group-buy-activity-${detail.activity.id}`"
      >
        <CardHeader>
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div>
              <CardTitle class="text-lg">{{ detail.activity.title }}</CardTitle>
              <CardDescription class="text-xs">
                活动时间：<UtcDateTime :value="detail.activity.startAt" /> ~ <UtcDateTime :value="detail.activity.endAt" />
              </CardDescription>
            </div>
            <Badge variant="danger"><Users class="size-3" /> 拼团专场</Badge>
          </div>
        </CardHeader>
        <CardContent class="grid gap-3 md:grid-cols-2">
          <div
            v-for="item in detail.items"
            :key="item.id"
            class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border p-4"
            :data-testid="`group-buy-item-${item.skuId}`"
          >
            <div class="space-y-1">
              <div class="text-sm font-semibold text-foreground">{{ item.spuTitle || `商品 #${item.spuId}` }}</div>
              <div class="text-xs text-muted-foreground">{{ item.skuName || `SKU #${item.skuId}` }}</div>
              <div class="flex items-baseline gap-2">
                <MoneyText :cents="item.groupPriceCents" class="text-lg font-bold text-danger" />
                <MoneyText v-if="item.salePriceCents" :cents="item.salePriceCents" class="text-xs text-muted-foreground line-through" />
              </div>
              <div class="flex flex-wrap items-center gap-2 text-[11px] text-muted-foreground">
                <Badge variant="outline">{{ item.groupSize }} 人成团</Badge>
                <span>剩余 {{ item.remainingStock }}/{{ item.totalStock }} 份</span>
                <span>限购 {{ item.purchaseLimit }} 件</span>
              </div>
            </div>
            <Button
              type="button"
              size="sm"
              :disabled="item.remainingStock <= 0"
              :data-testid="`group-buy-go-${item.skuId}`"
              @click="goProduct(item.spuId, item.skuId)"
            >
              {{ item.remainingStock > 0 ? '去开团/参团' : '已抢光' }}
            </Button>
          </div>
        </CardContent>
      </Card>
    </template>
  </div>
</template>
