<script setup lang="ts">
import { onMounted, reactive, ref, shallowRef } from 'vue'
import { Download, Eye, PackageCheck, RefreshCw, ShoppingBag, Truck } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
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
  OrderItemView,
  OrderStatus,
  OrderView,
  ShipmentDetailView,
} from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'

interface SelectableShipLine {
  orderItemId: string
  skuName: string
  spuTitle: string
  maxShippable: number
  selected: boolean
  quantity: string
}

const api = getMerchantApi()

const loading = ref(true)
const errorMessage = ref('')
const orders = shallowRef<OrderView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20

const filters = reactive({
  status: '' as '' | OrderStatus,
  orderNo: '',
  payOrderNo: '',
})

const detailOpen = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const selectedOrder = shallowRef<OrderView | null>(null)
const selectedOrderDetail = shallowRef<OrderDetailView | null>(null)
const selectedShipments = shallowRef<ShipmentDetailView[]>([])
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
      selectedShipments.value = selectedShipments.value.map((pkg) =>
        pkg.shipment.shipmentNo === shipmentNo
          ? { ...pkg, shipment: { ...pkg.shipment, status: res.shipmentStatus } }
          : pkg,
      )
    }
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '查询物流轨迹失败')
  } finally {
    trackLoading[shipmentNo] = false
  }
}

const shipOpen = ref(false)
const shipLoading = ref(false)
const shipError = ref('')
const shipTargetOrderNo = ref('')
const shipForm = reactive({
  carrierCode: 'SF',
  carrierName: '顺丰速运',
  trackingNo: '',
  remark: '',
  lines: [] as SelectableShipLine[],
})

function computeShippable(item: OrderItemView): number {
  return Math.max(0, item.quantity - item.shippedQty - item.refundedQty)
}

async function fetchOrders() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listOrders({
      page: page.value,
      pageSize,
      status: filters.status || undefined,
      orderNo: filters.orderNo.trim() || undefined,
      payOrderNo: filters.payOrderNo.trim() || undefined,
    })
    orders.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = error instanceof ApiError ? error.message : '加载订单列表失败'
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
  filters.payOrderNo = ''
  applyFilters()
}

async function loadOrderDetailAndShipments(orderNo: string) {
  detailLoading.value = true
  detailError.value = ''
  try {
    const [detail, shipments] = await Promise.all([
      api.getOrder(orderNo),
      api.listOrderShipments(orderNo),
    ])
    selectedOrderDetail.value = detail
    selectedOrder.value = detail.order
    selectedShipments.value = shipments
  } catch (error) {
    detailError.value = error instanceof ApiError ? error.message : '加载订单详情与包裹失败'
  } finally {
    detailLoading.value = false
  }
}

async function openDetail(order: OrderView) {
  selectedOrder.value = order
  selectedOrderDetail.value = null
  selectedShipments.value = []
  detailOpen.value = true
  await loadOrderDetailAndShipments(order.orderNo)
}

async function openShipModal(order: OrderView) {
  shipTargetOrderNo.value = order.orderNo
  shipForm.carrierCode = 'SF'
  shipForm.carrierName = '顺丰速运'
  shipForm.trackingNo = ''
  shipForm.remark = ''
  shipForm.lines = []
  shipError.value = ''
  shipLoading.value = true
  shipOpen.value = true
  void loadCarriers()
  try {
    const detail = await api.getOrder(order.orderNo)
    const selectable: SelectableShipLine[] = []
    for (const item of detail.items) {
      if (item.itemType !== 'PHYSICAL') continue
      const remaining = computeShippable(item)
      if (remaining > 0) {
        selectable.push({
          orderItemId: item.id,
          skuName: item.skuName,
          spuTitle: item.spuTitle,
          maxShippable: remaining,
          selected: true,
          quantity: String(remaining),
        })
      }
    }
    shipForm.lines = selectable
    if (selectable.length === 0) {
      shipError.value = '当前订单无可发货实物订单项'
    }
  } catch (error) {
    shipError.value = error instanceof ApiError ? error.message : '读取可发货订单项失败'
  } finally {
    shipLoading.value = false
  }
}

function canShip(order: OrderView): boolean {
  return order.status === 'PAID' || order.status === 'PARTIALLY_SHIPPED'
}

async function handleCreateShipment() {
  shipError.value = ''
  if (!shipForm.carrierCode.trim() || !shipForm.carrierName.trim() || !shipForm.trackingNo.trim()) {
    shipError.value = '请填写物流公司编码、名称与运单号'
    return
  }
  const items = []
  for (const line of shipForm.lines) {
    if (!line.selected) continue
    const qty = Number(line.quantity)
    if (!Number.isInteger(qty) || qty <= 0 || qty > line.maxShippable) {
      shipError.value = `订单项 ${line.skuName} 发货数量必须在 1 ~ ${line.maxShippable} 之间`
      return
    }
    items.push({
      orderItemId: line.orderItemId,
      quantity: qty,
    })
  }
  if (items.length === 0) {
    shipError.value = '请至少勾选一条订单项进行发货'
    return
  }

  try {
    const shipment = await api.createShipment(shipTargetOrderNo.value, {
      carrierCode: shipForm.carrierCode.trim(),
      carrierName: shipForm.carrierName.trim(),
      trackingNo: shipForm.trackingNo.trim(),
      remark: shipForm.remark.trim() || null,
      items,
    })
    toast.success(`包裹 ${shipment.shipment.shipmentNo} 发货成功`)
    shipOpen.value = false
    await fetchOrders()
    if (detailOpen.value && selectedOrder.value?.orderNo === shipTargetOrderNo.value) {
      await loadOrderDetailAndShipments(shipTargetOrderNo.value)
    }
  } catch (error) {
    if (error instanceof ApiError) {
      shipError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    shipError.value = error instanceof Error ? error.message : '发货失败'
  }
}

const exportingCsv = ref(false)

async function handleExportOrdersCsv() {
  if (exportingCsv.value) return
  exportingCsv.value = true
  try {
    const res = await api.exportOrdersCsv({
      status: filters.status || undefined,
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
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">订单与多包裹发货</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          仅展示归属当前商户的子订单，支持查看订单明细、真实包裹追踪及勾选订单项进行拆单发货。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <Button
          type="button"
          variant="outline"
          size="sm"
          :disabled="exportingCsv"
          data-testid="merchant-export-orders-csv-btn"
          @click="handleExportOrdersCsv"
        >
          <Download class="size-4" />
          {{ exportingCsv ? '导出中...' : '导出订单明细 CSV' }}
        </Button>
        <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchOrders">
          <RefreshCw :class="{ 'animate-spin': loading }" />
          刷新
        </Button>
      </div>
    </div>

    <!-- Filters -->
    <Card>
      <CardContent class="grid gap-3 p-4 sm:grid-cols-2 lg:grid-cols-4">
        <Select
          v-model="filters.status"
          data-testid="filter-order-status"
          :options="[
            { label: '全部订单状态', value: '' },
            { label: '待支付 (PENDING_PAYMENT)', value: 'PENDING_PAYMENT' },
            { label: '已支付待发货 (PAID)', value: 'PAID' },
            { label: '部分发货 (PARTIALLY_SHIPPED)', value: 'PARTIALLY_SHIPPED' },
            { label: '已发货 (SHIPPED)', value: 'SHIPPED' },
            { label: '已完成 (COMPLETED)', value: 'COMPLETED' },
            { label: '已关闭 (CLOSED)', value: 'CLOSED' },
          ]"
        />
        <Input v-model="filters.orderNo" placeholder="子订单号 (orderNo)" @keyup.enter="applyFilters" />
        <Input v-model="filters.payOrderNo" placeholder="支付单号 (payOrderNo)" @keyup.enter="applyFilters" />
        <div class="flex gap-2">
          <Button type="button" class="flex-1" @click="applyFilters">筛选</Button>
          <Button type="button" variant="outline" @click="resetFilters">重置</Button>
        </div>
      </CardContent>
    </Card>

    <!-- Table -->
    <Card>
      <CardContent class="p-0">
        <div v-if="loading" class="space-y-3 p-6">
          <Skeleton class="h-10 w-full" />
          <Skeleton class="h-10 w-full" />
          <Skeleton class="h-10 w-full" />
        </div>
        <div v-else-if="errorMessage" class="p-6">
          <ErrorState :message="errorMessage" @retry="fetchOrders" />
        </div>
        <div v-else-if="orders.length === 0" class="p-6">
          <EmptyState title="暂无本店子订单" description="买家下单并支付后，子订单会实时出现于此列表" :icon="ShoppingBag" />
        </div>
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>子订单号 / 支付单</TableHead>
              <TableHead>收货人</TableHead>
              <TableHead>实付金额</TableHead>
              <TableHead>订单状态</TableHead>
              <TableHead>创建时间</TableHead>
              <TableHead class="text-right">操作</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="order in orders" :key="order.id" :data-testid="`order-row-${order.orderNo}`">
              <TableCell>
                <div class="font-mono text-xs font-semibold text-foreground">{{ order.orderNo }}</div>
                <div class="font-mono text-[11px] text-muted-foreground">支付 {{ order.payOrderNo }}</div>
              </TableCell>
              <TableCell class="text-xs">
                <p class="font-medium text-foreground">{{ order.receiverName }}</p>
                <p class="text-muted-foreground">{{ order.receiverMobile }}</p>
              </TableCell>
              <TableCell class="text-xs font-medium">
                <MoneyText :cents="order.payableAmountCents" />
              </TableCell>
              <TableCell>
                <StatusBadge :status="order.status" :data-testid="`order-status-${order.orderNo}`" />
              </TableCell>
              <TableCell class="text-xs">
                <UtcDateTime :value="order.createdAt" />
              </TableCell>
              <TableCell class="text-right">
                <div class="inline-flex items-center gap-2">
                  <Button
                    v-if="canShip(order)"
                    type="button"
                    size="sm"
                    :data-testid="`ship-order-${order.orderNo}`"
                    @click="openShipModal(order)"
                  >
                    <Truck class="size-3.5" />
                    拆单发货
                  </Button>
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    :data-testid="`detail-order-${order.orderNo}`"
                    @click="openDetail(order)"
                  >
                    <Eye class="size-3.5" />
                    详情与包裹
                  </Button>
                </div>
              </TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </CardContent>
    </Card>

    <Pagination
      v-if="total > pageSize"
      v-model:page="page"
      :total="total"
      :page-size="pageSize"
      @update:page="fetchOrders"
    />

    <!-- Detail Drawer -->
    <Drawer v-model:open="detailOpen">
      <DrawerContent>
        <DrawerHeader>
          <DrawerTitle>子订单 {{ selectedOrder?.orderNo }}</DrawerTitle>
          <DrawerDescription>支付单：{{ selectedOrder?.payOrderNo }}</DrawerDescription>
        </DrawerHeader>
        <DrawerBody class="space-y-4">
          <div v-if="detailLoading" class="space-y-2">
            <Skeleton class="h-20 w-full" />
            <Skeleton class="h-24 w-full" />
          </div>
          <ErrorState
            v-else-if="detailError"
            :description="detailError"
            @retry="() => { if (selectedOrder) void loadOrderDetailAndShipments(selectedOrder.orderNo) }"
          />
          <template v-else-if="selectedOrderDetail">
            <div class="grid grid-cols-2 gap-3 rounded-xl border border-border p-4 text-xs">
              <div>
                <p class="text-muted-foreground">订单状态</p>
                <div class="mt-1"><StatusBadge :status="selectedOrderDetail.order.status" /></div>
              </div>
              <div>
                <p class="text-muted-foreground">实付 / 已退金额</p>
                <p class="mt-1 font-medium">
                  <MoneyText :cents="selectedOrderDetail.order.payableAmountCents" /> /
                  <MoneyText :cents="selectedOrderDetail.order.refundedAmountCents" />
                </p>
              </div>
              <div class="col-span-2">
                <p class="text-muted-foreground">收货信息</p>
                <p class="mt-1 text-foreground">
                  {{ selectedOrderDetail.order.receiverName }} ({{ selectedOrderDetail.order.receiverMobile }})
                  · {{ selectedOrderDetail.order.receiverAddress }}
                </p>
              </div>
            </div>

            <div class="space-y-2">
              <h3 class="text-sm font-semibold text-foreground">订单商品明细</h3>
              <div
                v-for="item in selectedOrderDetail.items"
                :key="item.id"
                class="rounded-xl border border-border p-3 text-xs"
              >
                <div class="flex items-center justify-between gap-2">
                  <span class="font-medium text-foreground">{{ item.spuTitle }} · {{ item.skuName }}</span>
                  <MoneyText :cents="item.payableAmountCents" />
                </div>
                <div class="mt-1 flex flex-wrap gap-3 text-muted-foreground">
                  <span>下单 x{{ item.quantity }}</span>
                  <span>已发 x{{ item.shippedQty }}</span>
                  <span>已退 x{{ item.refundedQty }}</span>
                  <Badge variant="outline">{{ item.itemType }}</Badge>
                </div>
              </div>
            </div>

            <div class="space-y-2">
              <div class="flex items-center justify-between">
                <h3 class="text-sm font-semibold text-foreground">已发出包裹记录</h3>
                <Badge variant="outline">{{ selectedShipments.length }} 个包裹</Badge>
              </div>
              <div
                v-if="selectedShipments.length === 0"
                class="rounded-lg border border-border bg-muted/30 p-3 text-xs text-muted-foreground"
              >
                当前尚无已发包裹记录。
              </div>
              <div
                v-for="pkg in selectedShipments"
                :key="pkg.shipment.id"
                :data-testid="`order-shipment-card-${pkg.shipment.shipmentNo}`"
                class="rounded-xl border border-border p-3 text-xs"
              >
                <div class="flex items-center justify-between gap-2">
                  <span class="font-mono font-medium">{{ pkg.shipment.shipmentNo }}</span>
                  <div class="flex items-center gap-2">
                    <StatusBadge :status="pkg.shipment.status" />
                    <Button
                      type="button"
                      size="sm"
                      variant="outline"
                      :disabled="trackLoading[pkg.shipment.shipmentNo]"
                      :data-testid="`merchant-query-tracks-${pkg.shipment.shipmentNo}`"
                      @click="queryTracks(selectedOrderDetail.order.orderNo, pkg.shipment.shipmentNo, !!trackByShipment[pkg.shipment.shipmentNo])"
                    >
                      {{ trackByShipment[pkg.shipment.shipmentNo] ? '刷新轨迹' : '查询轨迹' }}
                    </Button>
                  </div>
                </div>
                <p class="mt-1 text-muted-foreground">
                  {{ pkg.shipment.carrierName }} ({{ pkg.shipment.carrierCode }}) · 单号 {{ pkg.shipment.trackingNo }}
                </p>
                <div class="mt-1.5 flex flex-wrap gap-2">
                  <Badge v-for="si in pkg.items" :key="si.id" variant="outline">
                    订单项 #{{ si.orderItemId }} × {{ si.quantity }}
                  </Badge>
                </div>
                <div
                  v-if="trackByShipment[pkg.shipment.shipmentNo]"
                  :data-testid="`merchant-tracks-${pkg.shipment.shipmentNo}`"
                  class="mt-2 space-y-1 rounded-lg border border-border bg-muted/40 p-2.5"
                >
                  <div class="flex items-center justify-between text-[11px] text-muted-foreground">
                    <span>最新轨迹（{{ trackByShipment[pkg.shipment.shipmentNo]!.tracks.length }}）</span>
                    <span v-if="trackByShipment[pkg.shipment.shipmentNo]!.phoneTail4">
                      手机尾号：{{ trackByShipment[pkg.shipment.shipmentNo]!.phoneTail4 }}
                    </span>
                  </div>
                  <p
                    v-for="(node, idx) in trackByShipment[pkg.shipment.shipmentNo]!.tracks.slice(0, 3)"
                    :key="idx"
                    class="text-[11px] text-foreground"
                  >
                    {{ node.occurredAt }} · {{ node.context }}
                  </p>
                </div>
              </div>
            </div>

            <Button
              v-if="canShip(selectedOrderDetail.order)"
              type="button"
              class="w-full"
              @click="() => { detailOpen = false; void openShipModal(selectedOrderDetail!.order) }"
            >
              <PackageCheck class="size-4" />
              新建拆单发货包裹
            </Button>
          </template>
        </DrawerBody>
      </DrawerContent>
    </Drawer>

    <!-- Split Shipment Modal -->
    <Dialog v-model:open="shipOpen">
      <DialogContent class="max-w-lg">
        <DialogHeader>
          <DialogTitle>拆单发货 · {{ shipTargetOrderNo }}</DialogTitle>
          <DialogDescription>勾选待发货订单项并指定数量（系统自动校验不超可发数量），提交生成快递包裹。</DialogDescription>
        </DialogHeader>
        <div class="space-y-4">
          <div v-if="carriers.length > 0" class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">常用快递快速选择</label>
            <Select
              :model-value="shipForm.carrierCode"
              :options="carriers.slice(0, 50).map((c) => ({ label: `${c.name} (${c.code})`, value: c.code }))"
              data-testid="merchant-carrier-preset"
              @update:model-value="applyCarrierPreset"
            />
          </div>
          <div class="grid gap-3 sm:grid-cols-2">
            <div class="space-y-1.5">
              <label for="ship-carrier-code" class="text-xs font-medium text-foreground">物流编码 *</label>
              <Input id="ship-carrier-code" v-model="shipForm.carrierCode" data-testid="ship-carrier-code" placeholder="SF" />
            </div>
            <div class="space-y-1.5">
              <label for="ship-carrier-name" class="text-xs font-medium text-foreground">物流公司名称 *</label>
              <Input id="ship-carrier-name" v-model="shipForm.carrierName" data-testid="ship-carrier-name" placeholder="顺丰速运" />
            </div>
          </div>
          <div class="space-y-1.5">
            <label for="ship-tracking-no" class="text-xs font-medium text-foreground">运单号 *</label>
            <Input id="ship-tracking-no" v-model="shipForm.trackingNo" data-testid="ship-tracking-no" placeholder="如 SF1234567890" />
          </div>

          <div class="space-y-2 border-t border-border pt-3">
            <span class="text-xs font-semibold text-foreground">勾选发货订单项</span>
            <div v-if="shipLoading" class="space-y-2">
              <Skeleton class="h-10 w-full" />
              <Skeleton class="h-10 w-full" />
            </div>
            <div
              v-for="(line, idx) in shipForm.lines"
              :key="line.orderItemId"
              class="flex items-center justify-between gap-2 rounded-lg border border-border p-2.5 text-xs"
            >
              <label class="flex flex-1 cursor-pointer items-center gap-2">
                <input
                  v-model="line.selected"
                  type="checkbox"
                  :data-testid="`ship-item-check-${idx}`"
                  :data-order-item-id="line.orderItemId"
                />
                <span>
                  <span class="font-medium text-foreground">{{ line.spuTitle }}</span>
                  <span class="text-muted-foreground"> · {{ line.skuName }} (待发 {{ line.maxShippable }})</span>
                </span>
              </label>
              <Input
                v-model="line.quantity"
                type="number"
                min="1"
                :max="line.maxShippable"
                :data-testid="`ship-item-qty-${idx}`"
                class="w-20"
              />
            </div>
          </div>

          <p
            v-if="shipError"
            role="alert"
            data-testid="ship-error-alert"
            class="rounded-md bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ shipError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="shipOpen = false">取消</Button>
          <IdempotentButton
            data-testid="ship-submit-btn"
            :disabled="shipLoading || shipForm.lines.length === 0"
            :action="handleCreateShipment"
          >
            确认发货
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>
