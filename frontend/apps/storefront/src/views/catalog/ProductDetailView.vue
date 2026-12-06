<script setup lang="ts">
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Check, Heart, Minus, Package, Plus, ShoppingCart, Store } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  ErrorState,
  IdempotentButton,
  MoneyText,
  Skeleton,
  SkuSpecMatrix,
  cn,
  extractSpecDimensions,
  toast,
} from '@ledgermall/ui'
import type { StoreSkuView, StoreSpuDetailView } from '@/api/storefrontClient'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { useCartStore } from '@/stores/cart'

const route = useRoute()
const router = useRouter()
const api = getStorefrontApi()
const auth = useMemberAuthStore()
const cart = useCartStore()

const spuId = computed(() => String(route.params.spuId ?? ''))
const loading = ref(true)
const errorMessage = ref('')
const detail = shallowRef<StoreSpuDetailView | null>(null)
const selectedSkuId = ref<string>('')
const quantity = ref(1)
const favorited = ref(false)
const favoriteBusy = ref(false)

const specDimensions = computed(() => extractSpecDimensions(detail.value?.skus ?? []))
const selectedSku = computed<StoreSkuView | null>(() => {
  const list = detail.value?.skus ?? []
  return list.find((s) => s.id === selectedSkuId.value) ?? null
})

function isSkuSelectable(sku: StoreSkuView): boolean {
  return sku.status === 'ACTIVE' && sku.availableQty > 0
}

function selectSku(sku: StoreSkuView) {
  if (!isSkuSelectable(sku)) return
  selectedSkuId.value = sku.id
  if (quantity.value > sku.availableQty) {
    quantity.value = Math.max(1, sku.availableQty)
  }
}

function decrementQty() {
  if (quantity.value > 1) {
    quantity.value -= 1
  }
}

function incrementQty() {
  const maxQty = selectedSku.value?.availableQty ?? 1
  if (quantity.value < maxQty) {
    quantity.value += 1
  }
}

function formatSpecPairs(spec: Record<string, unknown> | undefined): Array<[string, string]> {
  if (!spec || typeof spec !== 'object') return []
  return Object.entries(spec).map(([k, v]) => [k, String(v ?? '')])
}

async function fetchDetail() {
  if (!spuId.value) return
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.getSpuDetail(spuId.value)
    detail.value = res
    const firstAvailable = res.skus.find(isSkuSelectable) ?? res.skus[0] ?? null
    selectedSkuId.value = firstAvailable ? firstAvailable.id : ''
    quantity.value = 1
    if (auth.isAuthenticated) {
      try {
        const fav = await api.getFavoriteStatus(spuId.value)
        favorited.value = fav.favorited
      } catch {
        favorited.value = false
      }
    } else {
      favorited.value = false
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载商品详情失败'
  } finally {
    loading.value = false
  }
}

async function handleToggleFavorite() {
  if (!detail.value) return
  if (!auth.isAuthenticated) {
    toast.info('请先登录后收藏商品')
    await router.push({
      name: 'login',
      query: { redirect: route.fullPath },
    })
    return
  }
  if (favoriteBusy.value) return
  favoriteBusy.value = true
  try {
    const res = favorited.value
      ? await api.removeFavorite(detail.value.spu.id)
      : await api.addFavorite(detail.value.spu.id)
    favorited.value = res.favorited
    toast.success(res.favorited ? '已加入我的收藏' : '已取消收藏')
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '操作收藏失败')
  } finally {
    favoriteBusy.value = false
  }
}

async function handleAddToCart() {
  if (!auth.isAuthenticated) {
    toast.info('请先登录后再加入购物车')
    await router.push({
      name: 'login',
      query: { redirect: route.fullPath },
    })
    return
  }

  const sku = selectedSku.value
  if (!sku || !isSkuSelectable(sku)) {
    toast.error('当前规格暂无可用库存')
    return
  }

  const existingItem = cart.items.find((item) => item.skuId === sku.id)
  const targetQty = Math.min(sku.availableQty, (existingItem?.quantity ?? 0) + quantity.value)

  try {
    await cart.upsertItem(sku.id, targetQty, true)
    toast.success(`已加入购物车（当前共 ${targetQty} 件）`)
  } catch (error) {
    if (error instanceof ApiError) {
      toast.error(`${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`)
      return
    }
    toast.error(error instanceof Error ? error.message : '加入购物车失败')
  }
}

watch(spuId, () => {
  void fetchDetail()
})

onMounted(() => {
  void fetchDetail()
})
</script>

<template>
  <div class="space-y-5">
    <div>
      <Button type="button" variant="ghost" size="sm" @click="router.push('/')">
        <ArrowLeft class="size-4" />
        返回商品列表
      </Button>
    </div>

    <div v-if="loading" class="grid gap-6 md:grid-cols-2">
      <Skeleton class="aspect-square w-full rounded-2xl" />
      <div class="space-y-4">
        <Skeleton class="h-8 w-3/4" />
        <Skeleton class="h-5 w-1/2" />
        <Skeleton class="h-24 w-full" />
        <Skeleton class="h-12 w-full" />
      </div>
    </div>

    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchDetail" />

    <div v-else-if="detail" class="grid gap-6 md:grid-cols-2">
      <!-- Image Box -->
      <Card class="overflow-hidden rounded-2xl border border-border shadow-panel">
        <div class="aspect-square w-full bg-muted/50">
          <img
            v-if="detail.spu.mainImageUrl"
            :src="detail.spu.mainImageUrl"
            :alt="detail.spu.title"
            class="h-full w-full object-cover"
          >
          <div v-else class="flex h-full w-full items-center justify-center bg-gradient-to-br from-muted to-secondary/70 text-muted-foreground">
            <Package class="size-16 opacity-40" />
          </div>
        </div>
      </Card>

      <!-- Info & SKU Picker -->
      <Card class="rounded-2xl border border-border shadow-panel">
        <CardContent class="flex h-full flex-col gap-5 p-6">
          <div class="space-y-2">
            <div class="flex flex-wrap items-center justify-between gap-2">
              <div class="flex flex-wrap items-center gap-2">
                <RouterLink
                  :to="`/shops/${detail.spu.merchantId}`"
                  data-testid="detail-shop-link"
                  class="inline-flex items-center gap-1.5 rounded-full border border-border bg-secondary/60 px-2.5 py-0.5 text-xs font-medium text-foreground no-underline transition-colors hover:border-primary hover:text-primary"
                >
                  <Store class="size-3" />
                  <span>{{ auth.deploymentPath === 'b2b2c' ? `进店逛逛 · 商户 #${detail.spu.merchantId}` : '平台自营旗舰店' }}</span>
                </RouterLink>
                <Badge variant="outline">
                  {{ detail.spu.itemType === 'VIRTUAL' ? '虚拟商品' : '实物商品' }}
                </Badge>
              </div>
              <Button
                type="button"
                size="sm"
                :variant="favorited ? 'default' : 'outline'"
                :disabled="favoriteBusy"
                data-testid="toggle-favorite-btn"
                @click="handleToggleFavorite"
              >
                <Heart :class="cn('size-3.5', favorited && 'fill-current')" />
                <span>{{ favorited ? '已收藏' : '收藏' }}</span>
              </Button>
            </div>
            <h1 class="text-xl font-semibold tracking-tight text-foreground sm:text-2xl" data-testid="detail-spu-title">
              {{ detail.spu.title }}
            </h1>
            <p v-if="detail.spu.subtitle" class="text-sm text-muted-foreground">
              {{ detail.spu.subtitle }}
            </p>
          </div>

          <!-- Selected SKU Price & Stock -->
          <div class="rounded-xl border border-border bg-muted/40 p-4">
            <div class="flex items-baseline gap-3">
              <MoneyText
                :cents="selectedSku ? selectedSku.salePriceCents : detail.spu.minPriceCents"
                data-testid="detail-sku-price"
                class="text-2xl font-bold text-primary"
              />
              <span
                v-if="selectedSku && selectedSku.marketPriceCents > selectedSku.salePriceCents"
                class="text-xs text-muted-foreground line-through"
              >
                <MoneyText :cents="selectedSku.marketPriceCents" tone="muted" />
              </span>
            </div>
            <div class="mt-2 flex flex-wrap items-center gap-4 text-xs text-muted-foreground tabular-nums">
              <span data-testid="detail-sku-stock">
                可用库存：{{ selectedSku ? selectedSku.availableQty : 0 }} 件
              </span>
              <span v-if="selectedSku">SKU 编码：{{ selectedSku.skuCode }}</span>
            </div>
          </div>

          <!-- SKU Options (Multi-spec reachability matrix when >=2 dims, compatible card grid otherwise) -->
          <div class="space-y-2.5">
            <div class="text-xs font-medium text-foreground">选择规格</div>
            <SkuSpecMatrix
              v-if="specDimensions.length >= 2"
              v-model="selectedSkuId"
              :skus="detail.skus"
            />
            <div v-else class="grid grid-cols-1 gap-2 sm:grid-cols-2">
              <button
                v-for="sku in detail.skus"
                :key="sku.id"
                type="button"
                :disabled="!isSkuSelectable(sku)"
                :data-testid="`sku-option-${sku.id}`"
                :class="cn(
                  'flex flex-col items-start gap-1 rounded-xl border p-3 text-left transition-all',
                  selectedSkuId === sku.id
                    ? 'border-primary bg-accent/60 ring-1 ring-primary'
                    : 'border-border bg-card hover:border-primary/40',
                  !isSkuSelectable(sku) && 'cursor-not-allowed opacity-45',
                )"
                @click="selectSku(sku)"
              >
                <div class="flex w-full items-center justify-between gap-2">
                  <span class="text-xs font-semibold text-foreground">{{ sku.skuName }}</span>
                  <Check v-if="selectedSkuId === sku.id" class="size-3.5 text-primary" />
                </div>
                <div class="flex flex-wrap gap-1">
                  <Badge
                    v-for="[k, v] in formatSpecPairs(sku.spec)"
                    :key="k"
                    variant="neutral"
                    class="px-1.5 py-0 text-[10px]"
                  >
                    {{ k }}: {{ v }}
                  </Badge>
                </div>
                <div class="mt-1 flex w-full items-center justify-between text-xs tabular-nums">
                  <MoneyText :cents="sku.salePriceCents" class="text-xs font-medium" />
                  <span class="text-[11px] text-muted-foreground">
                    {{ isSkuSelectable(sku) ? `余 ${sku.availableQty} 件` : '缺货/停售' }}
                  </span>
                </div>
              </button>
            </div>
          </div>

          <!-- Quantity Stepper -->
          <div class="flex items-center justify-between border-t border-border pt-4">
            <span class="text-xs font-medium text-foreground">购买数量</span>
            <div class="inline-flex items-center rounded-lg border border-border bg-card">
              <Button
                type="button"
                variant="ghost"
                size="icon"
                class="h-8 w-8 rounded-r-none"
                :disabled="quantity <= 1"
                data-testid="qty-decrease"
                @click="decrementQty"
              >
                <Minus class="size-3.5" />
              </Button>
              <span class="w-10 text-center text-sm font-medium tabular-nums" data-testid="qty-value">
                {{ quantity }}
              </span>
              <Button
                type="button"
                variant="ghost"
                size="icon"
                class="h-8 w-8 rounded-l-none"
                :disabled="!selectedSku || quantity >= selectedSku.availableQty"
                data-testid="qty-increase"
                @click="incrementQty"
              >
                <Plus class="size-3.5" />
              </Button>
            </div>
          </div>

          <!-- Add to Cart -->
          <div class="mt-auto flex flex-col gap-2.5 pt-2 sm:flex-row">
            <IdempotentButton
              class="h-11 flex-1"
              :disabled="!selectedSku || !isSkuSelectable(selectedSku)"
              data-testid="add-to-cart-btn"
              :action="handleAddToCart"
            >
              <ShoppingCart class="size-4" />
              {{ auth.isAuthenticated ? '加入购物车' : '登录后加入购物车' }}
            </IdempotentButton>
            <Button
              v-if="auth.isAuthenticated"
              type="button"
              variant="outline"
              class="h-11 px-5"
              @click="router.push('/cart')"
            >
              查看购物车
            </Button>
          </div>
        </CardContent>
      </Card>
    </div>
  </div>
</template>
