<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ArrowLeft,
  FileText,
  MapPin,
  PackageCheck,
  RefreshCw,
  RotateCcw,
  Store,
} from '@lucide/vue'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardHeader,
  CardTitle,
  ConfirmDialog,
  ErrorState,
  MoneyText,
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
  AfterSaleView,
  InvoiceRequestView,
  OrderDetailView,
  OrderItemView,
  PickupCredentialView,
  ProductReviewView,
  ShipmentDetailView,
} from '@/api/storefrontClient'
import { createServerClock, formatServerCountdown, type ServerClockSnapshot } from '@ledgermall/api'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { formatMerchantLabel } from '@/utils/cart'
import { qrTextToSvgDataUri } from '@/utils/qrSvg'
import OrderShipmentTracksDialog from './OrderShipmentTracksDialog.vue'
import OrderAfterSaleDialog from './OrderAfterSaleDialog.vue'
import OrderInvoiceDialog from './OrderInvoiceDialog.vue'
import OrderReviewDialog from './OrderReviewDialog.vue'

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
const orderInvoice = shallowRef<InvoiceRequestView | null>(null)
const pickupCredential = shallowRef<PickupCredentialView | null>(null)
const credentialLoading = ref(false)
const credentialError = ref('')
const credentialClock = shallowRef<ServerClockSnapshot | null>(null)
const credentialTick = ref(Date.now())
let credentialTimer: ReturnType<typeof setInterval> | undefined

const reviewDialogOpen = ref(false)
const reviewTargetItem = shallowRef<OrderItemView | null>(null)
const confirmReceiptOpen = ref(false)
const cancelOrderOpen = ref(false)
const applyOpen = ref(false)
const invoiceDialogOpen = ref(false)

const order = computed(() => detail.value?.order ?? null)
const canConfirmReceipt = computed(() => order.value?.status === 'SHIPPED')
const canApplyAfterSale = computed(() => {
  const s = order.value?.status
  return s === 'PAID' || s === 'PARTIALLY_SHIPPED' || s === 'SHIPPED'
    || s === 'PICKUP_PENDING_VERIFY' || s === 'COMPLETED'
})
const credentialRemainingMs = computed(() => {
  void credentialTick.value
  if (!pickupCredential.value || !credentialClock.value) return 0
  return credentialClock.value.remainingMs(pickupCredential.value.expiresAt)
})
const credentialCountdown = computed(() =>
  credentialRemainingMs.value > 0 ? formatServerCountdown(credentialRemainingMs.value) : '已过期',
)
function pickupQrDataUri(token: string): string {
  try { return qrTextToSvgDataUri(token) } catch { return '' }
}
const invoicableCents = computed(() =>
  Math.max(0, (order.value?.payableAmountCents ?? 0) - (order.value?.refundedAmountCents ?? 0)),
)
const canManageInvoice = computed(() => {
  const s = order.value?.status
  return Boolean(orderInvoice.value) || ((s === 'PAID' || s === 'SHIPPED' || s === 'COMPLETED' || s === 'PICKUP_PENDING_VERIFY') && invoicableCents.value > 0)
})

const reviewByItemId = computed<Record<string, ProductReviewView>>(() => {
  const map: Record<string, ProductReviewView> = {}
  for (const r of myOrderReviews.value) {
    map[r.orderItemId] = r
  }
  return map
})

function openReviewDialog(item: OrderItemView) {
  reviewTargetItem.value = item
  reviewDialogOpen.value = true
}

async function fetchPickupCredential() {
  if (!orderNo.value) return
  credentialLoading.value = true
  credentialError.value = ''
  try {
    const cred = await api.issuePickupCredential(orderNo.value)
    pickupCredential.value = cred
    credentialClock.value = createServerClock(cred.serverTime, Date.now())
    credentialTick.value = Date.now()
  } catch (error) {
    pickupCredential.value = null
    credentialError.value = error instanceof Error ? error.message : '加载自提凭证失败'
  } finally {
    credentialLoading.value = false
  }
}

async function fetchAll() {
  if (!orderNo.value) return
  loading.value = true
  errorMessage.value = ''
  try {
    const [orderRes, shipRes, asRes, revRes, invRes] = await Promise.all([
      api.getMyOrder(orderNo.value),
      api.listMyOrderShipments(orderNo.value),
      api.listMyAfterSales({ orderNo: orderNo.value, page: 1, pageSize: 50 }),
      api.listMyReviews({ orderNo: orderNo.value, page: 1, pageSize: 50 }).catch(() => ({
        items: [] as ProductReviewView[],
      })),
      api
        .listMyInvoices({ orderNo: orderNo.value, page: 1, pageSize: 1 })
        .then((res) => res?.items?.[0] ?? null)
        .catch(() => null),
    ])
    detail.value = orderRes
    shipments.value = shipRes
    afterSales.value = asRes.items
    myOrderReviews.value = revRes.items
    orderInvoice.value = invRes
    if (orderRes.order.fulfillmentType === 'PICKUP'
        && orderRes.order.status === 'PICKUP_PENDING_VERIFY') {
      await fetchPickupCredential()
    } else {
      pickupCredential.value = null
      credentialError.value = ''
    }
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

watch(orderNo, () => {
  applyOpen.value = false
  confirmReceiptOpen.value = false
  cancelOrderOpen.value = false
  reviewDialogOpen.value = false
  void fetchAll()
})

onMounted(() => {
  void fetchAll()
  credentialTimer = setInterval(() => { credentialTick.value = Date.now() }, 1000)
})
onUnmounted(() => {
  if (credentialTimer) clearInterval(credentialTimer)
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
              @click="applyOpen = true"
            >
              <RotateCcw class="size-4" />
              申请售后
            </Button>
            <Button
              v-if="canManageInvoice"
              type="button"
              variant="outline"
              data-testid="open-invoice-btn"
              @click="invoiceDialogOpen = true"
            >
              <FileText class="size-4" />
              {{ orderInvoice ? '查看/下载发票' : '申请开票' }}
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
              <span>{{ order.fulfillmentType === 'PICKUP' ? '自提门店快照' : '收货信息' }}</span>
            </CardTitle>
          </CardHeader>
          <CardContent class="space-y-1.5 text-sm">
            <template v-if="order.fulfillmentType === 'PICKUP' && order.pickupStore">
              <div data-testid="order-pickup-store">
                {{ order.pickupStore.name }}（{{ order.pickupStore.storeNo }}） · {{ order.pickupStore.contactName }} {{ order.pickupStore.contactMobile }}
              </div>
              <div class="text-xs text-muted-foreground">
                {{ order.pickupStore.provinceName }} {{ order.pickupStore.cityName }} {{ order.pickupStore.districtName }} {{ order.pickupStore.detailAddress }}
              </div>
              <div class="text-xs text-muted-foreground">
                营业时间：
                <span v-for="h in order.pickupStore.businessHours" :key="h.dayOfWeek" class="mr-1">
                  周{{ h.dayOfWeek }} {{ h.closed ? '休息' : `${h.openTime}-${h.closeTime}` }}
                </span>
              </div>
              <div class="text-xs text-muted-foreground">自提订单免运费，支付后进入待核销状态，由门店核销后完成。</div>
            </template>
            <template v-else>
              <div>{{ order.receiverName }} · {{ order.receiverMobile }}</div>
              <div class="text-xs text-muted-foreground">{{ order.receiverAddress }}</div>
            </template>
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

      <Card v-if="order.fulfillmentType === 'PICKUP' && order.status === 'PICKUP_PENDING_VERIFY'" data-testid="pickup-credential-card">
        <CardHeader class="flex flex-row flex-wrap items-center justify-between gap-2">
          <div>
            <CardTitle class="text-base">自提核销凭证</CardTitle>
          </div>
          <Button type="button" variant="outline" size="sm" :disabled="credentialLoading" data-testid="pickup-credential-refresh" @click="fetchPickupCredential">
            <RefreshCw :class="{ 'animate-spin': credentialLoading }" /> 刷新凭证
          </Button>
        </CardHeader>
        <CardContent class="space-y-3 p-4">
          <p v-if="credentialError" class="text-xs text-danger">{{ credentialError }}</p>
          <Skeleton v-else-if="credentialLoading && !pickupCredential" class="h-36 rounded-xl" />
          <div v-else-if="pickupCredential" class="grid gap-4 sm:grid-cols-[140px_1fr]">
            <div class="flex flex-col items-center gap-2 rounded-xl border border-border p-3">
              <img v-if="pickupQrDataUri(pickupCredential.credentialToken)" :src="pickupQrDataUri(pickupCredential.credentialToken)" alt="自提凭证二维码" class="size-28" data-testid="pickup-qr-image" />
              <span class="font-mono text-[10px] text-muted-foreground break-all">{{ pickupCredential.credentialToken }}</span>
            </div>
            <div class="space-y-2 text-sm">
              <div class="flex flex-wrap items-center gap-2">
                <span class="text-xs text-muted-foreground">自提短码</span>
                <span class="font-mono text-2xl font-bold tracking-widest text-primary" data-testid="pickup-short-code">{{ pickupCredential.shortCode }}</span>
              </div>
              <div class="text-xs text-muted-foreground">门店：{{ pickupCredential.storeName }} · {{ pickupCredential.storeAddress }}</div>
              <div class="flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
                <span>有效至 <UtcDateTime :value="pickupCredential.expiresAt" /></span>
                <Badge variant="warning" data-testid="pickup-credential-countdown">剩余 {{ credentialCountdown }}</Badge>
                <span>最多尝试 {{ pickupCredential.maxAttempts }} 次</span>
              </div>
              <p class="text-[11px] text-muted-foreground">凭证限时、限次；请勿转发二维码或短码，仅由门店授权核销员扫码/输入短码核验。</p>
            </div>
          </div>
        </CardContent>
      </Card>

      <!-- Order Items -->
      <Card class="rounded-2xl border border-border shadow-panel">
        <CardHeader>
          <CardTitle class="text-base">商品明细</CardTitle>
        </CardHeader>
        <CardContent class="p-0">
          <!-- Mobile Card List -->
          <div class="divide-y divide-border md:hidden">
            <div v-for="item in detail.items" :key="`m-${item.id}`" class="space-y-2 p-4">
              <div class="flex items-start justify-between gap-2">
                <div class="min-w-0">
                  <div class="text-sm font-medium text-foreground">{{ item.spuTitle }}</div>
                  <div class="text-xs text-muted-foreground">{{ item.skuName }}</div>
                </div>
                <MoneyText :cents="item.payableAmountCents" class="shrink-0 text-sm font-semibold" />
              </div>
              <div class="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground tabular-nums">
                <span>单价 <MoneyText :cents="item.unitPriceCents" /> × {{ item.quantity }}</span>
                <span>已发 {{ item.shippedQty }} · 已退 {{ item.refundedQty }}</span>
              </div>
              <div v-if="order?.status === 'COMPLETED'" class="pt-1">
                <Badge v-if="reviewByItemId[item.id]" variant="info">
                  已评 {{ reviewByItemId[item.id]!.rating }} 星{{ reviewByItemId[item.id]!.isAuto ? ' · 自动' : '' }}
                </Badge>
                <Button
                  v-else-if="item.quantity > item.refundedQty"
                  type="button"
                  size="sm"
                  variant="outline"
                  class="w-full"
                  @click="openReviewDialog(item)"
                >
                  去评价
                </Button>
              </div>
            </div>
          </div>

          <!-- Desktop Table -->
          <div class="hidden md:block">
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
          </div>
        </CardContent>
      </Card>

      <OrderShipmentTracksDialog
        :order-no="orderNo"
        :shipments="shipments"
        :items="detail.items"
        @update:shipments="shipments = $event"
      />

      <OrderAfterSaleDialog
        v-model:apply-open="applyOpen"
        :order-no="orderNo"
        :order="order"
        :items="detail.items"
        :after-sales="afterSales"
        @refresh="fetchAll"
      />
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

    <OrderReviewDialog
      v-model:open="reviewDialogOpen"
      :order-no="orderNo"
      :target-item="reviewTargetItem"
      @submitted="fetchAll"
    />

    <OrderInvoiceDialog
      :open="invoiceDialogOpen"
      :order-no="orderNo"
      :invoicable-cents="invoicableCents"
      :existing-invoice="orderInvoice"
      @update:open="invoiceDialogOpen = $event"
      @submitted="fetchAll"
    />
  </div>
</template>
