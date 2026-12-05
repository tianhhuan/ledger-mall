<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Minus, Plus, ShoppingCart, Split, Store, Trash2 } from '@lucide/vue'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardHeader,
  CardTitle,
  EmptyState,
  ErrorState,
  MoneyText,
  Skeleton,
  toast,
} from '@ledgermall/ui'
import type { CartItemView } from '@/api/storefrontClient'
import { useCartStore } from '@/stores/cart'

const router = useRouter()
const cart = useCartStore()
const mutatingSkuId = ref<string | null>(null)

async function toggleSelect(item: CartItemView) {
  if (mutatingSkuId.value) return
  mutatingSkuId.value = item.skuId
  try {
    await cart.upsertItem(item.skuId, item.quantity, !item.selected)
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '更新选中状态失败')
  } finally {
    mutatingSkuId.value = null
  }
}

async function updateQuantity(item: CartItemView, nextQty: number) {
  if (mutatingSkuId.value || nextQty < 1 || nextQty > Math.max(1, item.availableQty)) return
  mutatingSkuId.value = item.skuId
  try {
    await cart.upsertItem(item.skuId, nextQty, item.selected)
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '修改数量失败')
  } finally {
    mutatingSkuId.value = null
  }
}

async function removeItem(item: CartItemView) {
  if (mutatingSkuId.value) return
  mutatingSkuId.value = item.skuId
  try {
    await cart.removeItem(item.skuId)
    toast.success('已移出购物车')
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '移除商品失败')
  } finally {
    mutatingSkuId.value = null
  }
}

onMounted(() => {
  void cart.fetchCart().catch(() => {})
})
</script>

<template>
  <div class="space-y-6 pb-20">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="text-xl font-semibold tracking-tight text-foreground">购物车</h1>
        <p class="mt-0.5 text-xs text-muted-foreground">
          支持单店直购与跨店多商户分组结算，实时按整数分精确汇总。
        </p>
      </div>
      <Button type="button" variant="outline" size="sm" @click="router.push('/')">
        继续逛逛
      </Button>
    </div>

    <div v-if="cart.loading" class="space-y-4">
      <Skeleton v-for="n in 2" :key="n" class="h-44 w-full rounded-2xl" />
    </div>

    <ErrorState
      v-else-if="cart.errorMessage"
      :message="cart.errorMessage"
      @retry="cart.fetchCart"
    />

    <EmptyState
      v-else-if="cart.items.length === 0"
      title="购物车空空如也"
      description="挑选心仪商品加入购物车后，即可合并计算优惠与运费。"
    >
      <template #action>
        <Button type="button" @click="router.push('/')">去商城逛逛</Button>
      </template>
    </EmptyState>

    <template v-else>
      <div class="space-y-4">
        <Card
          v-for="group in cart.groups"
          :key="group.merchantId"
          data-testid="cart-merchant-group"
          :data-merchant-id="group.merchantId"
          class="rounded-2xl border border-border shadow-panel"
        >
          <CardHeader class="flex flex-row items-center justify-between border-b border-border py-3.5">
            <CardTitle class="flex items-center gap-2 text-sm font-semibold">
              <Store class="size-4 text-primary" />
              <span>{{ group.merchantLabel }}</span>
            </CardTitle>
            <div class="text-xs text-muted-foreground tabular-nums">
              组小计：<MoneyText :cents="group.selectedSubtotalCents" class="font-semibold text-foreground" />
            </div>
          </CardHeader>

          <CardContent class="divide-y divide-border p-0">
            <div
              v-for="item in group.items"
              :key="item.skuId"
              :data-testid="`cart-item-${item.skuId}`"
              class="flex flex-col gap-3 p-4 sm:flex-row sm:items-center sm:justify-between"
            >
              <div class="flex items-start gap-3">
                <input
                  type="checkbox"
                  :checked="item.selected"
                  :disabled="!item.available || mutatingSkuId === item.skuId"
                  :aria-label="`选择 ${item.spuTitle}`"
                  :data-testid="`cart-select-${item.skuId}`"
                  class="mt-1 size-4 rounded border-input accent-primary"
                  @change="toggleSelect(item)"
                >
                <div class="min-w-0 space-y-1">
                  <RouterLink
                    :to="`/products/${item.spuId}`"
                    class="block text-sm font-medium text-foreground hover:text-primary"
                  >
                    {{ item.spuTitle }}
                  </RouterLink>
                  <div class="flex flex-wrap items-center gap-1.5 text-xs text-muted-foreground">
                    <span>{{ item.skuName }}</span>
                    <Badge v-if="!item.available" variant="danger">已失效/缺货</Badge>
                    <span v-else class="tabular-nums">· 库存 {{ item.availableQty }}</span>
                  </div>
                </div>
              </div>

              <div class="flex items-center justify-between gap-4 sm:justify-end">
                <MoneyText :cents="item.unitPriceCents" class="text-sm font-semibold" />

                <div class="inline-flex items-center rounded-lg border border-border bg-card">
                  <Button
                    type="button"
                    variant="ghost"
                    size="icon"
                    class="h-7 w-7 rounded-r-none"
                    :disabled="item.quantity <= 1 || mutatingSkuId === item.skuId"
                    :data-testid="`cart-dec-${item.skuId}`"
                    @click="updateQuantity(item, item.quantity - 1)"
                  >
                    <Minus class="size-3" />
                  </Button>
                  <span
                    class="w-8 text-center text-xs font-medium tabular-nums"
                    :data-testid="`cart-qty-${item.skuId}`"
                  >
                    {{ item.quantity }}
                  </span>
                  <Button
                    type="button"
                    variant="ghost"
                    size="icon"
                    class="h-7 w-7 rounded-l-none"
                    :disabled="item.quantity >= item.availableQty || mutatingSkuId === item.skuId"
                    :data-testid="`cart-inc-${item.skuId}`"
                    @click="updateQuantity(item, item.quantity + 1)"
                  >
                    <Plus class="size-3" />
                  </Button>
                </div>

                <Button
                  type="button"
                  variant="ghost"
                  size="icon"
                  class="text-muted-foreground hover:text-danger"
                  :disabled="mutatingSkuId === item.skuId"
                  :aria-label="`删除 ${item.spuTitle}`"
                  :data-testid="`cart-remove-${item.skuId}`"
                  @click="removeItem(item)"
                >
                  <Trash2 class="size-4" />
                </Button>
              </div>
            </div>
          </CardContent>
        </Card>
      </div>

      <!-- Bottom Fixed Checkout Bar -->
      <div class="glass sticky bottom-18 z-20 rounded-2xl border border-border p-4 shadow-floating md:bottom-4">
        <div class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
          <div class="space-y-1">
            <div class="flex flex-wrap items-center gap-3 text-sm">
              <span class="text-muted-foreground">
                已选 <strong class="text-foreground tabular-nums" data-testid="cart-selected-count">{{ cart.summary.selectedCount }}</strong> 件
              </span>
              <span class="text-muted-foreground">
                合计：<MoneyText :cents="cart.summary.selectedSubtotalCents" data-testid="cart-selected-total" class="text-lg font-bold text-primary" />
              </span>
            </div>
            <p
              v-if="cart.summary.distinctMerchantCount > 1"
              data-testid="cart-split-hint"
              class="flex items-center gap-1 text-xs text-info"
            >
              <Split class="size-3.5" />
              <span>已选商品来自 {{ cart.summary.distinctMerchantCount }} 家商户，结算时将自动拆分为 {{ cart.summary.distinctMerchantCount }} 笔子订单合并支付</span>
            </p>
          </div>

          <Button
            type="button"
            class="h-11 px-6"
            :disabled="cart.summary.selectedCount === 0"
            data-testid="cart-checkout-btn"
            @click="router.push('/checkout')"
          >
            <ShoppingCart class="size-4" />
            去结算 ({{ cart.summary.selectedCount }})
          </Button>
        </div>
      </div>
    </template>
  </div>
</template>
