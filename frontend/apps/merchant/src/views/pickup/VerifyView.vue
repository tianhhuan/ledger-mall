<script setup lang="ts">
import { nextTick, onMounted, onUnmounted, ref, shallowRef } from 'vue'
import { Camera, CheckCircle2, ClipboardList, RefreshCw, ScanLine, Search } from '@lucide/vue'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
  Input,
  MoneyText,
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
  PickupOrderDetailView,
  PickupVerificationLogView,
  PickupVerificationPreviewView,
} from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'

type BarcodeDetectorLike = {
  detect(source: HTMLVideoElement): Promise<Array<{ rawValue?: string }>>
}
type BarcodeDetectorCtor = new (options?: { formats?: string[] }) => BarcodeDetectorLike

const api = getMerchantApi()
const code = ref('')
const lookupBusy = ref(false)
const confirmBusy = ref(false)
const logsLoading = ref(false)
const logsError = ref('')
const preview = shallowRef<PickupVerificationPreviewView | null>(null)
const confirmed = shallowRef<PickupOrderDetailView | null>(null)
const logs = shallowRef<PickupVerificationLogView[]>([])
const scanning = ref(false)
const videoRef = ref<HTMLVideoElement | null>(null)
let scanStream: MediaStream | null = null

async function loadLogs() {
  logsLoading.value = true
  logsError.value = ''
  try {
    const res = await api.listPickupVerificationLogs({ page: 1, pageSize: 20 })
    logs.value = res.items
  } catch (error) {
    logsError.value = error instanceof Error ? error.message : '加载核销记录失败'
  } finally {
    logsLoading.value = false
  }
}

async function lookup() {
  const trimmed = code.value.trim()
  if (!trimmed) {
    toast.error('请输入自提短码或凭证串')
    return
  }
  if (lookupBusy.value) return
  lookupBusy.value = true
  confirmed.value = null
  try {
    preview.value = await api.lookupPickupVerification({ code: trimmed })
  } catch (error) {
    preview.value = null
    toast.error(error instanceof Error ? error.message : '核验凭证失败')
  } finally {
    lookupBusy.value = false
    await loadLogs()
  }
}

async function confirmVerify() {
  const trimmed = code.value.trim()
  if (!preview.value || !trimmed) return
  if (confirmBusy.value) return
  confirmBusy.value = true
  try {
    confirmed.value = await api.confirmPickupVerification({ code: trimmed })
    preview.value = null
    code.value = ''
    toast.success('自提核销成功，订单已完成')
    await loadLogs()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '确认核销失败')
    await loadLogs()
  } finally {
    confirmBusy.value = false
  }
}

function stopScan() {
  scanning.value = false
  if (scanStream) {
    scanStream.getTracks().forEach((track) => track.stop())
    scanStream = null
  }
  if (videoRef.value) videoRef.value.srcObject = null
}

async function startScan() {
  const ctor = (window as unknown as { BarcodeDetector?: BarcodeDetectorCtor }).BarcodeDetector
  if (!ctor || !navigator.mediaDevices?.getUserMedia) {
    toast.info('当前设备不支持摄像头扫码，请输入自提短码或凭证串')
    return
  }
  if (scanning.value) {
    stopScan()
    return
  }
  try {
    scanStream = await navigator.mediaDevices.getUserMedia({
      video: { facingMode: 'environment' }, audio: false,
    })
    scanning.value = true
    await nextTick()
    if (videoRef.value) {
      videoRef.value.srcObject = scanStream
      await videoRef.value.play().catch(() => {})
    }
    const detector = new ctor({ formats: ['qr_code'] })
    const scanLoop = async () => {
      while (scanning.value && videoRef.value) {
        try {
          const found = await detector.detect(videoRef.value)
          const raw = found.find((item) => item.rawValue)?.rawValue
          if (raw) {
            code.value = raw
            stopScan()
            await lookup()
            return
          }
        } catch {
          // keep scanning; detection failures are non-fatal
        }
        await new Promise((resolve) => setTimeout(resolve, 300))
      }
    }
    void scanLoop()
  } catch {
    stopScan()
    toast.info('无法启动摄像头扫码，请手动输入短码或凭证串')
  }
}

onMounted(() => {
  void loadLogs()
})
onUnmounted(() => {
  stopScan()
})
</script>

<template>
  <div class="space-y-5" data-testid="merchant-pickup-verify-view">
    <div class="flex flex-wrap items-start justify-between gap-3">
      <div>
        <h1 class="flex items-center gap-2 text-2xl font-semibold tracking-tight text-foreground">
          <ScanLine class="size-6 text-primary" /> 移动扫码核销
        </h1>
        <p class="mt-1 text-xs text-muted-foreground">
          授权核销员可扫码或输入 6 位自提短码核对本店已支付待核销自提订单；凭证限时限次，日志不保存明文码。
        </p>
      </div>
      <Button type="button" variant="outline" size="sm" :disabled="logsLoading" data-testid="merchant-verify-refresh" @click="loadLogs">
        <RefreshCw :class="{ 'animate-spin': logsLoading }" /> 刷新记录
      </Button>
    </div>

    <Card data-testid="merchant-verify-input-card">
      <CardHeader class="pb-2">
        <CardTitle class="text-base">扫码 / 输入短码</CardTitle>
        <CardDescription class="text-xs">扫码获取二维码凭证串，或向买家索取 6 位自提短码。</CardDescription>
      </CardHeader>
      <CardContent class="space-y-3">
        <div class="flex flex-wrap items-center gap-2">
          <div class="min-w-64 flex-1">
            <Input v-model="code" placeholder="输入 6 位短码或扫码凭证串" data-testid="merchant-verify-code" />
          </div>
          <Button type="button" variant="outline" size="sm" data-testid="merchant-verify-scan-btn" @click="startScan">
            <Camera class="size-4" /> {{ scanning ? '停止扫码' : '扫码' }}
          </Button>
          <Button type="button" size="sm" :disabled="lookupBusy" data-testid="merchant-verify-lookup-btn" @click="lookup">
            <Search class="size-4" /> 核对订单
          </Button>
        </div>
        <video v-if="scanning" ref="videoRef" class="h-56 w-full rounded-xl bg-black object-cover" muted playsinline data-testid="merchant-verify-video" />
      </CardContent>
    </Card>

    <Card v-if="preview" data-testid="merchant-verify-preview">
      <CardHeader class="pb-2">
        <CardTitle class="text-base">核对订单 · {{ preview.orderNo }}</CardTitle>
        <CardDescription class="text-xs">
          门店：{{ preview.storeName }} · {{ preview.storeAddress }}
        </CardDescription>
      </CardHeader>
      <CardContent class="space-y-3 text-sm">
        <div class="grid gap-2 sm:grid-cols-3">
          <div>状态：<StatusBadge :status="preview.orderStatus" /></div>
          <div>下单会员：<span class="font-medium">{{ preview.buyerDisplayName }}</span></div>
          <div>实付：<MoneyText :cents="preview.payableAmountCents" class="font-semibold text-primary" /></div>
          <div class="text-xs text-muted-foreground">已退款：<MoneyText :cents="preview.refundedAmountCents" /></div>
          <div class="text-xs text-muted-foreground">凭证有效至：<UtcDateTime :value="preview.credentialExpiresAt" /></div>
          <div class="text-xs text-muted-foreground">剩余尝试次数：{{ preview.attemptsRemaining }}</div>
        </div>
        <Table>
          <TableHeader>
            <TableRow><TableHead>商品</TableHead><TableHead>规格</TableHead><TableHead class="text-right">数量</TableHead><TableHead class="text-right">已退</TableHead></TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="item in preview.items" :key="item.id">
              <TableCell class="text-xs">{{ item.spuTitle }}</TableCell>
              <TableCell class="text-xs">{{ item.skuName }}</TableCell>
              <TableCell class="text-right text-xs">{{ item.quantity }}</TableCell>
              <TableCell class="text-right text-xs">{{ item.refundedQty }}</TableCell>
            </TableRow>
          </TableBody>
        </Table>
        <Button
          type="button"
          class="w-full sm:w-auto"
          :disabled="confirmBusy"
          data-testid="merchant-verify-confirm-btn"
          @click="confirmVerify"
        >
          <CheckCircle2 class="size-4" /> 确认核销
        </Button>
      </CardContent>
    </Card>

    <Card v-if="confirmed" data-testid="merchant-verify-success">
      <CardContent class="flex flex-wrap items-center justify-between gap-3 p-4">
        <div class="flex items-center gap-2 text-sm font-medium text-success">
          <CheckCircle2 class="size-5" /> 核销成功：订单 {{ confirmed.order.orderNo }} 已完成
        </div>
        <div class="flex items-center gap-2 text-xs text-muted-foreground">
          <StatusBadge :status="confirmed.order.status" />
          <span>完成时间：<UtcDateTime :value="confirmed.order.completedAt" /></span>
        </div>
      </CardContent>
    </Card>

    <Card data-testid="merchant-verify-logs-card">
      <CardHeader class="pb-2">
        <CardTitle class="flex items-center gap-2 text-base"><ClipboardList class="size-4" /> 核销记录与审计</CardTitle>
        <CardDescription class="text-xs">仅显示当前授权门店记录；保存操作人、动作、时间与失败原因，不保存明文凭证码。</CardDescription>
      </CardHeader>
      <CardContent>
        <ErrorState v-if="logsError" :message="logsError" @retry="loadLogs" />
        <EmptyState v-else-if="logs.length === 0 && !logsLoading" title="暂无核销记录" description="核销员完成查询或核销后将留痕。" />
        <div v-else class="overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>时间</TableHead><TableHead>门店</TableHead><TableHead>动作</TableHead>
                <TableHead>渠道</TableHead><TableHead>结果</TableHead><TableHead>订单</TableHead>
                <TableHead>操作人</TableHead><TableHead>原因</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="log in logs" :key="log.id" :data-testid="`merchant-verify-log-${log.id}`">
                <TableCell class="text-[11px]"><UtcDateTime :value="log.createdAt" /></TableCell>
                <TableCell class="text-xs">#{{ log.storeId }}</TableCell>
                <TableCell class="text-xs">{{ log.action }}</TableCell>
                <TableCell class="text-xs">{{ log.channel }}</TableCell>
                <TableCell><Badge :variant="log.result === 'SUCCESS' ? 'success' : 'danger'">{{ log.result }}</Badge></TableCell>
                <TableCell class="text-xs">{{ log.orderNo || '—' }}</TableCell>
                <TableCell class="text-xs">{{ log.operatorId ? `#${log.operatorId}` : '—' }}</TableCell>
                <TableCell class="text-xs">{{ log.reasonCode || '—' }}</TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </div>
      </CardContent>
    </Card>
  </div>
</template>
