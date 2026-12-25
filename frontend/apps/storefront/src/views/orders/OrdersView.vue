<script setup lang="ts">
import { onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { ChevronRight, Package, RefreshCw, Search, Store } from '@lucide/vue'
import {
  Button,
  Card,
  CardContent,
  EmptyState,
  ErrorState,
  Input,
  MoneyText,
  Pagination,
  Skeleton,
  StatusBadge,
  UtcDateTime,
} from '@ledgermall/ui'
import type { OrderStatus, OrderView } from '@/api/storefrontClient'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { formatMerchantLabel } from '@/utils/cart'

const router = useRouter()
const api = getStorefrontApi()
const auth = useMemberAuthStore()

const STATUS_TABS: Array<{ key: '' | OrderStatus; label: string }> = [
  { key: '', label: '全部' },
  { key: 'PENDING_PAYMENT', label: '待支付' },
  { key: 'PAID', label: '待发货' },
  { key: 'PICKUP_PENDING_VERIFY', label: '待自提核销' },
  { key: 'SHIPPED', label: '待收货' },
  { key: 'COMPLETED', label: '已完成' },
  { key: 'CLOSED', label: '已关闭' },
]

const loading = ref(true)
const errorMessage = ref('')
const orders = shallowRef<OrderView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 10

const filters = reactive({
  status: '' as '' | OrderStatus,
  orderNo: '',
})

async function fetchOrders() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listMyOrders({
      page: page.value,
      pageSize,
      status: filters.status || undefined,
      orderNo: filters.orderNo.trim() || undefined,
    })
    orders.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载我的订单失败'
  } finally {
    loading.value = false
  }
}

function selectStatus(status: '' | OrderStatus) {
  filters.status = status
  page.value = 1
  void fetchOrders()
}

function handleSearch() {
  page.value = 1
  void fetchOrders()
}

watch(page, () => {
  void fetchOrders()
})

onMounted(() => {
  void fetchOrders()
})
</script>

<template>
  <div class="space-y-5">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="text-xl font-semibold tracking-tight text-foreground">我的订单</h1>
        <p class="mt-0.5 text-xs text-muted-foreground">
          追踪待支付、发货包裹、确认收货与售后退款全流程。
        </p>
      </div>
      <Button type="button" variant="outline" size="sm" @click="fetchOrders">
        <RefreshCw class="size-3.5" />
        刷新订单
      </Button>
    </div>

    <!-- Status Tabs & Search -->
    <div class="flex flex-col gap-3 rounded-2xl border border-border bg-card p-4 shadow-panel sm:flex-row sm:items-center sm:justify-between">
      <div class="no-scrollbar flex items-center gap-1.5 overflow-x-auto pb-1 sm:flex-wrap sm:pb-0">
        <Button
          v-for="tab in STATUS_TABS"
          :key="tab.key || 'ALL'"
          type="button"
          size="sm"
          class="shrink-0"
          :variant="filters.status === tab.key ? 'default' : 'outline'"
          :data-testid="`order-tab-${tab.key || 'ALL'}`"
          @click="selectStatus(tab.key)"
        >
          {{ tab.label }}
        </Button>
      </div>

      <form class="flex w-full items-center gap-2 sm:w-auto" @submit.prevent="handleSearch">
        <div class="relative flex-1 sm:flex-initial">
          <Search class="pointer-events-none absolute top-2.5 left-3 size-4 text-muted-foreground" />
          <Input
            v-model="filters.orderNo"
            placeholder="搜索订单号"
            class="h-9 w-full pl-9 sm:w-48"
          />
        </div>
        <Button type="submit" size="sm" variant="secondary" class="shrink-0">查询</Button>
      </form>
    </div>

    <div v-if="loading" class="space-y-3">
      <Skeleton v-for="n in 4" :key="n" class="h-28 w-full rounded-2xl" />
    </div>

    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchOrders" />

    <EmptyState
      v-else-if="orders.length === 0"
      title="暂无订单记录"
      description="去商城挑选商品下单后即可在此查看进度。"
    >
      <template #action>
        <Button type="button" @click="router.push('/')">去逛逛</Button>
      </template>
    </EmptyState>

    <template v-else>
      <div class="space-y-3">
        <Card
          v-for="ord in orders"
          :key="ord.orderNo"
          :data-testid="`order-card-${ord.orderNo}`"
          class="rounded-2xl border border-border shadow-panel transition-colors hover:border-primary/40"
        >
          <CardContent class="flex flex-col gap-3 p-4 sm:flex-row sm:items-center sm:justify-between">
            <div class="space-y-1.5">
              <div class="flex flex-wrap items-center gap-2">
                <Package class="size-4 text-primary" />
                <span class="font-mono text-sm font-semibold text-foreground">{{ ord.orderNo }}</span>
                <StatusBadge :status="ord.status" :data-testid="`order-status-${ord.orderNo}`" />
              </div>
              <div class="flex flex-wrap items-center gap-3 text-xs text-muted-foreground">
                <span class="inline-flex items-center gap-1">
                  <Store class="size-3.5" />
                  {{ formatMerchantLabel(ord.merchantId, auth.deploymentPath) }}
                </span>
                <span class="font-mono">支付单：{{ ord.payOrderNo }}</span>
                <UtcDateTime :value="ord.createdAt" />
              </div>
            </div>

            <div class="flex items-center justify-between gap-3 sm:justify-end">
              <div class="text-right">
                <div class="text-[11px] text-muted-foreground">实付金额</div>
                <MoneyText :cents="ord.payableAmountCents" class="text-base font-bold text-foreground" />
              </div>

              <div class="flex flex-wrap items-center gap-2">
                <RouterLink v-if="ord.status === 'PENDING_PAYMENT'" :to="`/pay/${ord.payOrderNo}`">
                  <Button type="button" size="sm" class="min-h-9">去支付</Button>
                </RouterLink>
                <RouterLink :to="`/orders/${ord.orderNo}`">
                  <Button type="button" variant="outline" size="sm" class="min-h-9" :data-testid="`order-detail-link-${ord.orderNo}`">
                    订单详情
                    <ChevronRight class="size-3.5" />
                  </Button>
                </RouterLink>
              </div>
            </div>
          </CardContent>
        </Card>
      </div>

      <Pagination v-model:page="page" :total="total" :page-size="pageSize" />
    </template>
  </div>
</template>
