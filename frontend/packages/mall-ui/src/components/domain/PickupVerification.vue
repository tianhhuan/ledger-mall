<script setup lang="ts">
import { nextTick, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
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
} from '../../index'
import type { B2cComponents } from '@ledgermall/api'

type Schemas = B2cComponents['schemas']
type PickupOrderDetailView = Schemas['MallOrderDetailView']
type PickupVerificationLogView = Schemas['MallPickupVerificationLogView']
type PickupVerificationPreviewView = Schemas['MallPickupVerificationPreviewView']
const { realm, api } = defineProps<{
  realm: 'admin' | 'merchant'
  api: {
    lookupPickupVerification(body: Schemas['MallPickupVerificationRequest']): Promise<PickupVerificationPreviewView>
    confirmPickupVerification(body: Required<Schemas['MallPickupConfirmationRequest']>): Promise<PickupOrderDetailView>
    listPickupVerificationLogs(query: { page: number; pageSize: number }): Promise<Schemas['MallPickupVerificationLogPage']>
  }
}>()

type BarcodeDetectorLike = {
  detect(source: HTMLVideoElement): Promise<Array<{ rawValue?: string }>>
}
type BarcodeDetectorCtor = new (options?: { formats?: string[] }) => BarcodeDetectorLike

declare global {
  interface Window { BarcodeDetector?: BarcodeDetectorCtor }
}
const code = ref('')
const lookupBusy = ref(false)
const confirmBusy = ref(false)
const logsLoading = ref(false)
const logsError = ref('')
const preview = shallowRef<(PickupVerificationPreviewView & { code: string; deadline: number }) | null>(null)
const confirmed = shallowRef<PickupOrderDetailView | null>(null)
const logs = shallowRef<PickupVerificationLogView[]>([])
const scanning = ref(false)
const videoRef = ref<HTMLVideoElement | null>(null)
let scanStream: MediaStream | null = null
let scanId = 0
let logsId = 0
let revision = 0
let expiry: ReturnType<typeof setTimeout> | undefined
function invalidate() {
  revision++
  clearTimeout(expiry)
  preview.value = null
  lookupBusy.value = false
}
watch(code, invalidate, { flush: 'sync' })

function expirePreview() {
  invalidate()
  toast.info('凭证已过期，请买家刷新后重新核对')
}

async function loadLogs() {
  const id = ++logsId
  logsLoading.value = true
  logsError.value = ''
  try {
    const res = await api.listPickupVerificationLogs({ page: 1, pageSize: 20 })
    if (id === logsId) logs.value = res.items
  } catch (error) {
    if (id !== logsId) return
    logs.value = []
    logsError.value = error instanceof Error ? error.message : '加载核销记录失败'
  } finally {
    if (id === logsId) logsLoading.value = false
  }
}

async function lookup() {
  const trimmed = code.value.trim()
  if (!trimmed) {
    toast.error('请输入自提短码或凭证串')
    return
  }
  if (lookupBusy.value || confirmBusy.value || scanning.value) return
  invalidate()
  const current = revision
  const started = Date.now()
  lookupBusy.value = true
  confirmed.value = null
  try {
    const result = await api.lookupPickupVerification({ code: trimmed })
    if (revision !== current) return
    const deadline = started + (Date.parse(result.credentialExpiresAt) - Date.parse(result.serverTime))
    const remaining = deadline - Date.now()
    if (!Number.isFinite(remaining) || remaining <= 0 || !result.previewId) {
      expirePreview()
      return
    }
    preview.value = { ...result, code: trimmed, deadline }
    expiry = setTimeout(expirePreview, remaining)
  } catch (error) {
    if (revision !== current) return
    preview.value = null
    toast.error(error instanceof Error ? error.message : '核验凭证失败')
  } finally {
    if (current === revision) {
      lookupBusy.value = false
      await loadLogs()
    }
  }
}

async function confirmVerify() {
  const checked = preview.value
  if (!checked || checked.code !== code.value.trim()) return
  if (confirmBusy.value || lookupBusy.value || scanning.value) return
  if (Date.now() >= checked.deadline) return expirePreview()
  clearTimeout(expiry)
  confirmBusy.value = true
  const current = revision
  try {
    const result = await api.confirmPickupVerification({
      code: checked.code, orderNo: checked.orderNo, storeId: checked.storeId, previewId: checked.previewId,
    })
    if (current !== revision) return
    if (result.order.orderNo !== checked.orderNo || result.order.status !== 'COMPLETED') {
      throw new Error('核销结果与预览不符，请查阅核销记录，不要重复交付')
    }
    confirmed.value = result
    preview.value = null
    code.value = ''
    toast.success('自提核销成功，订单已完成')
    await loadLogs()
  } catch (error) {
    if (current !== revision) return
    invalidate()
    toast.error(error instanceof Error ? error.message : '确认核销失败，请重新核对')
    await loadLogs()
  } finally {
    confirmBusy.value = false
  }
}

function stopScan() {
  scanId++
  scanning.value = false
  if (scanStream) {
    scanStream.getTracks().forEach((track) => track.stop())
    scanStream = null
  }
  if (videoRef.value) videoRef.value.srcObject = null
}

async function startScan() {
  if (confirmBusy.value) return
  invalidate()
  const ctor = window.BarcodeDetector
  if (!ctor || !navigator.mediaDevices?.getUserMedia) {
    toast.info('当前设备不支持摄像头扫码，请输入自提短码或凭证串')
    return
  }
  if (scanning.value) {
    stopScan()
    return
  }
  const id = ++scanId
  scanning.value = true
  preview.value = null
  try {
    const stream = await navigator.mediaDevices.getUserMedia({
      video: { facingMode: 'environment' }, audio: false,
    })
    if (id !== scanId) {
      stream.getTracks().forEach(track => track.stop())
      return
    }
    scanStream = stream
    await nextTick()
    if (id !== scanId) return
    if (videoRef.value) {
      videoRef.value.srcObject = stream
      await videoRef.value.play()
    }
    const detector = new ctor({ formats: ['qr_code'] })
    const scanLoop = async () => {
      while (id === scanId && videoRef.value) {
        try {
          const found = await detector.detect(videoRef.value)
          if (id !== scanId) return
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
    if (id !== scanId) return
    stopScan()
    toast.info('无法启动摄像头扫码，请手动输入短码或凭证串')
  }
}

onMounted(() => {
  void loadLogs()
})
onUnmounted(() => {
  invalidate()
  logsId++
  stopScan()
})
</script>

<template>
  <div class="space-y-5" :data-testid="`${realm}-pickup-verify-view`">
    <div class="flex flex-wrap items-start justify-between gap-3">
      <div>
        <h1 class="flex items-center gap-2 text-2xl font-semibold tracking-tight text-foreground">
          <ScanLine class="size-6 text-primary" /> {{ realm === 'admin' ? '自营门店核销' : '移动扫码核销' }}
        </h1>
        <p class="mt-1 text-xs text-muted-foreground">
          授权核销员可扫码或输入 6 位自提短码核对本店已支付待核销自提订单；凭证限时限次，日志不保存明文码。
        </p>
      </div>
      <Button type="button" variant="outline" size="sm" :disabled="logsLoading" :data-testid="`${realm}-verify-refresh`" @click="loadLogs">
        <RefreshCw :class="{ 'animate-spin': logsLoading }" /> 刷新记录
      </Button>
    </div>

    <Card :data-testid="`${realm}-verify-input-card`">
      <CardHeader class="pb-2">
        <CardTitle class="text-base">扫码 / 输入短码</CardTitle>
        <CardDescription class="text-xs">扫码获取二维码凭证串，或向买家索取 6 位自提短码。</CardDescription>
      </CardHeader>
      <CardContent class="space-y-3">
        <div class="flex flex-wrap items-center gap-2">
          <div class="min-w-64 flex-1">
            <Input v-model="code" placeholder="输入 6 位短码或扫码凭证串" autocomplete="off" :disabled="confirmBusy || scanning" :data-testid="`${realm}-verify-code`" />
          </div>
          <Button type="button" variant="outline" size="sm" :disabled="confirmBusy" :data-testid="`${realm}-verify-scan-btn`" @click="startScan">
            <Camera class="size-4" /> {{ scanning ? '停止扫码' : '扫码' }}
          </Button>
          <Button type="button" size="sm" :disabled="lookupBusy || confirmBusy || scanning" :data-testid="`${realm}-verify-lookup-btn`" @click="lookup">
            <Search class="size-4" /> 核对订单
          </Button>
        </div>
        <video v-if="scanning" ref="videoRef" class="h-56 w-full rounded-xl bg-black object-cover" muted playsinline :data-testid="`${realm}-verify-video`" />
      </CardContent>
    </Card>

    <Card v-if="preview" :data-testid="`${realm}-verify-preview`">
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
          :disabled="confirmBusy || lookupBusy || scanning"
          :data-testid="`${realm}-verify-confirm-btn`"
          @click="confirmVerify"
        >
          <CheckCircle2 class="size-4" /> 确认核销
        </Button>
      </CardContent>
    </Card>

    <Card v-if="confirmed" :data-testid="`${realm}-verify-success`">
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

    <Card :data-testid="`${realm}-verify-logs-card`">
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
              <TableRow v-for="log in logs" :key="log.id" :data-testid="`${realm}-verify-log-${log.id}`">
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
