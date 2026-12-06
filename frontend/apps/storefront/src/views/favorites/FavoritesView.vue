<script setup lang="ts">
import { onMounted, ref, shallowRef, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { HeartOff, Package, Store } from '@lucide/vue'
import {
  Badge,
  Button,
  Card,
  CardContent,
  EmptyState,
  ErrorState,
  MoneyText,
  Pagination,
  Skeleton,
  toast,
} from '@ledgermall/ui'
import type { SpuView } from '@/api/storefrontClient'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'

const api = getStorefrontApi()
const auth = useMemberAuthStore()

const loading = ref(true)
const errorMessage = ref('')
const items = shallowRef<SpuView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 12

async function fetchFavorites() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listFavorites({ page: page.value, pageSize })
    items.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载收藏列表失败'
  } finally {
    loading.value = false
  }
}

async function handleRemove(spuId: string) {
  try {
    await api.removeFavorite(spuId)
    toast.success('已取消收藏')
    await fetchFavorites()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '取消收藏失败')
  }
}

watch(page, () => {
  void fetchFavorites()
})

onMounted(() => {
  void fetchFavorites()
})
</script>

<template>
  <div class="space-y-5">
    <div>
      <h1 class="text-xl font-semibold text-foreground">我的收藏</h1>
      <p class="mt-0.5 text-xs text-muted-foreground">点击商品即可直达规格选择与购买页面，也可随时移除收藏。</p>
    </div>

    <div v-if="loading" class="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3">
      <Card v-for="n in 6" :key="n" class="overflow-hidden rounded-2xl border border-border">
        <Skeleton class="h-44 w-full rounded-none" />
        <CardContent class="space-y-2 p-4">
          <Skeleton class="h-4 w-3/4" />
          <Skeleton class="h-4 w-1/2" />
        </CardContent>
      </Card>
    </div>

    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchFavorites" />

    <EmptyState
      v-else-if="items.length === 0"
      title="暂无收藏商品"
      description="浏览商城商品详情页时点击「收藏」，即可在这里快速找回。"
    >
      <template #action>
        <RouterLink to="/">
          <Button type="button">去逛逛</Button>
        </RouterLink>
      </template>
    </EmptyState>

    <template v-else>
      <div class="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3">
        <Card
          v-for="spu in items"
          :key="spu.id"
          :data-testid="`favorite-card-${spu.id}`"
          class="flex flex-col overflow-hidden rounded-2xl border border-border shadow-panel"
        >
          <RouterLink :to="`/products/${spu.id}`" class="block no-underline">
            <div class="relative aspect-[4/3] w-full overflow-hidden bg-muted/60">
              <img
                v-if="spu.mainImageUrl"
                :src="spu.mainImageUrl"
                :alt="spu.title"
                class="h-full w-full object-cover"
              >
              <div v-else class="flex h-full w-full items-center justify-center text-muted-foreground">
                <Package class="size-10 opacity-45" />
              </div>
              <div class="absolute top-2.5 left-2.5">
                <Badge :variant="auth.deploymentPath === 'b2b2c' ? 'info' : 'default'">
                  <Store class="size-3" />
                  <span>{{ auth.deploymentPath === 'b2b2c' ? `商户 #${spu.merchantId}` : '平台自营' }}</span>
                </Badge>
              </div>
            </div>
          </RouterLink>
          <CardContent class="flex flex-1 flex-col gap-2 p-4">
            <RouterLink :to="`/products/${spu.id}`" class="no-underline">
              <h2 class="line-clamp-2 text-sm font-semibold text-foreground hover:text-primary">
                {{ spu.title }}
              </h2>
            </RouterLink>
            <div class="mt-auto flex items-center justify-between pt-2">
              <MoneyText :cents="spu.minPriceCents" class="text-base font-semibold text-foreground" />
              <Button
                type="button"
                size="sm"
                variant="ghost"
                :data-testid="`remove-favorite-${spu.id}`"
                @click="handleRemove(spu.id)"
              >
                <HeartOff class="size-3.5" />
                取消收藏
              </Button>
            </div>
          </CardContent>
        </Card>
      </div>
      <Pagination v-model:page="page" :total="total" :page-size="pageSize" />
    </template>
  </div>
</template>
