<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ArrowLeft,
  CheckCircle2,
  Eye,
  MapPin,
  PackageCheck,
  RefreshCw,
  RotateCcw,
  ShieldAlert,
  Store,
  Truck,
} from '@lucide/vue'
import { ApiError, createIdempotencyKey } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  ConfirmDialog,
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
  MoneyInput,
  MoneyText,
  Select,
  Skeleton,
  StatusBadge,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  Textarea,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type {
  AfterSaleType,
  AfterSaleView,
  LogisticsTrackResponse,
  OrderDetailView,
  OrderItemView,
  ProductReviewView,
  ShipmentDetailView,
} from '@/api/storefrontClient'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { formatMerchantLabel } from '@/utils/cart'

const route = useRoute()
const router = useRouter()
const api = getStorefrontApi()
const auth = useMemberAuthStore()

const orderNo = computed(() => String(route.params.orderNo ?? ''))

const loading = ref(true)
const errorMessage = ref('')
const detail = shallowRef<OrderDetailView | null>(null)
const shipments = shallowRef<ShipmentDetailView[]>([])
const afterSales = shallowRef<AfterSaleView[]>([])
const myOrderReviews = shallowRef<ProductReviewView[]>([])

// Product review dialog
const reviewDialogOpen = ref(false)
const reviewTargetItem = shallowRef<OrderItemView | null>(null)
const reviewError = ref('')
const reviewRating = ref<string>('5')
const reviewContent = ref('')
const reviewImagesText = ref('')
const reviewAnonymous = ref(false)

const confirmReceiptOpen = ref(false)
const cancelOrderOpen = ref(false)

// After-sale apply dialog
const applyOpen = ref(false)
const applyError = ref('')
const applyIdemKey = ref(createIdempotencyKey('as'))
const shippingValid = ref(true)
const applyForm = reactive({
  afterSaleType: 'REFUND_ONLY' as AfterSaleType,
  reasonCode: 'QUALITY_ISSUE',
  description: '',
  refundShippingCents: 0 as number | null,
  selectedQuantities: {} as Record<string, number>,
})

// Cancel after-sale dialog
const cancelAsTarget = ref<string>('')
const cancelAsOpen = ref(false)

// Return shipment dialog
const returnDialogOpen = ref(false)
const returnTargetAsNo = ref('')
const returnError = ref('')
const returnForm = reactive({
  returnCarrierCode: 'SF',
  returnTrackingNo: '',
})

// Escalate dialog
const escalateDialogOpen = ref(false)
const escalateTargetAsNo = ref('')
const escalateReason = ref('')
const escalateError = ref('')

const asDetailOpen = ref(false)
const asDetailLoading = ref(false)
const asDetailError = ref('')
const activeAsDetail = shallowRef<Awaited<ReturnType<typeof api.getMyAfterSale>> | null>(null)

const trackByShipment = reactive<Record<string, LogisticsTrackResponse>>({})
const trackLoading = reactive<Record<string, boolean>>({})
const trackError = reactive<Record<string, string>>({})

async function loadShipmentTracks(shipmentNo: string, refresh = false) {
  if (!orderNo.value) return
  trackLoading[shipmentNo] = true
  trackError[shipmentNo] = ''
  try {
    const res = await api.getMyShipmentTracks(orderNo.value, shipmentNo, refresh)
    trackByShipment[shipmentNo] = res
    if (res.delivered) {
      shipments.value = shipments.value.map((p) =>
        p.shipment.shipmentNo === shipmentNo
          ? { ...p, shipment: { ...p.shipment, status: res.shipmentStatus } }
          : p,
      )
    }
  } catch (error) {
    trackError[shipmentNo] = error instanceof Error ? error.message : '查询物流轨迹失败'
  } finally {
    trackLoading[shipmentNo] = false
  }
}

async function openAfterSaleDetail(afterSaleNo: string) {
  asDetailOpen.value = true
  asDetailLoading.value = true
  asDetailError.value = ''
  activeAsDetail.value = null
  try {
    activeAsDetail.value = await api.getMyAfterSale(afterSaleNo)
  } catch (error) {
    asDetailError.value = error instanceof Error ? error.message : '加载售后单明细失败'
  } finally {
    asDetailLoading.value = false
  }
}

const order = computed(() => detail.value?.order ?? null)
const canConfirmReceipt = computed(() => order.value?.status === 'SHIPPED')
const canApplyAfterSale = computed(() => {
  const s = order.value?.status
  return s === 'PAID' || s === 'PARTIALLY_SHIPPED' || s === 'SHIPPED' || s === 'COMPLETED'
})
const refundableShippingCents = computed(() => {
  if (!order.value) return 0
  return Math.max(0, order.value.shippingAmountCents - order.value.shippingRefundedCents)
})

function canCancelAfterSale(status: AfterSaleView['status']): boolean {
  return status === 'MERCHANT_REVIEWING' || status === 'PLATFORM_REVIEWING' || status === 'WAIT_BUYER_RETURN'
}

function itemTitleById(orderItemId: string): string {
  const found = detail.value?.items.find((i) => i.id === orderItemId)
  return found ? `${found.spuTitle} · ${found.skuName}` : `明细 #${orderItemId}`
}

const reviewByItemId = computed<Record<string, ProductReviewView>>(() => {
  const map: Record<string, ProductReviewView> = {}
  for (const r of myOrderReviews.value) {
    map[r.orderItemId] = r
  }
  return map
})

function openReviewDialog(item: OrderItemView) {
  reviewTargetItem.value = item
  reviewError.value = ''
  reviewRating.value = '5'
  reviewContent.value = ''
  reviewImagesText.value = ''
  reviewAnonymous.value = false
  reviewDialogOpen.value = true
}

async function handleSubmitReview() {
  if (!reviewTargetItem.value || !orderNo.value) return
  reviewError.value = ''
  const images = reviewImagesText.value
    .split(/[\n,]/)
    .map((u) => u.trim())
    .filter((u) => u.length > 0)
    .slice(0, 9)
  try {
    await api.createOrderReview(orderNo.value, {
      orderItemId: reviewTargetItem.value.id,
      rating: Number(reviewRating.value) || 5,
      content: reviewContent.value.trim() || null,
      images: images.length > 0 ? images : null,
      isAnonymous: reviewAnonymous.value,
    })
    toast.success('商品评价提交成功')
    reviewDialogOpen.value = false
    await fetchAll()
  } catch (error) {
    if (error instanceof ApiError) {
      reviewError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    reviewError.value = error instanceof Error ? error.message : '提交商品评价失败'
  }
}

async function fetchAll() {
  if (!orderNo.value) return
  loading.value = true
  errorMessage.value = ''
  try {
    const [orderRes, shipRes, asRes, revRes] = await Promise.all([
      api.getMyOrder(orderNo.value),
      api.listMyOrderShipments(orderNo.value),
      api.listMyAfterSales({ orderNo: orderNo.value, page: 1, pageSize: 50 }),
      api.listMyReviews({ orderNo: orderNo.value, page: 1, pageSize: 50 }).catch(() => ({
        items: [] as ProductReviewView[],
      })),
    ])
    detail.value = orderRes
    shipments.value = shipRes
    afterSales.value = asRes.items
    myOrderReviews.value = revRes.items
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载订单详情失败'
  } finally {
    loading.value = false
  }
}

async function handleConfirmReceipt() {
  await api.completeOrder(orderNo.value)
  toast.success('已确认收货，订单已完成')
  await fetchAll()
}

async function handleCancelPendingOrder() {
  if (!order.value) return
  await api.cancelPayOrder(order.value.payOrderNo)
  toast.success('订单已取消')
  await fetchAll()
}

function openApplyAfterSale() {
  applyError.value = ''
  applyIdemKey.value = createIdempotencyKey('as')
  applyForm.afterSaleType = 'REFUND_ONLY'
  applyForm.reasonCode = 'QUALITY_ISSUE'
  applyForm.description = ''
  applyForm.refundShippingCents = 0
  const qtyMap: Record<string, number> = {}
  for (const item of detail.value?.items ?? []) {
    const remaining = Math.max(0, item.quantity - item.refundedQty)
    if (remaining > 0) {
      qtyMap[item.id] = remaining
    }
  }
  applyForm.selectedQuantities = qtyMap
  applyOpen.value = true
}

async function handleApplyAfterSale() {
  applyError.value = ''
  if (!shippingValid.value) {
    applyError.value = '请输入合法的退运费金额'
    return
  }
  const items = Object.entries(applyForm.selectedQuantities)
    .filter(([, qty]) => Number.isSafeInteger(qty) && qty > 0)
    .map(([orderItemId, quantity]) => ({ orderItemId, quantity }))

  if (items.length === 0) {
    applyError.value = '请至少选择一件申请售后的商品及数量'
    return
  }

  try {
    const created = await api.applyAfterSale({
      idempotencyKey: applyIdemKey.value,
      orderNo: orderNo.value,
      afterSaleType: applyForm.afterSaleType,
      reasonCode: applyForm.reasonCode,
      description: applyForm.description.trim() || null,
      refundShippingCents: applyForm.refundShippingCents ?? 0,
      items,
    })
    toast.success(`售后单 ${created.afterSale.afterSaleNo} 已提交`)
    applyOpen.value = false
    await fetchAll()
  } catch (error) {
    if (error instanceof ApiError) {
      applyError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    applyError.value = error instanceof Error ? error.message : '提交售后申请失败'
  }
}

function promptCancelAfterSale(afterSaleNo: string) {
  cancelAsTarget.value = afterSaleNo
  cancelAsOpen.value = true
}

async function handleCancelAfterSale() {
  await api.cancelAfterSale(cancelAsTarget.value)
  toast.success(`售后单 ${cancelAsTarget.value} 已撤回`)
  await fetchAll()
}

function openReturnDialog(afterSaleNo: string) {
  returnTargetAsNo.value = afterSaleNo
  returnError.value = ''
  returnForm.returnCarrierCode = 'SF'
  returnForm.returnTrackingNo = ''
  returnDialogOpen.value = true
}

async function handleSubmitReturnShipment() {
  returnError.value = ''
  if (!returnForm.returnCarrierCode.trim() || !returnForm.returnTrackingNo.trim()) {
    returnError.value = '请填写退货承运商编码与退货运单号'
    return
  }
  try {
    await api.submitReturnShipment(returnTargetAsNo.value, {
      returnCarrierCode: returnForm.returnCarrierCode.trim(),
      returnTrackingNo: returnForm.returnTrackingNo.trim(),
    })
    toast.success('退货物流信息已提交')
    returnDialogOpen.value = false
    await fetchAll()
  } catch (error) {
    returnError.value = error instanceof Error ? error.message : '提交退货物流失败'
  }
}

function openEscalateDialog(afterSaleNo: string) {
  escalateTargetAsNo.value = afterSaleNo
  escalateReason.value = ''
  escalateError.value = ''
  escalateDialogOpen.value = true
}

async function handleEscalate() {
  escalateError.value = ''
  try {
    await api.escalateAfterSale(escalateTargetAsNo.value, {
      reason: escalateReason.value.trim() || null,
    })
    toast.success('已申请平台仲裁')
    escalateDialogOpen.value = false
    await fetchAll()
  } catch (error) {
    escalateError.value = error instanceof Error ? error.message : '申请平台仲裁失败'
  }
}

watch(orderNo, () => {
  applyOpen.value = false
  confirmReceiptOpen.value = false
  cancelOrderOpen.value = false
  cancelAsOpen.value = false
  returnDialogOpen.value = false
  escalateDialogOpen.value = false
  void fetchAll()
})

onMounted(() => {
  void fetchAll()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div class="flex items-center gap-3">
        <Button type="button" variant="ghost" size="sm" @click="router.push('/orders')">
          <ArrowLeft class="size-4" />
          返回订单列表
        </Button>
      </div>
      <Button type="button" variant="outline" size="sm" @click="fetchAll">
        <RefreshCw class="size-3.5" />
        刷新状态
      </Button>
    </div>

    <div v-if="loading" class="space-y-4">
      <Skeleton class="h-44 w-full rounded-2xl" />
      <Skeleton class="h-52 w-full rounded-2xl" />
    </div>

    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchAll" />

    <template v-else-if="detail && order">
      <!-- Order Header & Action Bar -->
      <Card class="rounded-2xl border border-border shadow-panel">
        <CardContent class="flex flex-col gap-4 p-6 sm:flex-row sm:items-center sm:justify-between">
          <div class="space-y-2">
            <div class="flex flex-wrap items-center gap-2.5">
              <h1 class="font-mono text-lg font-semibold text-foreground" data-testid="detail-order-no">
                {{ order.orderNo }}
              </h1>
              <StatusBadge :status="order.status" data-testid="detail-order-status" />
              <Badge variant="outline">
                <Store class="size-3" />
                {{ formatMerchantLabel(order.merchantId, auth.deploymentPath) }}
              </Badge>
            </div>
            <div class="flex flex-wrap items-center gap-4 text-xs text-muted-foreground">
              <span class="font-mono">支付单：{{ order.payOrderNo }}</span>
              <span>下单时间：<UtcDateTime :value="order.createdAt" /></span>
              <span v-if="order.paidAt">支付时间：<UtcDateTime :value="order.paidAt" /></span>
              <span v-if="order.completedAt">完成时间：<UtcDateTime :value="order.completedAt" /></span>
            </div>
          </div>

          <div class="flex flex-wrap items-center gap-2">
            <Button
              v-if="order.status === 'PENDING_PAYMENT'"
              type="button"
              @click="router.push(`/pay/${order.payOrderNo}`)"
            >
              去支付
            </Button>
            <Button
              v-if="order.status === 'PENDING_PAYMENT'"
              type="button"
              variant="outline"
              @click="cancelOrderOpen = true"
            >
              取消订单
            </Button>
            <Button
              v-if="canConfirmReceipt"
              type="button"
              data-testid="confirm-receipt-btn"
              @click="confirmReceiptOpen = true"
            >
              <PackageCheck class="size-4" />
              确认收货
            </Button>
            <Button
              v-if="canApplyAfterSale"
              type="button"
              variant="outline"
              data-testid="open-after-sale-btn"
              @click="openApplyAfterSale"
            >
              <RotateCcw class="size-4" />
              申请售后
            </Button>
          </div>
        </CardContent>
      </Card>

      <!-- Receiver & Financials -->
      <div class="grid gap-4 md:grid-cols-2">
        <Card class="rounded-2xl border border-border shadow-panel">
          <CardHeader>
            <CardTitle class="flex items-center gap-2 text-base">
              <MapPin class="size-4 text-primary" />
              <span>收货信息</span>
            </CardTitle>
          </CardHeader>
          <CardContent class="space-y-1.5 text-sm">
            <div>{{ order.receiverName }} · {{ order.receiverMobile }}</div>
            <div class="text-xs text-muted-foreground">{{ order.receiverAddress }}</div>
            <div v-if="order.buyerRemark" class="text-xs text-muted-foreground">
              买家备注：{{ order.buyerRemark }}
            </div>
          </CardContent>
        </Card>

        <Card class="rounded-2xl border border-border shadow-panel">
          <CardHeader>
            <CardTitle class="text-base">费用与优惠分摊</CardTitle>
          </CardHeader>
          <CardContent class="space-y-1.5 text-xs tabular-nums">
            <div class="flex justify-between">
              <span class="text-muted-foreground">商品总价</span>
              <MoneyText :cents="order.goodsAmountCents" />
            </div>
            <div class="flex justify-between">
              <span class="text-muted-foreground">运费</span>
              <MoneyText :cents="order.shippingAmountCents" />
            </div>
            <div class="flex justify-between">
              <span class="text-muted-foreground">平台优惠分摊</span>
              <MoneyText :cents="order.platformDiscountCents" tone="positive" />
            </div>
            <div class="flex justify-between">
              <span class="text-muted-foreground">商户优惠分摊</span>
              <MoneyText :cents="order.merchantDiscountCents" tone="positive" />
            </div>
            <div class="flex justify-between border-t border-border pt-2 text-sm font-semibold">
              <span>实付金额</span>
              <MoneyText :cents="order.payableAmountCents" class="text-primary" />
            </div>
            <div v-if="order.refundedAmountCents > 0" class="flex justify-between text-danger">
              <span>累计已退款</span>
              <MoneyText :cents="order.refundedAmountCents" tone="negative" />
            </div>
          </CardContent>
        </Card>
      </div>

      <!-- Order Items -->
      <Card class="rounded-2xl border border-border shadow-panel">
        <CardHeader>
          <CardTitle class="text-base">商品明细</CardTitle>
        </CardHeader>
        <CardContent class="p-0">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>商品 / 规格</TableHead>
                <TableHead class="text-right">单价</TableHead>
                <TableHead class="text-right">购买</TableHead>
                <TableHead class="text-right">已发</TableHead>
                <TableHead class="text-right">已退</TableHead>
                <TableHead class="text-right">优惠分摊</TableHead>
                <TableHead class="text-right">应付小计</TableHead>
                <TableHead v-if="order?.status === 'COMPLETED'" class="text-right">商品评价</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="item in detail.items" :key="item.id">
                <TableCell>
                  <div class="text-sm font-medium text-foreground">{{ item.spuTitle }}</div>
                  <div class="text-xs text-muted-foreground">{{ item.skuName }}</div>
                </TableCell>
                <TableCell class="text-right"><MoneyText :cents="item.unitPriceCents" /></TableCell>
                <TableCell class="text-right tabular-nums">{{ item.quantity }}</TableCell>
                <TableCell class="text-right tabular-nums">{{ item.shippedQty }}</TableCell>
                <TableCell class="text-right tabular-nums">{{ item.refundedQty }}</TableCell>
                <TableCell class="text-right"><MoneyText :cents="item.totalDiscountCents" tone="positive" /></TableCell>
                <TableCell class="text-right"><MoneyText :cents="item.payableAmountCents" class="font-semibold" /></TableCell>
                <TableCell v-if="order?.status === 'COMPLETED'" class="text-right">
                  <template v-if="reviewByItemId[item.id]">
                    <Badge variant="info" :data-testid="`item-reviewed-${item.id}`">
                      已评 {{ reviewByItemId[item.id]!.rating }} 星{{ reviewByItemId[item.id]!.isAuto ? ' · 自动' : '' }}
                    </Badge>
                  </template>
                  <Button
                    v-else-if="item.quantity > item.refundedQty"
                    type="button"
                    size="sm"
                    variant="outline"
                    :data-testid="`open-review-${item.id}`"
                    @click="openReviewDialog(item)"
                  >
                    评价商品
                  </Button>
                  <span v-else class="text-xs text-muted-foreground">已全额退</span>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </CardContent>
      </Card>

      <!-- Multi-Parcel Shipments -->
      <Card class="rounded-2xl border border-border shadow-panel" data-testid="shipments-section">
        <CardHeader>
          <CardTitle class="flex items-center gap-2 text-base">
            <Truck class="size-4 text-primary" />
            <span>多包裹物流轨迹 ({{ shipments.length }})</span>
          </CardTitle>
          <CardDescription>支持同一订单拆分为多个包裹独立追踪承运商与单号。</CardDescription>
        </CardHeader>
        <CardContent>
          <EmptyState
            v-if="shipments.length === 0"
            title="暂无发货记录"
            description="商户或平台发货后，物流单号与包裹明细将在此展示。"
          />
          <div v-else class="space-y-3">
            <div
              v-for="parcel in shipments"
              :key="parcel.shipment.id"
              :data-testid="`shipment-card-${parcel.shipment.trackingNo}`"
              class="rounded-xl border border-border bg-muted/30 p-4"
            >
              <div class="flex flex-wrap items-center justify-between gap-2">
                <div class="flex flex-wrap items-center gap-2">
                  <span class="text-sm font-semibold text-foreground">{{ parcel.shipment.carrierName }}</span>
                  <Badge variant="outline" class="font-mono">{{ parcel.shipment.carrierCode }}</Badge>
                  <span class="font-mono text-xs text-primary" data-testid="shipment-tracking-no">
                    运单号：{{ parcel.shipment.trackingNo }}
                  </span>
                  <StatusBadge :status="parcel.shipment.status" />
                </div>
                <div class="flex items-center gap-2">
                  <UtcDateTime :value="parcel.shipment.shippedAt" />
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    :disabled="trackLoading[parcel.shipment.shipmentNo]"
                    :data-testid="`query-tracks-${parcel.shipment.shipmentNo}`"
                    @click="loadShipmentTracks(parcel.shipment.shipmentNo, !!trackByShipment[parcel.shipment.shipmentNo])"
                  >
                    <RefreshCw :class="['size-3.5', trackLoading[parcel.shipment.shipmentNo] && 'animate-spin']" />
                    <span>{{ trackByShipment[parcel.shipment.shipmentNo] ? '刷新轨迹' : '查询轨迹' }}</span>
                  </Button>
                </div>
              </div>
              <div class="mt-2.5 flex flex-wrap gap-2">
                <Badge
                  v-for="si in parcel.items"
                  :key="si.id"
                  variant="neutral"
                  class="tabular-nums"
                >
                  {{ itemTitleById(si.orderItemId) }} × {{ si.quantity }}
                </Badge>
              </div>
              <p v-if="trackError[parcel.shipment.shipmentNo]" class="mt-2 text-xs text-danger">
                {{ trackError[parcel.shipment.shipmentNo] }}
              </p>
              <div
                v-else-if="trackByShipment[parcel.shipment.shipmentNo]"
                :data-testid="`shipment-tracks-${parcel.shipment.shipmentNo}`"
                class="mt-3 space-y-2 rounded-lg border border-border bg-card p-3 text-xs"
              >
                <div class="flex flex-wrap items-center justify-between gap-2 text-muted-foreground">
                  <div class="flex flex-wrap items-center gap-2">
                    <span class="font-medium text-foreground">
                      实时节点（{{ trackByShipment[parcel.shipment.shipmentNo]!.tracks.length }}）
                    </span>
                    <Badge v-if="trackByShipment[parcel.shipment.shipmentNo]!.phoneTail4" variant="outline">
                      尾号验证：{{ trackByShipment[parcel.shipment.shipmentNo]!.phoneTail4 }}
                    </Badge>
                    <Badge v-if="trackByShipment[parcel.shipment.shipmentNo]!.cacheHit" variant="neutral">
                      Redis 缓存命中
                    </Badge>
                  </div>
                  <UtcDateTime
                    v-if="trackByShipment[parcel.shipment.shipmentNo]!.deliveredAt"
                    :value="trackByShipment[parcel.shipment.shipmentNo]!.deliveredAt"
                  />
                </div>
                <ol class="space-y-1.5 border-l-2 border-primary/30 pl-3">
                  <li
                    v-for="(node, idx) in trackByShipment[parcel.shipment.shipmentNo]!.tracks"
                    :key="idx"
                    class="space-y-0.5"
                  >
                    <p class="font-medium text-foreground">{{ node.context }}</p>
                    <p class="text-[11px] text-muted-foreground">
                      {{ node.occurredAt }}<span v-if="node.statusCode"> · {{ node.statusCode }}</span>
                    </p>
                  </li>
                </ol>
              </div>
            </div>
          </div>
        </CardContent>
      </Card>

      <!-- After-Sales Records -->
      <Card class="rounded-2xl border border-border shadow-panel" data-testid="after-sales-section">
        <CardHeader>
          <CardTitle class="flex items-center gap-2 text-base">
            <ShieldAlert class="size-4 text-primary" />
            <span>售后服务进度 ({{ afterSales.length }})</span>
          </CardTitle>
          <CardDescription>展示该订单发起的退款/退货售后单流转状态与买家操作。</CardDescription>
        </CardHeader>
        <CardContent>
          <EmptyState
            v-if="afterSales.length === 0"
            title="暂无售后申请"
            description="如需退款或退货，可点击页面顶部「申请售后」。"
          />
          <div v-else class="space-y-3">
            <div
              v-for="as in afterSales"
              :key="as.afterSaleNo"
              :data-testid="`after-sale-card-${as.afterSaleNo}`"
              class="flex flex-col gap-3 rounded-xl border border-border bg-card p-4 sm:flex-row sm:items-center sm:justify-between"
            >
              <div class="space-y-1.5">
                <div class="flex flex-wrap items-center gap-2">
                  <span class="font-mono text-xs font-semibold text-foreground">{{ as.afterSaleNo }}</span>
                  <StatusBadge :status="as.status" :data-testid="`after-sale-status-${as.afterSaleNo}`" />
                  <Badge variant="outline">
                    {{ as.afterSaleType === 'RETURN_REFUND' ? '退货退款' : '仅退款' }}
                  </Badge>
                </div>
                <div class="flex flex-wrap items-center gap-3 text-xs text-muted-foreground">
                  <span>原因：{{ as.reasonCode }}</span>
                  <span>申请退款：<MoneyText :cents="as.refundBuyerCents" class="font-semibold text-foreground" /></span>
                  <UtcDateTime :value="as.createdAt" />
                </div>
                <p v-if="as.description" class="text-xs text-muted-foreground">{{ as.description }}</p>
              </div>

              <div class="flex flex-wrap items-center gap-2">
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  :data-testid="`inspect-after-sale-${as.afterSaleNo}`"
                  @click="openAfterSaleDetail(as.afterSaleNo)"
                >
                  <Eye class="size-3.5" />
                  进度与明细
                </Button>
                <Button
                  v-if="as.status === 'WAIT_BUYER_RETURN'"
                  type="button"
                  size="sm"
                  @click="openReturnDialog(as.afterSaleNo)"
                >
                  填写退货物流
                </Button>
                <Button
                  v-if="as.status === 'MERCHANT_REJECTED'"
                  type="button"
                  size="sm"
                  variant="outline"
                  @click="openEscalateDialog(as.afterSaleNo)"
                >
                  申请平台仲裁
                </Button>
                <Button
                  v-if="canCancelAfterSale(as.status)"
                  type="button"
                  size="sm"
                  variant="ghost"
                  :data-testid="`cancel-after-sale-${as.afterSaleNo}`"
                  @click="promptCancelAfterSale(as.afterSaleNo)"
                >
                  撤回申请
                </Button>
              </div>
            </div>
          </div>
        </CardContent>
      </Card>
    </template>

    <!-- Confirm Receipt Dialog -->
    <ConfirmDialog
      v-model:open="confirmReceiptOpen"
      title="确认收到全部商品？"
      description="确认收货后订单将推进至 COMPLETED 状态，并触发平台结算与（B2C 模式下）会员积分发放。"
      confirm-text="确认收货"
      :on-confirm="handleConfirmReceipt"
    />

    <!-- Cancel Pending Order Dialog -->
    <ConfirmDialog
      v-model:open="cancelOrderOpen"
      title="确认取消待支付订单？"
      description="取消后将关闭关联支付单并释放商品库存。"
      tone="warning"
      confirm-text="确认取消"
      :on-confirm="handleCancelPendingOrder"
    />

    <!-- Cancel After-Sale Dialog -->
    <ConfirmDialog
      v-model:open="cancelAsOpen"
      title="撤回售后申请？"
      description="撤回后该售后单将变更为 CANCELLED，若仍需售后可重新申请。"
      tone="warning"
      confirm-text="确认撤回"
      :on-confirm="handleCancelAfterSale"
    />

    <!-- Apply After-Sale Modal -->
    <Dialog v-model:open="applyOpen">
      <DialogContent class="max-w-lg">
        <DialogHeader>
          <DialogTitle>申请售后服务</DialogTitle>
          <DialogDescription>
            选择需要售后的商品数量与退款类型，系统将按口径 B 精确计算可退金额。
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4">
          <div class="grid gap-3 sm:grid-cols-2">
            <div class="space-y-1.5">
              <label class="block text-xs font-medium text-foreground">售后类型</label>
              <Select v-model="applyForm.afterSaleType" data-testid="after-sale-type">
                <option value="REFUND_ONLY">REFUND_ONLY · 仅退款</option>
                <option value="RETURN_REFUND">RETURN_REFUND · 退货退款</option>
              </Select>
            </div>
            <div class="space-y-1.5">
              <label class="block text-xs font-medium text-foreground">原因编码</label>
              <Select v-model="applyForm.reasonCode" data-testid="after-sale-reason">
                <option value="QUALITY_ISSUE">质量问题</option>
                <option value="NOT_AS_DESCRIBED">与描述不符</option>
                <option value="DAMAGED_IN_TRANSIT">物流破损</option>
                <option value="DONT_WANT">不想要了</option>
                <option value="OTHER">其他原因</option>
              </Select>
            </div>
          </div>

          <div v-if="detail" class="space-y-2">
            <label class="block text-xs font-medium text-foreground">选择售后商品及数量</label>
            <div
              v-for="item in detail.items"
              :key="item.id"
              class="flex items-center justify-between gap-3 rounded-xl border border-border bg-muted/40 p-3 text-xs"
            >
              <div class="min-w-0">
                <div class="truncate font-medium text-foreground">{{ item.spuTitle }}</div>
                <div class="text-muted-foreground">
                  {{ item.skuName }} · 可退 {{ Math.max(0, item.quantity - item.refundedQty) }} 件
                </div>
              </div>
              <Input
                v-model.number="applyForm.selectedQuantities[item.id]"
                type="number"
                :min="0"
                :max="Math.max(0, item.quantity - item.refundedQty)"
                class="h-8 w-20 text-right tabular-nums"
              />
            </div>
          </div>

          <div class="space-y-1.5">
            <label class="block text-xs font-medium text-foreground">
              申请退回运费（可退上限 <MoneyText :cents="refundableShippingCents" />）
            </label>
            <MoneyInput
              v-model="applyForm.refundShippingCents"
              :min-cents="0"
              :max-cents="refundableShippingCents"
              placeholder="0.00"
              data-testid="after-sale-shipping-input"
              @update:valid="shippingValid = $event"
            />
          </div>

          <div class="space-y-1.5">
            <label class="block text-xs font-medium text-foreground">补充说明</label>
            <Textarea
              v-model="applyForm.description"
              placeholder="请描述具体售后原因（选填）"
              data-testid="after-sale-desc"
            />
          </div>

          <p
            v-if="applyError"
            role="alert"
            data-testid="after-sale-apply-error"
            class="rounded-xl border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ applyError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="applyOpen = false">取消</Button>
          <IdempotentButton data-testid="after-sale-submit-btn" :action="handleApplyAfterSale">
            提交售后申请
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <!-- Return Shipment Modal -->
    <Dialog v-model:open="returnDialogOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>填写退货物流</DialogTitle>
          <DialogDescription>售后单 {{ returnTargetAsNo }}</DialogDescription>
        </DialogHeader>
        <div class="space-y-3">
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">承运商编码</label>
            <Input v-model="returnForm.returnCarrierCode" placeholder="SF / YTO / ZTO" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">退货运单号</label>
            <Input v-model="returnForm.returnTrackingNo" placeholder="输入寄回物流单号" />
          </div>
          <p v-if="returnError" role="alert" class="text-xs text-danger">{{ returnError }}</p>
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="returnDialogOpen = false">取消</Button>
          <IdempotentButton :action="handleSubmitReturnShipment">提交退货单号</IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <!-- Escalate Arbitration Modal -->
    <Dialog v-model:open="escalateDialogOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>申请平台介入仲裁</DialogTitle>
          <DialogDescription>售后单 {{ escalateTargetAsNo }}</DialogDescription>
        </DialogHeader>
        <div class="space-y-3">
          <Textarea v-model="escalateReason" placeholder="请说明申诉理由" />
          <p v-if="escalateError" role="alert" class="text-xs text-danger">{{ escalateError }}</p>
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="escalateDialogOpen = false">取消</Button>
          <IdempotentButton :action="handleEscalate">提交仲裁申请</IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <!-- After-Sale Detail Drawer -->
    <Drawer v-model:open="asDetailOpen">
      <DrawerContent>
        <DrawerHeader>
          <DrawerTitle>售后单进度与明细</DrawerTitle>
          <DrawerDescription>{{ activeAsDetail?.afterSale.afterSaleNo || '加载中...' }}</DrawerDescription>
        </DrawerHeader>
        <DrawerBody class="space-y-4 text-xs">
          <div v-if="asDetailLoading" class="space-y-2">
            <Skeleton class="h-16 w-full" />
            <Skeleton class="h-24 w-full" />
          </div>
          <ErrorState v-else-if="asDetailError" :message="asDetailError" />
          <template v-else-if="activeAsDetail">
            <div class="grid grid-cols-2 gap-3 rounded-xl border border-border p-3.5">
              <div>
                <p class="text-muted-foreground">当前状态</p>
                <div class="mt-1"><StatusBadge :status="activeAsDetail.afterSale.status" /></div>
              </div>
              <div>
                <p class="text-muted-foreground">应退买家实付</p>
                <p class="mt-1 font-semibold">
                  <MoneyText :cents="activeAsDetail.afterSale.refundBuyerCents" />
                </p>
              </div>
              <div v-if="activeAsDetail.afterSale.returnTrackingNo" class="col-span-2">
                <p class="text-muted-foreground">退货物流</p>
                <p class="mt-0.5 text-foreground">
                  {{ activeAsDetail.afterSale.returnCarrierCode || '—' }} · {{ activeAsDetail.afterSale.returnTrackingNo }}
                </p>
              </div>
            </div>

            <div v-if="activeAsDetail.items.length > 0" class="space-y-1.5">
              <h4 class="font-semibold text-foreground">退货商品项</h4>
              <div
                v-for="item in activeAsDetail.items"
                :key="item.id"
                class="flex items-center justify-between rounded-lg border border-border px-3 py-2"
              >
                <span>订单项 #{{ item.orderItemId }} × {{ item.quantity }}</span>
                <MoneyText :cents="item.refundBuyerCents" />
              </div>
            </div>

            <div v-if="activeAsDetail.logs.length > 0" class="space-y-1.5">
              <h4 class="font-semibold text-foreground">进度流转日志</h4>
              <div
                v-for="log in activeAsDetail.logs"
                :key="log.id"
                :data-testid="`storefront-as-log-${log.id}`"
                class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border px-3 py-2"
              >
                <div class="flex items-center gap-2">
                  <StatusBadge :status="log.toStatus" />
                  <span class="font-medium">{{ log.action }}</span>
                  <span v-if="log.remark" class="text-muted-foreground">· {{ log.remark }}</span>
                </div>
                <UtcDateTime :value="log.createdAt" class="text-muted-foreground" />
              </div>
            </div>
          </template>
        </DrawerBody>
      </DrawerContent>
    </Drawer>

    <!-- Product Review Dialog -->
    <Dialog v-model:open="reviewDialogOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>发表商品评价</DialogTitle>
          <DialogDescription>
            {{ reviewTargetItem ? `${reviewTargetItem.spuTitle} · ${reviewTargetItem.skuName}` : '' }}
          </DialogDescription>
        </DialogHeader>
        <div class="space-y-4">
          <div class="space-y-1.5">
            <label class="block text-xs font-medium text-foreground">综合评分</label>
            <Select v-model="reviewRating" data-testid="review-rating-select">
              <option value="5">5 星 · 非常满意</option>
              <option value="4">4 星 · 满意</option>
              <option value="3">3 星 · 一般</option>
              <option value="2">2 星 · 不太满意</option>
              <option value="1">1 星 · 非常不满意</option>
            </Select>
          </div>
          <div class="space-y-1.5">
            <label class="block text-xs font-medium text-foreground">评价内容（选填）</label>
            <Textarea
              v-model="reviewContent"
              :rows="3"
              placeholder="分享商品品质、规格或使用体验..."
              data-testid="review-content-input"
            />
          </div>
          <div class="space-y-1.5">
            <label class="block text-xs font-medium text-foreground">图片 URL（每行或逗号分隔，选填）</label>
            <Input
              v-model="reviewImagesText"
              placeholder="https://example.com/photo1.jpg"
              data-testid="review-images-input"
            />
          </div>
          <label class="flex items-center gap-2 text-xs text-foreground">
            <input v-model="reviewAnonymous" type="checkbox" data-testid="review-anonymous-checkbox">
            <span>匿名发表评价（隐藏真实会员昵称）</span>
          </label>
          <p v-if="reviewError" role="alert" class="text-xs text-danger">{{ reviewError }}</p>
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="reviewDialogOpen = false">取消</Button>
          <IdempotentButton :action="handleSubmitReview" data-testid="submit-review-btn">
            提交评价
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>
