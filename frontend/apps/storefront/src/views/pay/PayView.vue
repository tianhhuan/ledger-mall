<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  CheckCircle2,
  Clock,
  CreditCard,
  ExternalLink,
  QrCode,
  RefreshCw,
  ShieldAlert,
  Store,
  Wallet,
} from '@lucide/vue'
import { ApiError, safeHttpUrl } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  ConfirmDialog,
  ErrorState,
  IdempotentButton,
  Input,
  MoneyText,
  Skeleton,
  StatusBadge,
  toast,
} from '@ledgermall/ui'
import type { OrderView, PayOrderView } from '@/api/storefrontClient'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { usePaySessionStore } from '@/stores/paySession'
import { formatMerchantLabel } from '@/utils/cart'
import {
  getDefaultMockPaySecret,
  signHmacSha256Hex,
} from '@/utils/paymentCrypto'
import { qrTextToSvgDataUri } from '@/utils/qrSvg'
import {
  detectPayEnvironment,
  extractWechatJsapiParams,
  invokeWechatJsapiPay,
} from '@/utils/wechat'

const route = useRoute()
const router = useRouter()
const api = getStorefrontApi()
const auth = useMemberAuthStore()
const paySession = usePaySessionStore()

const payOrderNo = computed(() => String(route.params.payOrderNo ?? ''))
const mockPayEnabled = import.meta.env.VITE_ENABLE_MOCK_PAY === 'true'

const loading = ref(true)
const errorMessage = ref('')
const payError = ref('')
const refreshing = ref(false)
const payOrder = shallowRef<PayOrderView | null>(null)
const orders = shallowRef<OrderView[]>([])
const cancelDialogOpen = ref(false)
const mockSecret = ref(getDefaultMockPaySecret())
const nowMs = ref(Date.now())
let timerId: ReturnType<typeof setInterval> | undefined
let pollTimerId: ReturnType<typeof setInterval> | undefined

const totalPayAmountCents = computed(() => {
  if (payOrder.value) return payOrder.value.payAmountCents
  return orders.value.reduce((acc, o) => acc + o.payableAmountCents, 0)
})

const currency = computed(() => payOrder.value?.currency || 'CNY')
const payChannel = computed(() => payOrder.value?.payChannel || 'MOCK_GATEWAY')
const tradeType = computed(() => payOrder.value?.tradeType || null)
const payUrl = computed(() => payOrder.value?.payUrl || null)
const paymentParams = computed(() => payOrder.value?.paymentParams || null)
const qrCodeDataUri = computed(() => {
  if (!payUrl.value) return null
  if (
    tradeType.value === 'NATIVE' ||
    tradeType.value === 'QR' ||
    payUrl.value.startsWith('weixin://') ||
    payUrl.value.startsWith('https://qr.alipay.com/')
  ) {
    return qrTextToSvgDataUri(payUrl.value)
  }
  return null
})
const redirectActionUrl = computed(() => {
  if (!payUrl.value || qrCodeDataUri.value) return null
  if (tradeType.value === 'H5' || tradeType.value === 'WAP' || tradeType.value === 'PC') {
    return safeHttpUrl(payUrl.value) ?? null
  }
  return null
})
const showPaymentDebugParams = import.meta.env.DEV || mockPayEnabled
const isRealOnlineChannel = computed(
  () => payChannel.value === 'WECHAT_PAY' || payChannel.value === 'ALIPAY',
)
const payEnvironment = computed(() => detectPayEnvironment())
const jsapiParams = computed(() => extractWechatJsapiParams(paymentParams.value))
const jsapiInvoking = ref(false)
const showWechatJsapiAction = computed(
  () =>
    payChannel.value === 'WECHAT_PAY' &&
    Boolean(jsapiParams.value) &&
    (payEnvironment.value === 'WECHAT_BROWSER' || tradeType.value === 'JSAPI'),
)
const mobileExternalPayLabel = computed(() => {
  if (payChannel.value === 'WECHAT_PAY' && tradeType.value === 'H5') {
    return '拉起微信 H5 支付'
  }
  if (payChannel.value === 'ALIPAY' && tradeType.value === 'WAP') {
    return '拉起支付宝手机支付 (WAP)'
  }
  return `前往 ${payChannel.value} 官方收银台完成支付`
})

const effectivePayStatus = computed(() => {
  if (payOrder.value) return payOrder.value.status
  if (orders.value.length > 0) {
    if (orders.value.every((o) => o.status === 'CLOSED')) return 'CLOSED'
    if (orders.value.some((o) => o.status !== 'PENDING_PAYMENT')) return 'PAID'
  }
  return 'UNPAID'
})

const isPaid = computed(() => effectivePayStatus.value === 'PAID')
const isClosed = computed(() => effectivePayStatus.value === 'CLOSED')

const countdownText = computed(() => {
  const expiresAt = payOrder.value?.expiresAt
  if (!expiresAt) return '请在关单前完成支付'
  const diff = Date.parse(expiresAt) - nowMs.value
  if (Number.isNaN(diff) || diff <= 0) return '已超时，待系统关单'
  const totalSec = Math.floor(diff / 1000)
  const mins = Math.floor(totalSec / 60)
  const secs = totalSec % 60
  return `剩余支付时间 ${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}`
})

async function loadPayContext() {
  if (!payOrderNo.value) return
  loading.value = true
  errorMessage.value = ''
  try {
    const cached = paySession.loadPlacement(payOrderNo.value)
    if (cached) {
      payOrder.value = cached.payOrder
    }
    const detail = await api.getPayOrder(payOrderNo.value).catch(() => null)
    if (detail) {
      payOrder.value = detail.payOrder
      orders.value = detail.orders
      if (detail.payOrder.status !== 'UNPAID') {
        paySession.clearPlacement(payOrderNo.value)
      }
      return
    }
    const page = await api.listMyOrders({
      payOrderNo: payOrderNo.value,
      page: 1,
      pageSize: 50,
    })
    orders.value = page.items
    if (!cached && page.items.length === 0) {
      errorMessage.value = `未找到支付单 ${payOrderNo.value}`
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载支付收银台失败'
  } finally {
    loading.value = false
  }
}

async function pollPayStatus(manual = false) {
  if (!payOrderNo.value || effectivePayStatus.value !== 'UNPAID') return
  if (manual) refreshing.value = true
  try {
    const detail = await api.getPayOrder(payOrderNo.value).catch(() => null)
    if (detail) {
      payOrder.value = detail.payOrder
      orders.value = detail.orders
      if (detail.payOrder.status === 'PAID') {
        paySession.clearPlacement(payOrderNo.value)
        toast.success('网关支付已确认完成')
      }
    }
  } finally {
    if (manual) refreshing.value = false
  }
}

async function handleWechatJsapiPay() {
  if (!jsapiParams.value || jsapiInvoking.value) return
  payError.value = ''
  jsapiInvoking.value = true
  try {
    const result = await invokeWechatJsapiPay(jsapiParams.value)
    if (result.status === 'ok') {
      toast.success('微信支付已提交，正在确认支付结果')
      await pollPayStatus(true)
    } else if (result.status === 'cancel') {
      toast.info(result.message || '已取消微信支付')
    } else {
      payError.value = result.message || '微信 JSAPI 支付失败'
    }
  } finally {
    jsapiInvoking.value = false
  }
}

async function handleBalancePay() {
  payError.value = ''
  try {
    const res = await api.confirmBalancePayment(payOrderNo.value)
    payOrder.value = res.payOrder
    orders.value = res.orders
    paySession.clearPlacement(payOrderNo.value)
    toast.success('账本余额支付成功')
  } catch (error) {
    if (error instanceof ApiError) {
      payError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    payError.value = error instanceof Error ? error.message : '余额支付失败'
  }
}

async function handleMockGatewayPay() {
  payError.value = ''
  const secret = mockSecret.value.trim()
  if (!secret) {
    payError.value = '请输入 Mock 网关 HMAC-SHA256 签名密钥（或配置 VITE_MOCK_PAY_SECRET）'
    return
  }

  const payload = {
    payOrderNo: payOrderNo.value,
    gatewayTradeNo: `MGW-${payOrderNo.value}-${Date.now()}`,
    paidAmountCents: totalPayAmountCents.value,
    currency: currency.value,
    status: 'SUCCEEDED',
    paidAt: new Date().toISOString(),
  }
  const rawBody = JSON.stringify(payload)

  try {
    const signature = await signHmacSha256Hex(secret, rawBody)
    const res = await api.sendMockPaymentCallback('MOCK_GATEWAY', rawBody, signature)
    payOrder.value = res.payOrder
    orders.value = res.orders
    paySession.clearPlacement(payOrderNo.value)
    toast.success('Mock 网关签名回调支付成功')
  } catch (error) {
    if (error instanceof ApiError) {
      payError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    payError.value = error instanceof Error ? error.message : 'Mock 支付回调失败'
  }
}

async function handleCancelPayOrder() {
  const cancelled = await api.cancelPayOrder(payOrderNo.value)
  payOrder.value = cancelled
  paySession.clearPlacement(payOrderNo.value)
  await loadPayContext()
  toast.success('已取消支付单并释放库存')
}

watch(payOrderNo, () => {
  cancelDialogOpen.value = false
  void loadPayContext()
})

onMounted(() => {
  void loadPayContext()
  timerId = setInterval(() => {
    nowMs.value = Date.now()
  }, 1000)
  pollTimerId = setInterval(() => {
    if (isRealOnlineChannel.value && effectivePayStatus.value === 'UNPAID' && !loading.value) {
      void pollPayStatus(false)
    }
  }, 2500)
})

onUnmounted(() => {
  if (timerId) clearInterval(timerId)
  if (pollTimerId) clearInterval(pollTimerId)
})
</script>

<template>
  <div class="mx-auto max-w-3xl space-y-6">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="text-xl font-semibold tracking-tight text-foreground">支付收银台</h1>
        <p class="mt-0.5 font-mono text-xs text-muted-foreground" data-testid="pay-order-no">
          支付单号：{{ payOrderNo }}
        </p>
      </div>
      <Button type="button" variant="outline" size="sm" @click="router.push('/orders')">
        我的订单
      </Button>
    </div>

    <Skeleton v-if="loading" class="h-64 w-full rounded-2xl" />

    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="loadPayContext" />

    <template v-else>
      <!-- Payment Status / Amount Card -->
      <Card class="rounded-2xl border border-border shadow-panel">
        <CardContent class="flex flex-col gap-4 p-6 sm:flex-row sm:items-center sm:justify-between">
          <div class="space-y-1.5">
            <div class="flex items-center gap-2">
              <StatusBadge :status="effectivePayStatus" data-testid="pay-order-status" />
              <Badge variant="outline">{{ payChannel }}</Badge>
            </div>
            <div class="flex items-baseline gap-2">
              <span class="text-xs text-muted-foreground">应付总额</span>
              <MoneyText :cents="totalPayAmountCents" data-testid="pay-total-amount" class="text-3xl font-bold text-primary" />
            </div>
            <p v-if="!isPaid && !isClosed" class="flex items-center gap-1.5 text-xs text-muted-foreground tabular-nums">
              <Clock class="size-3.5" />
              <span>{{ countdownText }}</span>
            </p>
          </div>

          <div v-if="isPaid" data-testid="pay-success-banner" class="flex flex-col items-start gap-2 rounded-xl border border-success/30 bg-success/10 p-3.5 sm:items-end">
            <div class="flex items-center gap-1.5 text-sm font-semibold text-success">
              <CheckCircle2 class="size-4.5" />
              <span>支付已完成</span>
            </div>
            <Button type="button" size="sm" data-testid="go-orders-btn" @click="router.push('/orders')">
              查看订单状态
            </Button>
          </div>

          <div v-else-if="!isClosed" class="flex flex-wrap items-center gap-2">
            <IdempotentButton
              v-if="payChannel === 'LEDGER_BALANCE'"
              data-testid="balance-pay-btn"
              :action="handleBalancePay"
            >
              <Wallet class="size-4" />
              确认账本余额支付
            </IdempotentButton>
            <Button
              v-if="isRealOnlineChannel"
              type="button"
              variant="outline"
              :disabled="refreshing"
              data-testid="refresh-pay-status-btn"
              @click="pollPayStatus(true)"
            >
              <RefreshCw class="size-4" :class="{ 'animate-spin': refreshing }" />
              刷新支付结果
            </Button>
            <Button
              type="button"
              variant="outline"
              data-testid="cancel-pay-btn"
              @click="cancelDialogOpen = true"
            >
              取消支付
            </Button>
          </div>
        </CardContent>
      </Card>

      <!-- Real Channel QR / Redirect / JSAPI Cashier Card -->
      <Card
        v-if="!isPaid && !isClosed && (qrCodeDataUri || redirectActionUrl || paymentParams)"
        data-testid="real-pay-cashier-card"
        class="rounded-2xl border border-primary/30 bg-primary/5 shadow-panel"
      >
        <CardHeader>
          <CardTitle class="flex items-center gap-2 text-base">
            <QrCode class="size-4 text-primary" />
            <span>{{ payChannel }} 支付指引 ({{ tradeType || 'ONLINE' }})</span>
          </CardTitle>
          <CardDescription>
            系统正在自动轮询支付状态；完成扫码或跳转支付后将自动更新为已支付。
          </CardDescription>
        </CardHeader>
        <CardContent class="space-y-4">
          <div v-if="qrCodeDataUri" class="flex flex-col items-center gap-3 rounded-xl border border-border bg-background p-5">
            <img
              :src="qrCodeDataUri"
              :alt="`${payChannel} 收款二维码`"
              data-testid="pay-qr-image"
              class="size-48 rounded-lg border border-border p-1"
            />
            <p class="font-mono text-xs text-muted-foreground break-all" data-testid="pay-qr-url">
              {{ payUrl }}
            </p>
          </div>

          <div v-if="redirectActionUrl" class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border bg-background p-4">
            <div class="min-w-0 flex-1">
              <p class="text-sm font-medium text-foreground" data-testid="pay-redirect-title">
                {{ mobileExternalPayLabel }}
              </p>
              <p class="mt-0.5 truncate font-mono text-xs text-muted-foreground">{{ redirectActionUrl }}</p>
            </div>
            <a
              :href="redirectActionUrl"
              :target="payEnvironment === 'DESKTOP_BROWSER' ? '_blank' : '_self'"
              rel="noopener noreferrer"
              :data-testid="
                payChannel === 'WECHAT_PAY' && tradeType === 'H5'
                  ? 'mobile-h5-pay-btn'
                  : payChannel === 'ALIPAY' && tradeType === 'WAP'
                    ? 'mobile-wap-pay-btn'
                    : 'pay-redirect-link'
              "
              class="inline-flex items-center gap-1.5 rounded-lg bg-primary px-4 py-2 text-xs font-medium text-primary-foreground"
            >
              <ExternalLink class="size-3.5" />
              {{ payEnvironment === 'MOBILE_BROWSER' ? mobileExternalPayLabel : '立即前往支付' }}
            </a>
          </div>

          <div v-if="paymentParams" data-testid="pay-jsapi-params" class="space-y-3 rounded-xl border border-border bg-background p-4">
            <div v-if="showWechatJsapiAction" class="flex flex-wrap items-center justify-between gap-3">
              <div>
                <p class="text-sm font-medium text-foreground">微信内置浏览器 JSAPI 支付</p>
                <p class="text-xs text-muted-foreground">调用 WeixinJSBridge 拉起微信收银台完成付款</p>
              </div>
              <Button
                type="button"
                size="sm"
                :disabled="jsapiInvoking"
                data-testid="wechat-jsapi-pay-btn"
                @click="handleWechatJsapiPay"
              >
                <CreditCard class="size-3.5" />
                {{ jsapiInvoking ? '正在拉起微信支付...' : '立即微信支付 (JSAPI)' }}
              </Button>
            </div>
            <template v-if="showPaymentDebugParams">
              <p class="text-xs font-medium text-foreground">客户端拉起参数（JSAPI / SDK Payment Params）</p>
              <pre class="overflow-x-auto rounded bg-muted/60 p-3 font-mono text-xs">{{ JSON.stringify(paymentParams, null, 2) }}</pre>
            </template>
          </div>
        </CardContent>
      </Card>

      <!-- Associated Sub-Orders -->
      <Card class="rounded-2xl border border-border shadow-panel">
        <CardHeader>
          <CardTitle class="text-base">关联子订单 ({{ orders.length }})</CardTitle>
          <CardDescription>
            {{ orders.length > 1 ? '跨店订单已拆分为多笔商户子单，本次支付将同步推进所有子单状态。' : '当前支付单对应的订单明细。' }}
          </CardDescription>
        </CardHeader>
        <CardContent class="divide-y divide-border p-0">
          <div
            v-for="ord in orders"
            :key="ord.orderNo"
            :data-testid="`pay-suborder-${ord.orderNo}`"
            class="flex flex-wrap items-center justify-between gap-3 px-6 py-3.5"
          >
            <div class="space-y-1">
              <div class="flex items-center gap-2">
                <span class="font-mono text-xs font-semibold text-foreground">{{ ord.orderNo }}</span>
                <StatusBadge :status="ord.status" />
              </div>
              <div class="flex items-center gap-1.5 text-xs text-muted-foreground">
                <Store class="size-3.5" />
                <span>{{ formatMerchantLabel(ord.merchantId, auth.deploymentPath) }}</span>
              </div>
            </div>
            <div class="flex items-center gap-3">
              <MoneyText :cents="ord.payableAmountCents" class="text-sm font-semibold" />
              <Button type="button" variant="ghost" size="sm" @click="router.push(`/orders/${ord.orderNo}`)">
                详情
              </Button>
            </div>
          </div>
        </CardContent>
      </Card>

      <!-- Gated Dev/Test Mock Payment Gateway Callback Panel -->
      <Card
        v-if="mockPayEnabled && !isPaid && !isClosed"
        data-testid="mock-pay-panel"
        class="rounded-2xl border border-warning/35 bg-warning/5 shadow-panel"
      >
        <CardHeader>
          <CardTitle class="flex items-center gap-2 text-base text-warning">
            <ShieldAlert class="size-4.5" />
            <span>开发/联调模拟网关回调（VITE_ENABLE_MOCK_PAY=true）</span>
          </CardTitle>
          <CardDescription>
            仅限开发测试环境开启。使用浏览器 Web Crypto API 计算 HMAC-SHA256 签名并携带
            <code class="font-mono">X-Mall-Signature</code> 请求 Mock 网关回调端点。
          </CardDescription>
        </CardHeader>
        <CardContent class="space-y-4">
          <div class="space-y-1.5">
            <label for="mock-pay-secret" class="block text-xs font-medium text-foreground">
              支付回调签名密钥（HMAC-SHA256 Secret）
            </label>
            <Input
              id="mock-pay-secret"
              v-model="mockSecret"
              type="password"
              placeholder="输入测试环境 APP_MODULE_MALL_PAYMENT_SECRET"
              data-testid="mock-pay-secret-input"
            />
          </div>

          <p
            v-if="payError"
            role="alert"
            data-testid="pay-error"
            class="rounded-xl border border-danger/30 bg-danger/10 px-3.5 py-2.5 text-xs text-danger"
          >
            {{ payError }}
          </p>

          <IdempotentButton
            data-testid="mock-pay-callback-btn"
            :action="handleMockGatewayPay"
          >
            <CreditCard class="size-4" />
            模拟网关签名回调支付
          </IdempotentButton>
        </CardContent>
      </Card>

      <p
        v-else-if="payError"
        role="alert"
        data-testid="pay-error"
        class="rounded-xl border border-danger/30 bg-danger/10 px-3.5 py-2.5 text-xs text-danger"
      >
        {{ payError }}
      </p>
    </template>

    <ConfirmDialog
      v-model:open="cancelDialogOpen"
      title="确认取消支付单？"
      description="取消后关联的所有子订单将关闭，占用的商品库存与锁定优惠券将立即释放。"
      tone="warning"
      confirm-text="确认取消"
      :on-confirm="handleCancelPayOrder"
    />
  </div>
</template>
