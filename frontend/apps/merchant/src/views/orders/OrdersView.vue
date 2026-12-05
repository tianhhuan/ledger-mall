<script setup lang="ts">
import { onMounted, reactive, ref, shallowRef } from 'vue'
import { Eye, Plus, RefreshCw, ShoppingBag, Trash2, Truck } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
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
  OrderStatus,
  OrderView,
  ShipmentDetailView,
} from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'

interface ShipmentLineDraft {
  orderItemId: string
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
const selectedOrder = shallowRef<OrderView | null>(null)
const shipmentHistory = new Map<string, ShipmentDetailView[]>()
const selectedShipments = shallowRef<ShipmentDetailView[]>([])

const shipOpen = ref(false)
const shipError = ref('')
const shipTargetOrderNo = ref('')
const shipForm = reactive({
  carrierCode: 'SF',
  carrierName: '顺丰速运',
  trackingNo: '',
  remark: '',
  items: [{ orderItemId: '', quantity: '1' }] as ShipmentLineDraft[],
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
      payOrderNo: filters.payOrderNo.trim() || undefined,
    })
    orders.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载本店订单失败'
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
  page.value = 1
  void fetchOrders()
}

function openDetail(order: OrderView) {
  selectedOrder.value = order
  selectedShipments.value = shipmentHistory.get(order.orderNo) ?? []
  detailOpen.value = true
}

function canShipOrder(order: OrderView): boolean {
  return order.status === 'PAID' || order.status === 'PARTIALLY_SHIPPED'
}

function openShipModal(order: OrderView) {
  shipError.value = ''
  shipTargetOrderNo.value = order.orderNo
  shipForm.carrierCode = 'SF'
  shipForm.carrierName = '顺丰速运'
  shipForm.trackingNo = `SF-${Date.now().toString().slice(-6)}`
  shipForm.remark = ''
  shipForm.items = [{ orderItemId: '', quantity: '1' }]
  shipOpen.value = true
}

function addShipItemRow() {
  shipForm.items.push({ orderItemId: '', quantity: '1' })
}

function removeShipItemRow(idx: number) {
  if (shipForm.items.length <= 1) return
  shipForm.items.splice(idx, 1)
}

async function handleCreateShipment() {
  shipError.value = ''
  if (!shipForm.carrierCode.trim() || !shipForm.carrierName.trim() || !shipForm.trackingNo.trim()) {
    shipError.value = '请填写物流承运商编码、名称与运单号'
    return
  }

  const parsedItems = []
  for (const row of shipForm.items) {
    const orderItemId = row.orderItemId.trim()
    const quantity = Number.parseInt(row.quantity.trim(), 10)
    if (!orderItemId || !/^\d+$/.test(orderItemId)) {
      shipError.value = '请填写有效的数字订单明细 ID（orderItemId）'
      return
    }
    if (!Number.isSafeInteger(quantity) || quantity <= 0) {
      shipError.value = '发货数量必须为正整数'
      return
    }
    parsedItems.push({ orderItemId, quantity })
  }

  try {
    const created = await api.createShipment(shipTargetOrderNo.value, {
      carrierCode: shipForm.carrierCode.trim(),
      carrierName: shipForm.carrierName.trim(),
      trackingNo: shipForm.trackingNo.trim(),
      remark: shipForm.remark.trim() || null,
      items: parsedItems,
    })
    const prev = shipmentHistory.get(shipTargetOrderNo.value) ?? []
    const next = [created, ...prev]
    shipmentHistory.set(shipTargetOrderNo.value, next)
    if (selectedOrder.value?.orderNo === shipTargetOrderNo.value) {
      selectedShipments.value = next
    }
    toast.success(`包裹 ${created.shipment.shipmentNo} 发货成功`)
    shipOpen.value = false
    await fetchOrders()
    const refreshed = orders.value.find((o) => o.orderNo === shipTargetOrderNo.value)
    if (refreshed && selectedOrder.value?.orderNo === shipTargetOrderNo.value) {
      selectedOrder.value = refreshed
    }
  } catch (error) {
    if (error instanceof ApiError) {
      shipError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    shipError.value = error instanceof Error ? error.message : '拆单发货失败'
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
          查看归属本店的子订单资金分摊与履约进度，支持拆单多包裹发货（PARTIALLY_SHIPPED / SHIPPED）。
        </p>
      </div>

      <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchOrders">
        <RefreshCw :class="{ 'animate-spin': loading }" />
        刷新订单
      </Button>
    </div>

    <Card>
      <CardContent class="grid gap-3 p-4 sm:grid-cols-2 lg:grid-cols-4">
        <Select
          v-model="filters.status"
          data-testid="filter-order-status"
          :options="[
            { label: '全部订单状态', value: '' },
            { label: '已支付待发 (PAID)', value: 'PAID' },
            { label: '部分发货 (PARTIALLY_SHIPPED)', value: 'PARTIALLY_SHIPPED' },
            { label: '已全部发货 (SHIPPED)', value: 'SHIPPED' },
            { label: '已完成结算 (COMPLETED)', value: 'COMPLETED' },
          ]"
        />
        <Input v-model="filters.orderNo" placeholder="搜索子订单号 (orderNo)" @keyup.enter="applyFilters" />
        <Input v-model="filters.payOrderNo" placeholder="搜索支付单号 (payOrderNo)" @keyup.enter="applyFilters" />
        <div class="flex gap-2">
          <Button type="button" class="flex-1" @click="applyFilters">查询</Button>
          <Button type="button" variant="outline" @click="resetFilters">重置</Button>
        </div>
      </CardContent>
    </Card>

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
          <EmptyState title="暂无本店订单" description="买家下单支付后，本店子订单将在此展示" :icon="ShoppingBag" />
        </div>
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>子订单号 / 支付单号</TableHead>
              <TableHead>收货人</TableHead>
              <TableHead>商品总额</TableHead>
              <TableHead>买家实付</TableHead>
              <TableHead>平台补贴</TableHead>
              <TableHead>状态</TableHead>
              <TableHead>下单时间</TableHead>
              <TableHead class="text-right">操作</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="order in orders" :key="order.id" :data-testid="`order-row-${order.orderNo}`">
              <TableCell class="font-mono text-xs">
                <div class="font-semibold text-foreground">{{ order.orderNo }}</div>
                <div class="text-muted-foreground">{{ order.payOrderNo }}</div>
              </TableCell>
              <TableCell class="text-xs">
                <div class="font-medium text-foreground">{{ order.receiverName }}</div>
                <div class="text-muted-foreground">{{ order.receiverMobile }}</div>
              </TableCell>
              <TableCell class="text-xs">
                <MoneyText :cents="order.goodsAmountCents" />
              </TableCell>
              <TableCell class="text-xs">
                <MoneyText :cents="order.payableAmountCents" />
              </TableCell>
              <TableCell class="text-xs">
                <MoneyText :cents="order.platformDiscountCents" tone="muted" />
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
                    v-if="canShipOrder(order)"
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
                    详情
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
          <DrawerTitle>订单详情 · {{ selectedOrder?.orderNo }}</DrawerTitle>
          <DrawerDescription>支付单号：{{ selectedOrder?.payOrderNo }}</DrawerDescription>
        </DrawerHeader>
        <DrawerBody class="space-y-4">
          <div v-if="selectedOrder" class="grid grid-cols-2 gap-3 rounded-xl border border-border p-4 text-xs">
            <div>
              <p class="text-muted-foreground">当前状态</p>
              <div class="mt-1"><StatusBadge :status="selectedOrder.status" /></div>
            </div>
            <div>
              <p class="text-muted-foreground">订单实付</p>
              <p class="mt-1 font-semibold"><MoneyText :cents="selectedOrder.payableAmountCents" /></p>
            </div>
            <div>
              <p class="text-muted-foreground">平台承担营销补贴</p>
              <p class="mt-1"><MoneyText :cents="selectedOrder.platformDiscountCents" /></p>
            </div>
            <div>
              <p class="text-muted-foreground">商户承担营销优惠</p>
              <p class="mt-1"><MoneyText :cents="selectedOrder.merchantDiscountCents" /></p>
            </div>
            <div>
              <p class="text-muted-foreground">已结算平台佣金</p>
              <p class="mt-1"><MoneyText :cents="selectedOrder.settledCommissionCents" /></p>
            </div>
            <div>
              <p class="text-muted-foreground">已退款金额</p>
              <p class="mt-1"><MoneyText :cents="selectedOrder.refundedAmountCents" /></p>
            </div>
            <div class="col-span-2">
              <p class="text-muted-foreground">收货信息</p>
              <p class="mt-1 text-foreground">
                {{ selectedOrder.receiverName }} · {{ selectedOrder.receiverMobile }} · {{ selectedOrder.receiverAddress }}
              </p>
            </div>
          </div>

          <div class="space-y-2">
            <h3 class="text-sm font-semibold text-foreground">本会话已创建发货包裹</h3>
            <div v-if="selectedShipments.length > 0" class="space-y-2">
              <div
                v-for="ship in selectedShipments"
                :key="ship.shipment.id"
                class="rounded-lg border border-border p-3 text-xs"
              >
                <div class="flex items-center justify-between">
                  <span class="font-mono font-semibold">{{ ship.shipment.shipmentNo }}</span>
                  <StatusBadge :status="ship.shipment.status" />
                </div>
                <p class="mt-1 text-muted-foreground">
                  {{ ship.shipment.carrierName }} ({{ ship.shipment.carrierCode }}) · 运单号：{{ ship.shipment.trackingNo }}
                </p>
              </div>
            </div>
            <p v-else class="text-xs text-muted-foreground">暂无本会话发出的包裹记录。</p>
          </div>
        </DrawerBody>
      </DrawerContent>
    </Drawer>

    <!-- Multi-package Shipment Modal -->
    <Dialog v-model:open="shipOpen">
      <DialogContent class="max-w-lg">
        <DialogHeader>
          <DialogTitle>多包裹拆单发货 · {{ shipTargetOrderNo }}</DialogTitle>
          <DialogDescription>
            填写物流承运商、运单号及本次拆单发出的订单明细项（orderItemId 与数量）。
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-3 py-1">
          <div class="grid gap-3 sm:grid-cols-2">
            <div class="space-y-1.5">
              <label for="ship-carrier-code" class="text-xs font-medium text-foreground">承运商编码 *</label>
              <Input id="ship-carrier-code" v-model="shipForm.carrierCode" data-testid="ship-carrier-code" placeholder="SF" />
            </div>
            <div class="space-y-1.5">
              <label for="ship-carrier-name" class="text-xs font-medium text-foreground">承运商名称 *</label>
              <Input id="ship-carrier-name" v-model="shipForm.carrierName" data-testid="ship-carrier-name" placeholder="顺丰速运" />
            </div>
          </div>
          <div class="space-y-1.5">
            <label for="ship-tracking-no" class="text-xs font-medium text-foreground">运单号 *</label>
            <Input id="ship-tracking-no" v-model="shipForm.trackingNo" data-testid="ship-tracking-no" placeholder="如 SF1234567890" />
          </div>
          <div class="space-y-1.5">
            <label for="ship-remark" class="text-xs font-medium text-foreground">发货备注（可选）</label>
            <Input id="ship-remark" v-model="shipForm.remark" placeholder="如 第一包裹发出" />
          </div>

          <div class="space-y-2 border-t border-border pt-3">
            <div class="flex items-center justify-between">
              <span class="text-xs font-semibold text-foreground">包裹内订单明细行</span>
              <Button type="button" variant="outline" size="sm" @click="addShipItemRow">
                <Plus class="size-3.5" />
                添加明细行
              </Button>
            </div>
            <div
              v-for="(item, idx) in shipForm.items"
              :key="idx"
              class="flex items-center gap-2"
            >
              <Input
                v-model="item.orderItemId"
                :data-testid="`ship-item-id-${idx}`"
                placeholder="订单明细 ID (orderItemId)"
                class="flex-1"
              />
              <Input
                v-model="item.quantity"
                :data-testid="`ship-item-qty-${idx}`"
                inputmode="numeric"
                placeholder="数量"
                class="w-24"
              />
              <Button
                v-if="shipForm.items.length > 1"
                type="button"
                variant="ghost"
                size="icon"
                class="text-danger"
                @click="removeShipItemRow(idx)"
              >
                <Trash2 class="size-4" />
              </Button>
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
          <IdempotentButton data-testid="ship-submit-btn" :action="handleCreateShipment">
            确认发货
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>
