<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { Download, PackageCheck, RefreshCw, ShoppingBag, Truck } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  Drawer,
  DrawerBody,
  DrawerContent,
  DrawerDescription,
  DrawerHeader,
  DrawerTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
  Input,
  MoneyText,
  Pagination,
  Select,
  Skeleton,
  StatusBadge,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type {
  ExpressCarrierView,
  LogisticsTrackResponse,
  OrderDetailView,
  OrderStatus,
  OrderView,
  ShipmentDetailView,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const api = getAdminApi()
const auth = useAuthStore()

const loading = ref(true)
const errorMessage = ref('')
const orders = shallowRef<OrderView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20

const filters = reactive({
  status: '' as '' | OrderStatus,
  orderNo: '',
  merchantId: '',
})

const canReadShipments = computed(() => auth.hasPermission('mall:shipment:read'))
const canShip = computed(() => auth.hasPermission('mall:shipment:write'))

const detailOpen = ref(false)
const detailLoading = ref(false)
const orderDetail = shallowRef<OrderDetailView | null>(null)
const shipments = shallowRef<ShipmentDetailView[]>([])
const carriers = shallowRef<ExpressCarrierView[]>([])
const trackByShipment = reactive<Record<string, LogisticsTrackResponse>>({})
const trackLoading = reactive<Record<string, boolean>>({})

async function loadCarriers() {
  if (carriers.value.length > 0) return
  try {
    carriers.value = await api.listExpressCarriers({ showOnly: true })
  } catch {
    carriers.value = []
  }
}

function applyCarrierPreset(code: string | number) {
  const next = String(code)
  shipForm.carrierCode = next
  const match = carriers.value.find((c) => c.code === next)
  if (match) {
    shipForm.carrierName = match.name
  }
}

async function queryTracks(orderNo: string, shipmentNo: string, refresh = false) {
  trackLoading[shipmentNo] = true
  try {
    const res = await api.getShipmentTracks(orderNo, shipmentNo, refresh)
    trackByShipment[shipmentNo] = res
    if (res.delivered) {
      shipments.value = shipments.value.map((sp) =>
        sp.shipment.shipmentNo === shipmentNo
          ? { ...sp, shipment: { ...sp.shipment, status: res.shipmentStatus } }
          : sp,
      )
    }
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '查询物流轨迹失败')
  } finally {
    trackLoading[shipmentNo] = false
  }
}

const shipOpen = ref(false)
const shipError = ref('')
const shipForm = reactive({
  carrierCode: 'SF',
  carrierName: '顺丰速运',
  trackingNo: '',
  remark: '',
  quantities: {} as Record<string, string>,
})

const shippableItems = computed(() => {
  if (!orderDetail.value) return []
  return orderDetail.value.items
    .map((item) => ({
      item,
      remaining: Math.max(0, item.quantity - item.shippedQty - item.refundedQty),
    }))
    .filter((entry) => entry.remaining > 0)
})

const canOrderBeShipped = computed(() => {
  const status = orderDetail.value?.order.status
  return (
    canShip.value &&
    (status === 'PAID' || status === 'PARTIALLY_SHIPPED') &&
    shippableItems.value.length > 0
  )
})

async function fetchOrders() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listOrders({
      page: page.value,
      pageSize,
      status: filters.status || undefined,
      orderNo: filters.orderNo.trim() || undefined,
      merchantId: filters.merchantId.trim() || undefined,
    })
    orders.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载订单列表失败'
  } finally {
    loading.value = false
  }
}

function applyFilters() {
  page.value = 1
  void fetchOrders()
}

function resetFilters() {
  filters.status = ''
  filters.orderNo = ''
  filters.merchantId = ''
  page.value = 1
  void fetchOrders()
}

async function openDetail(order: OrderView) {
  detailOpen.value = true
  await loadDetail(order.orderNo)
}

async function loadDetail(orderNo: string) {
  detailLoading.value = true
  try {
    const [detail, shipList] = await Promise.all([
      api.getOrder(orderNo),
      canReadShipments.value ? api.listOrderShipments(orderNo) : Promise.resolve([]),
    ])
    orderDetail.value = detail
    shipments.value = shipList
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '加载订单详情失败')
  } finally {
    detailLoading.value = false
  }
}

function openShipModal() {
  shipError.value = ''
  shipForm.carrierCode = 'SF'
  shipForm.carrierName = '顺丰速运'
  shipForm.trackingNo = ''
  shipForm.remark = ''
  const nextQty: Record<string, string> = {}
  for (const entry of shippableItems.value) {
    nextQty[entry.item.id] = String(entry.remaining)
  }
  shipForm.quantities = nextQty
  shipOpen.value = true
  void loadCarriers()
}

async function handleCreateShipment() {
  if (!orderDetail.value) return
  shipError.value = ''
  const carrierCode = shipForm.carrierCode.trim()
  const carrierName = shipForm.carrierName.trim()
  const trackingNo = shipForm.trackingNo.trim()
  if (!carrierCode || !carrierName || !trackingNo) {
    shipError.value = '请填写物流编码、承运商名称和运单号'
    return
  }

  const itemsPayload: Array<{ orderItemId: string; quantity: number }> = []
  for (const entry of shippableItems.value) {
    const raw = String(shipForm.quantities[entry.item.id] ?? '0').trim()
    const qty = Number.parseInt(raw || '0', 10)
    if (!Number.isFinite(qty) || qty < 0) {
      shipError.value = `商品「${entry.item.skuName}」发货数量不合法`
      return
    }
    if (qty > entry.remaining) {
      shipError.value = `商品「${entry.item.skuName}」本次发货不能超过待发数量 ${entry.remaining}`
      return
    }
    if (qty > 0) {
      itemsPayload.push({ orderItemId: entry.item.id, quantity: qty })
    }
  }

  if (itemsPayload.length === 0) {
    shipError.value = '请至少选择一个商品并填写大于 0 的发货数量'
    return
  }

  try {
    await api.createShipment(orderDetail.value.order.orderNo, {
      carrierCode,
      carrierName,
      trackingNo,
      remark: shipForm.remark.trim() || null,
      items: itemsPayload,
    })
    toast.success(`包裹 ${trackingNo} 发货成功`)
    shipOpen.value = false
    await Promise.all([loadDetail(orderDetail.value.order.orderNo), fetchOrders()])
  } catch (error) {
    if (error instanceof ApiError) {
      shipError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    shipError.value = error instanceof Error ? error.message : '提交发货失败'
  }
}

const exportingCsv = ref(false)

async function handleExportOrdersCsv() {
  if (exportingCsv.value) return
  exportingCsv.value = true
  try {
    const res = await api.exportOrdersCsv({
      status: filters.status || undefined,
      merchantId: filters.merchantId.trim() || undefined,
    })
    toast.success(`已导出 ${res.filename}`)
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '导出订单明细 CSV 失败')
  } finally {
    exportingCsv.value = false
  }
}

onMounted(() => {
  void fetchOrders()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">订单与多包裹发货台</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          检索全平台订单、查看优惠分摊与结算快照，并支持按订单项拆包发货。
        </p>
      </div>

      <div class="flex items-center gap-2">
        <Button
          type="button"
          variant="outline"
          size="sm"
          :disabled="exportingCsv"
          data-testid="admin-export-orders-csv-btn"
          @click="handleExportOrdersCsv"
        >
          <Download class="size-4" />
          {{ exportingCsv ? '导出中...' : '导出订单明细 CSV' }}
        </Button>
        <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchOrders">
          <RefreshCw :class="{ 'animate-spin': loading }" />
          刷新订单
        </Button>
      </div>
    </div>

    <Card>
      <CardContent class="grid gap-3 p-4 sm:grid-cols-2 lg:grid-cols-4">
        <Select
          v-model="filters.status"
          :options="[
            { label: '全部状态', value: '' },
            { label: '待支付 (PENDING_PAYMENT)', value: 'PENDING_PAYMENT' },
            { label: '已支付 (PAID)', value: 'PAID' },
            { label: '部分发货 (PARTIALLY_SHIPPED)', value: 'PARTIALLY_SHIPPED' },
            { label: '已发货 (SHIPPED)', value: 'SHIPPED' },
            { label: '已完成 (COMPLETED)', value: 'COMPLETED' },
            { label: '已关闭 (CLOSED)', value: 'CLOSED' },
          ]"
        />
        <Input v-model="filters.orderNo" placeholder="订单号 orderNo" @keyup.enter="applyFilters" />
        <Input v-model="filters.merchantId" placeholder="商户 ID (可选)" @keyup.enter="applyFilters" />
        <div class="flex items-center gap-2">
          <Button type="button" size="sm" class="flex-1" @click="applyFilters">筛选</Button>
          <Button type="button" variant="outline" size="sm" @click="resetFilters">重置</Button>
        </div>
      </CardContent>
    </Card>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="fetchOrders" />

    <Card v-else>
      <CardHeader>
        <CardTitle>订单列表</CardTitle>
        <CardDescription>共 {{ total }} 笔订单</CardDescription>
      </CardHeader>

      <CardContent class="p-0">
        <div v-if="loading" class="space-y-2 p-5">
          <Skeleton v-for="i in 4" :key="i" class="h-12 w-full" />
        </div>

        <div v-else-if="orders.length === 0" class="p-5">
          <EmptyState
            title="暂无符合条件的订单"
            description="当会员完成下单或调整筛选条件后，订单将展示在此处。"
          >
            <template #icon>
              <ShoppingBag class="size-5" />
            </template>
          </EmptyState>
        </div>

        <div v-else class="overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>订单号</TableHead>
                <TableHead>商户 ID</TableHead>
                <TableHead class="text-right">商品总额</TableHead>
                <TableHead class="text-right">优惠总额</TableHead>
                <TableHead class="text-right">实付金额</TableHead>
                <TableHead>状态</TableHead>
                <TableHead>创建时间</TableHead>
                <TableHead class="text-right">操作</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="row in orders" :key="row.id">
                <TableCell>
                  <p class="font-mono text-xs font-medium text-foreground">{{ row.orderNo }}</p>
                  <p class="font-mono text-[11px] text-muted-foreground">支付单 {{ row.payOrderNo }}</p>
                </TableCell>
                <TableCell class="font-mono text-xs text-muted-foreground">
                  {{ row.merchantId === '0' ? '自营 (0)' : row.merchantId }}
                </TableCell>
                <TableCell class="text-right">
                  <MoneyText :cents="row.goodsAmountCents" />
                </TableCell>
                <TableCell class="text-right">
                  <MoneyText :cents="row.totalDiscountCents" />
                </TableCell>
                <TableCell class="text-right font-semibold">
                  <MoneyText :cents="row.payableAmountCents" />
                </TableCell>
                <TableCell>
                  <StatusBadge :status="row.status" />
                </TableCell>
                <TableCell>
                  <UtcDateTime :value="row.createdAt" />
                </TableCell>
                <TableCell class="text-right">
                  <Button type="button" variant="outline" size="sm" class="h-8 px-2.5 text-xs" @click="openDetail(row)">
                    详情与发货
                  </Button>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </div>

        <Pagination
          v-model:page="page"
          :page-size="pageSize"
          :total="total"
          :disabled="loading"
          @change="fetchOrders"
        />
      </CardContent>
    </Card>

    <!-- Order Detail Drawer -->
    <Drawer v-model:open="detailOpen">
      <DrawerContent size="xl">
        <DrawerHeader>
          <DrawerTitle class="text-base font-semibold">
            订单详情 · {{ orderDetail?.order.orderNo }}
          </DrawerTitle>
          <DrawerDescription class="text-xs text-muted-foreground">
            包含商品明细、优惠分摊（mall_order_promo_allocation）、结算快照与已发包裹记录
          </DrawerDescription>
        </DrawerHeader>

        <DrawerBody class="space-y-6">
          <div v-if="detailLoading" class="space-y-3">
            <Skeleton class="h-24 w-full" />
            <Skeleton class="h-36 w-full" />
          </div>

          <template v-else-if="orderDetail">
            <div class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border bg-muted/40 p-4">
              <div class="space-y-1">
                <div class="flex items-center gap-2">
                  <StatusBadge :status="orderDetail.order.status" />
                  <span class="text-xs text-muted-foreground">
                    收件人：{{ orderDetail.order.receiverName }} ({{ orderDetail.order.receiverMobile }})
                  </span>
                </div>
                <p class="text-xs text-muted-foreground">{{ orderDetail.order.receiverAddress }}</p>
              </div>
              <Button
                v-if="canOrderBeShipped"
                type="button"
                size="sm"
                data-testid="open-ship-modal-btn"
                @click="openShipModal"
              >
                <Truck class="size-4" />
                多包裹发货
              </Button>
            </div>

            <!-- Financial & Settlement Snapshot -->
            <div class="grid gap-3 sm:grid-cols-3">
              <div class="rounded-xl border border-border p-3.5">
                <p class="text-xs text-muted-foreground">实付 / 运费</p>
                <p class="mt-1 text-base font-semibold">
                  <MoneyText :cents="orderDetail.order.payableAmountCents" />
                </p>
                <p class="mt-0.5 text-xs text-muted-foreground">
                  含运费 <MoneyText :cents="orderDetail.order.shippingAmountCents" /> · 已退
                  <MoneyText :cents="orderDetail.order.refundedAmountCents" />
                </p>
              </div>
              <div class="rounded-xl border border-border p-3.5">
                <p class="text-xs text-muted-foreground">优惠承担拆解</p>
                <p class="mt-1 text-base font-semibold">
                  <MoneyText :cents="orderDetail.order.totalDiscountCents" />
                </p>
                <p class="mt-0.5 text-xs text-muted-foreground">
                  平台 <MoneyText :cents="orderDetail.order.platformDiscountCents" /> · 商户
                  <MoneyText :cents="orderDetail.order.merchantDiscountCents" />
                </p>
              </div>
              <div class="rounded-xl border border-border p-3.5">
                <p class="text-xs text-muted-foreground">结算快照</p>
                <p class="mt-1 font-mono text-xs font-medium text-foreground">
                  {{ orderDetail.order.settlementLedgerTxId ? `TX #${orderDetail.order.settlementLedgerTxId}` : '未结算' }}
                </p>
                <p class="mt-0.5 text-xs text-muted-foreground">
                  平台补贴 <MoneyText :cents="orderDetail.order.settledPlatformPromoCents" /> · 佣金
                  <MoneyText :cents="orderDetail.order.settledCommissionCents" />
                </p>
              </div>
            </div>

            <!-- Items -->
            <div class="space-y-2">
              <h3 class="text-sm font-semibold text-foreground">商品明细</h3>
              <div class="overflow-x-auto rounded-xl border border-border">
                <Table>
                  <TableHeader>
                    <TableRow>
                      <TableHead>商品 / SKU</TableHead>
                      <TableHead class="text-right">单价</TableHead>
                      <TableHead class="text-right">下单</TableHead>
                      <TableHead class="text-right">已发</TableHead>
                      <TableHead class="text-right">已退</TableHead>
                      <TableHead class="text-right">实付小计</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    <TableRow v-for="item in orderDetail.items" :key="item.id">
                      <TableCell>
                        <p class="font-medium text-foreground">{{ item.spuTitle }}</p>
                        <p class="text-xs text-muted-foreground">{{ item.skuName }} (SKU {{ item.skuId }})</p>
                      </TableCell>
                      <TableCell class="text-right">
                        <MoneyText :cents="item.unitPriceCents" />
                      </TableCell>
                      <TableCell class="text-right tabular-nums">{{ item.quantity }}</TableCell>
                      <TableCell class="text-right tabular-nums">{{ item.shippedQty }}</TableCell>
                      <TableCell class="text-right tabular-nums">{{ item.refundedQty }}</TableCell>
                      <TableCell class="text-right font-medium">
                        <MoneyText :cents="item.payableAmountCents" />
                      </TableCell>
                    </TableRow>
                  </TableBody>
                </Table>
              </div>
            </div>

            <!-- Promo Allocations -->
            <div class="space-y-2">
              <h3 class="text-sm font-semibold text-foreground">
                优惠分摊明细（mall_order_promo_allocation）
              </h3>
              <div class="overflow-x-auto rounded-xl border border-border">
                <Table>
                  <TableHeader>
                    <TableRow>
                      <TableHead>类型 / 券号</TableHead>
                      <TableHead>出资方</TableHead>
                      <TableHead class="text-right">总优惠</TableHead>
                      <TableHead class="text-right">平台承担</TableHead>
                      <TableHead class="text-right">商户承担</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    <TableRow v-if="orderDetail.promoAllocations.length === 0">
                      <TableCell colspan="5" class="py-4 text-center text-xs text-muted-foreground">
                        本订单未使用优惠分摊
                      </TableCell>
                    </TableRow>
                    <TableRow v-for="alloc in orderDetail.promoAllocations" :key="alloc.id">
                      <TableCell>
                        <Badge variant="outline">{{ alloc.promoType }}</Badge>
                        <span v-if="alloc.couponNo" class="ml-1.5 font-mono text-xs text-muted-foreground">
                          {{ alloc.couponNo }}
                        </span>
                      </TableCell>
                      <TableCell>
                        <Badge variant="neutral">{{ alloc.fundingParty }} ({{ alloc.platformShareBps }} bps)</Badge>
                      </TableCell>
                      <TableCell class="text-right"><MoneyText :cents="alloc.totalDiscountCents" /></TableCell>
                      <TableCell class="text-right"><MoneyText :cents="alloc.platformBearCents" /></TableCell>
                      <TableCell class="text-right"><MoneyText :cents="alloc.merchantBearCents" /></TableCell>
                    </TableRow>
                  </TableBody>
                </Table>
              </div>
            </div>

            <!-- Shipments -->
            <div class="space-y-2">
              <h3 class="text-sm font-semibold text-foreground">已发包裹记录</h3>
              <div v-if="shipments.length === 0" class="rounded-xl border border-border p-4 text-xs text-muted-foreground">
                暂无物流包裹记录
              </div>
              <div v-else class="space-y-2.5">
                <div
                  v-for="sp in shipments"
                  :key="sp.shipment.id"
                  class="rounded-xl border border-border bg-card p-3.5 text-xs"
                >
                  <div class="flex flex-wrap items-center justify-between gap-2">
                    <div class="flex items-center gap-2">
                      <PackageCheck class="size-4 text-primary" />
                      <span class="font-semibold text-foreground">{{ sp.shipment.carrierName }}</span>
                      <span class="font-mono text-muted-foreground">{{ sp.shipment.trackingNo }}</span>
                      <StatusBadge :status="sp.shipment.status" />
                    </div>
                    <div class="flex items-center gap-2">
                      <UtcDateTime :value="sp.shipment.shippedAt" />
                      <Button
                        v-if="orderDetail"
                        type="button"
                        size="sm"
                        variant="outline"
                        :disabled="trackLoading[sp.shipment.shipmentNo]"
                        :data-testid="`admin-query-tracks-${sp.shipment.shipmentNo}`"
                        @click="queryTracks(orderDetail.order.orderNo, sp.shipment.shipmentNo, !!trackByShipment[sp.shipment.shipmentNo])"
                      >
                        {{ trackByShipment[sp.shipment.shipmentNo] ? '刷新轨迹' : '查询轨迹' }}
                      </Button>
                    </div>
                  </div>
                  <p class="mt-1.5 text-muted-foreground">
                    包裹号 {{ sp.shipment.shipmentNo }} · 包含 {{ sp.items.length }} 个明细行
                    <span v-if="sp.shipment.remark">· {{ sp.shipment.remark }}</span>
                  </p>
                  <div
                    v-if="trackByShipment[sp.shipment.shipmentNo]"
                    :data-testid="`admin-tracks-${sp.shipment.shipmentNo}`"
                    class="mt-2 space-y-1 rounded-lg border border-border bg-muted/40 p-2.5"
                  >
                    <div class="flex items-center justify-between text-[11px] text-muted-foreground">
                      <span>物流节点（{{ trackByShipment[sp.shipment.shipmentNo]!.tracks.length }}）</span>
                      <span v-if="trackByShipment[sp.shipment.shipmentNo]!.phoneTail4">
                        手机尾号：{{ trackByShipment[sp.shipment.shipmentNo]!.phoneTail4 }}
                      </span>
                    </div>
                    <p
                      v-for="(node, idx) in trackByShipment[sp.shipment.shipmentNo]!.tracks.slice(0, 3)"
                      :key="idx"
                      class="text-[11px] text-foreground"
                    >
                      {{ node.occurredAt }} · {{ node.context }}
                    </p>
                  </div>
                </div>
              </div>
            </div>
          </template>
        </DrawerBody>
      </DrawerContent>
    </Drawer>

    <!-- Multi-package Shipment Modal -->
    <Dialog v-model:open="shipOpen">
      <DialogContent class="max-w-xl">
        <DialogHeader>
          <DialogTitle class="text-base font-semibold">创建物流包裹发货</DialogTitle>
          <DialogDescription class="text-xs text-muted-foreground">
            订单 {{ orderDetail?.order.orderNo }} · 可按订单项部分或全量发货
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4">
          <div v-if="carriers.length > 0" class="space-y-1">
            <label class="text-xs font-medium text-foreground">常用快递预设</label>
            <Select
              :model-value="shipForm.carrierCode"
              :options="carriers.slice(0, 50).map((c) => ({ label: `${c.name} (${c.code})`, value: c.code }))"
              data-testid="admin-carrier-preset"
              @update:model-value="applyCarrierPreset"
            />
          </div>
          <div class="grid gap-3 sm:grid-cols-3">
            <div class="space-y-1">
              <label class="text-xs font-medium text-foreground">承运商编码 *</label>
              <Input v-model="shipForm.carrierCode" placeholder="SF" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium text-foreground">承运商名称 *</label>
              <Input v-model="shipForm.carrierName" placeholder="顺丰速运" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-medium text-foreground">物流单号 *</label>
              <Input v-model="shipForm.trackingNo" placeholder="SF1234567890" data-testid="ship-tracking-input" />
            </div>
          </div>

          <div class="space-y-2">
            <p class="text-xs font-semibold text-foreground">选择待发货商品与数量</p>
            <div class="divide-y divide-border rounded-xl border border-border">
              <div
                v-for="entry in shippableItems"
                :key="entry.item.id"
                class="flex items-center justify-between gap-3 p-3 text-xs"
              >
                <div class="min-w-0 flex-1">
                  <p class="truncate font-medium text-foreground">{{ entry.item.spuTitle }} · {{ entry.item.skuName }}</p>
                  <p class="text-muted-foreground">待发数量：{{ entry.remaining }}</p>
                </div>
                <Input
                  v-model="shipForm.quantities[entry.item.id]"
                  type="number"
                  min="0"
                  :max="entry.remaining"
                  class="w-24 text-right tabular-nums"
                />
              </div>
            </div>
          </div>

          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">发货备注</label>
            <Input v-model="shipForm.remark" placeholder="可选备注" />
          </div>

          <p
            v-if="shipError"
            role="alert"
            class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ shipError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="shipOpen = false">取消</Button>
          <IdempotentButton data-testid="ship-submit-btn" :action="handleCreateShipment">
            确认发货
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>
