<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { FileSpreadsheet, Play, RefreshCw, ShieldCheck, Webhook } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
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
  AdminPaymentChannelView,
  ChannelBillBatchView,
  ChannelBillItemView,
  PaymentCallbackLogView,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const api = getAdminApi()

const canWrite = computed(() => auth.hasPermission('mall:ops:write'))
const activeTab = ref<'channels' | 'callbacks' | 'bills'>('channels')

// Channels state
const channelsLoading = ref(true)
const channelsError = ref('')
const channels = shallowRef<AdminPaymentChannelView[]>([])
const lastCompensateSummary = ref('')

// Callbacks state
const cbLoading = ref(false)
const cbList = shallowRef<PaymentCallbackLogView[]>([])
const cbTotal = ref(0)
const cbPage = ref(1)
const cbFilters = reactive({
  channelCode: '',
  verifyStatus: '' as '' | 'VERIFIED' | 'SIGNATURE_FAILED' | 'DECRYPT_FAILED' | 'PARSE_FAILED',
  bizNo: '',
})

// T+1 Bills state
const billsLoading = ref(false)
const billBatches = shallowRef<ChannelBillBatchView[]>([])
const billTotal = ref(0)
const billPage = ref(1)
const billForm = reactive({
  channelCode: 'WECHAT_PAY' as 'WECHAT_PAY' | 'ALIPAY',
  billDate: new Date().toISOString().slice(0, 10),
  billType: 'ALL' as 'ALL' | 'TRADE' | 'REFUND',
})
const itemsDrawerOpen = ref(false)
const selectedBatch = shallowRef<ChannelBillBatchView | null>(null)
const billItems = shallowRef<ChannelBillItemView[]>([])
const billItemsTotal = ref(0)

async function fetchChannels() {
  channelsLoading.value = true
  channelsError.value = ''
  try {
    channels.value = await api.listPaymentChannels()
  } catch (error) {
    channelsError.value = error instanceof Error ? error.message : '加载支付通道配置失败'
  } finally {
    channelsLoading.value = false
  }
}

async function toggleChannel(ch: AdminPaymentChannelView) {
  try {
    await api.updatePaymentChannel(ch.channelCode, {
      enabled: !ch.enabled,
      remark: ch.enabled ? '运营停用' : '运营恢复启用',
    })
    toast.success(`${ch.channelCode} 已${ch.enabled ? '停用' : '启用'}`)
    await fetchChannels()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '更新通道状态失败')
  }
}

async function handleCompensateNow() {
  try {
    const res = await api.triggerPaymentCompensate()
    lastCompensateSummary.value = `查验超时未支付 ${res.checkedUnpaidCount} 笔（补单 PAID ${res.recoveredPaidCount} / 超时关单 ${res.closedTimeoutCount}），收敛退款 ${res.recoveredPaidCount >= 0 ? res.convergedRefundCount : 0}/${res.checkedRefundingCount} 笔，打款同步 ${res.convergedPayoutCount}/${res.checkedPayoutCount} 笔。`
    toast.success('主动查单与补偿巡检已执行')
  } catch (error) {
    if (error instanceof ApiError && error.status === 409) {
      toast.warning(`并发巡检运行中：${error.message}`)
      return
    }
    toast.error(error instanceof Error ? error.message : '触发补偿巡检失败')
  }
}

async function fetchCallbacks() {
  cbLoading.value = true
  try {
    const res = await api.listPaymentCallbacks({
      page: cbPage.value,
      pageSize: 20,
      channelCode: cbFilters.channelCode || undefined,
      verifyStatus: cbFilters.verifyStatus || undefined,
      bizNo: cbFilters.bizNo.trim() || undefined,
    })
    cbList.value = res.items
    cbTotal.value = res.total
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '加载回调审计失败')
  } finally {
    cbLoading.value = false
  }
}

async function fetchBills() {
  billsLoading.value = true
  try {
    const res = await api.listChannelBills({ page: billPage.value, pageSize: 20 })
    billBatches.value = res.items
    billTotal.value = res.total
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '加载对账批次失败')
  } finally {
    billsLoading.value = false
  }
}

async function handleRunChannelBill() {
  try {
    const batch = await api.reconcileChannelBill({
      channelCode: billForm.channelCode,
      billDate: billForm.billDate,
      billType: billForm.billType,
    })
    toast.success(`对账完成 ${batch.batchNo}：一致 ${batch.matchedCount} 笔 / 差异 ${batch.discrepancyCount} 笔`)
    billPage.value = 1
    await fetchBills()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '拉取 T+1 对账单失败')
  }
}

async function openBillItems(batch: ChannelBillBatchView) {
  selectedBatch.value = batch
  itemsDrawerOpen.value = true
  try {
    const res = await api.listChannelBillItems(batch.batchNo, { page: 1, pageSize: 50 })
    billItems.value = res.items
    billItemsTotal.value = res.total
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '加载对账明细失败')
  }
}

function switchTab(tab: 'channels' | 'callbacks' | 'bills') {
  activeTab.value = tab
  if (tab === 'channels') void fetchChannels()
  else if (tab === 'callbacks') void fetchCallbacks()
  else void fetchBills()
}

onMounted(() => {
  void fetchChannels()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">
          支付通道健康、回调审计与 T+1 对账中心
        </h1>
        <p class="mt-1 text-sm text-muted-foreground">
          运行态密钥配置检查（绝不落库明文私钥）、Webhook 防重放审计、主动补偿与微信/支付宝账单核对。
        </p>
      </div>

      <IdempotentButton
        v-if="canWrite"
        data-testid="trigger-payment-compensate-btn"
        size="sm"
        :action="handleCompensateNow"
      >
        <Play class="size-3.5" />
        立即主动查单补偿巡检
      </IdempotentButton>
    </div>

    <div
      v-if="lastCompensateSummary"
      data-testid="compensate-summary-banner"
      class="rounded-xl border border-info/35 bg-info/10 px-4 py-3 text-xs text-foreground"
    >
      {{ lastCompensateSummary }}
    </div>

    <div class="flex flex-wrap gap-2 border-b border-border pb-3">
      <Button
        type="button"
        size="sm"
        :variant="activeTab === 'channels' ? 'default' : 'outline'"
        data-testid="tab-channels"
        @click="switchTab('channels')"
      >
        <ShieldCheck class="size-3.5" />
        支付通道配置
      </Button>
      <Button
        type="button"
        size="sm"
        :variant="activeTab === 'callbacks' ? 'default' : 'outline'"
        data-testid="tab-callbacks"
        @click="switchTab('callbacks')"
      >
        <Webhook class="size-3.5" />
        Webhook 回调审计
      </Button>
      <Button
        type="button"
        size="sm"
        :variant="activeTab === 'bills' ? 'default' : 'outline'"
        data-testid="tab-bills"
        @click="switchTab('bills')"
      >
        <FileSpreadsheet class="size-3.5" />
        T+1 渠道账单核对
      </Button>
    </div>

    <!-- Tab 1: Channels -->
    <template v-if="activeTab === 'channels'">
      <ErrorState v-if="channelsError && !channelsLoading" :message="channelsError" @retry="fetchChannels" />
      <Card v-else>
        <CardHeader class="flex-row items-center justify-between">
          <div>
            <CardTitle>可用支付通道与环境凭证自检</CardTitle>
            <CardDescription>支持运行期实时启停（停用后 C 端不可用对应通道下单）</CardDescription>
          </div>
          <Button type="button" variant="outline" size="sm" @click="fetchChannels">
            <RefreshCw :class="{ 'animate-spin': channelsLoading }" />
            刷新
          </Button>
        </CardHeader>
        <CardContent class="p-0">
          <div v-if="channelsLoading" class="space-y-2 p-5">
            <Skeleton v-for="i in 3" :key="i" class="h-12 w-full" />
          </div>
          <Table v-else>
            <TableHeader>
              <TableRow>
                <TableHead>通道编码</TableHead>
                <TableHead>展示名称</TableHead>
                <TableHead>运行态凭证</TableHead>
                <TableHead>启用状态</TableHead>
                <TableHead>支持交易类型</TableHead>
                <TableHead class="text-right">操作</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="ch in channels" :key="ch.channelCode">
                <TableCell class="font-mono text-xs font-semibold">{{ ch.channelCode }}</TableCell>
                <TableCell class="text-xs">{{ ch.displayName }}</TableCell>
                <TableCell>
                  <Badge :variant="ch.configured ? 'success' : 'warning'">
                    {{ ch.configured ? '密钥已配置' : '未配置环境变量密钥' }}
                  </Badge>
                </TableCell>
                <TableCell>
                  <StatusBadge :status="ch.enabled ? 'ENABLED' : 'DISABLED'" />
                </TableCell>
                <TableCell class="text-xs font-mono">
                  {{ ch.supportedTradeTypes.join(', ') }}
                </TableCell>
                <TableCell class="text-right">
                  <Button
                    v-if="canWrite"
                    type="button"
                    size="sm"
                    :variant="ch.enabled ? 'destructive' : 'outline'"
                    :data-testid="`toggle-channel-${ch.channelCode}`"
                    @click="toggleChannel(ch)"
                  >
                    {{ ch.enabled ? '停用' : '启用' }}
                  </Button>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </CardContent>
      </Card>
    </template>

    <!-- Tab 2: Webhook Callback Logs -->
    <template v-else-if="activeTab === 'callbacks'">
      <Card>
        <CardContent class="grid gap-3 p-4 sm:grid-cols-4">
          <Select
            v-model="cbFilters.channelCode"
            :options="[
              { label: '全部通道', value: '' },
              { label: 'WECHAT_PAY', value: 'WECHAT_PAY' },
              { label: 'ALIPAY', value: 'ALIPAY' },
              { label: 'WECHAT_TRANSFER', value: 'WECHAT_TRANSFER' },
            ]"
          />
          <Select
            v-model="cbFilters.verifyStatus"
            :options="[
              { label: '全部验签状态', value: '' },
              { label: 'VERIFIED (验签通过)', value: 'VERIFIED' },
              { label: 'SIGNATURE_FAILED (验签失败)', value: 'SIGNATURE_FAILED' },
            ]"
          />
          <Input v-model="cbFilters.bizNo" placeholder="业务单号 (PAY/AS/PAYREQ)" />
          <Button type="button" size="sm" @click="() => { cbPage = 1; fetchCallbacks() }">
            查询审计日志
          </Button>
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle>回调审计与防重放记录（{{ cbTotal }}）</CardTitle>
        </CardHeader>
        <CardContent class="p-0">
          <div v-if="cbLoading" class="space-y-2 p-5">
            <Skeleton v-for="i in 3" :key="i" class="h-10 w-full" />
          </div>
          <EmptyState v-else-if="cbList.length === 0" title="暂无网关回调记录" description="Webhook 接收与验签流水将展示在此处。" />
          <Table v-else>
            <TableHeader>
              <TableRow>
                <TableHead>通道 / 类型</TableHead>
                <TableHead>业务单号 / 渠道单号</TableHead>
                <TableHead>防重放 EventID</TableHead>
                <TableHead>验签结果</TableHead>
                <TableHead>处理状态</TableHead>
                <TableHead>接收时间</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="cb in cbList" :key="cb.id">
                <TableCell class="font-mono text-xs">{{ cb.channelCode }} · {{ cb.eventType }}</TableCell>
                <TableCell class="font-mono text-xs">
                  <div>{{ cb.bizNo || '—' }}</div>
                  <div class="text-muted-foreground">{{ cb.gatewayTradeNo || '—' }}</div>
                </TableCell>
                <TableCell class="font-mono text-xs">{{ cb.eventId || 'NULL (未放行防重放)' }}</TableCell>
                <TableCell><StatusBadge :status="cb.verifyStatus" /></TableCell>
                <TableCell>
                  <StatusBadge :status="cb.processStatus" />
                  <p v-if="cb.errorMessage" class="mt-1 max-w-xs truncate text-[11px] text-danger">
                    {{ cb.errorMessage }}
                  </p>
                </TableCell>
                <TableCell><UtcDateTime :value="cb.receivedAt" /></TableCell>
              </TableRow>
            </TableBody>
          </Table>
          <Pagination
            v-if="cbTotal > 20"
            v-model:page="cbPage"
            :total="cbTotal"
            :page-size="20"
            @update:page="fetchCallbacks"
          />
        </CardContent>
      </Card>
    </template>

    <!-- Tab 3: T+1 Channel Bills -->
    <template v-else>
      <Card v-if="canWrite">
        <CardContent class="grid gap-3 p-4 sm:grid-cols-4">
          <Select
            v-model="billForm.channelCode"
            :options="[
              { label: 'WECHAT_PAY 微信账单 (GZIP)', value: 'WECHAT_PAY' },
              { label: 'ALIPAY 支付宝账单 (ZIP)', value: 'ALIPAY' },
            ]"
          />
          <Input v-model="billForm.billDate" type="date" />
          <Select
            v-model="billForm.billType"
            :options="[
              { label: 'ALL (全部)', value: 'ALL' },
              { label: 'TRADE (仅收款)', value: 'TRADE' },
              { label: 'REFUND (仅退款)', value: 'REFUND' },
            ]"
          />
          <IdempotentButton data-testid="run-channel-bill-btn" :action="handleRunChannelBill">
            下载并核对 T+1 账单
          </IdempotentButton>
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle>T+1 渠道对账批次（全额毛流水 + 手续费分项）</CardTitle>
        </CardHeader>
        <CardContent class="p-0">
          <div v-if="billsLoading" class="space-y-2 p-5">
            <Skeleton v-for="i in 3" :key="i" class="h-10 w-full" />
          </div>
          <EmptyState v-else-if="billBatches.length === 0" title="暂无 T+1 对账批次" description="点击上方按钮执行渠道账单拉取核对。" />
          <Table v-else>
            <TableHeader>
              <TableRow>
                <TableHead>批次号 / 账期</TableHead>
                <TableHead>状态</TableHead>
                <TableHead class="text-right">渠道毛收款</TableHead>
                <TableHead class="text-right">渠道毛退款</TableHead>
                <TableHead class="text-right">独立手续费</TableHead>
                <TableHead class="text-right">一致 / 差异</TableHead>
                <TableHead class="text-right">明细</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="b in billBatches" :key="b.batchNo">
                <TableCell class="font-mono text-xs">
                  <div class="font-semibold">{{ b.batchNo }}</div>
                  <div class="text-muted-foreground">{{ b.channelCode }} · {{ b.billDate }}</div>
                </TableCell>
                <TableCell><StatusBadge :status="b.status" /></TableCell>
                <TableCell class="text-right"><MoneyText :cents="b.channelPaidTotalCents" /></TableCell>
                <TableCell class="text-right"><MoneyText :cents="b.channelRefundTotalCents" /></TableCell>
                <TableCell class="text-right"><MoneyText :cents="b.channelFeeTotalCents" /></TableCell>
                <TableCell class="text-right font-mono text-xs">
                  {{ b.matchedCount }} / <span :class="b.discrepancyCount > 0 ? 'text-danger font-bold' : ''">{{ b.discrepancyCount }}</span>
                </TableCell>
                <TableCell class="text-right">
                  <Button type="button" variant="outline" size="sm" @click="openBillItems(b)">
                    查看明细
                  </Button>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </CardContent>
      </Card>

      <Drawer v-model:open="itemsDrawerOpen">
        <DrawerContent size="xl">
          <DrawerHeader>
            <DrawerTitle>对账明细 · {{ selectedBatch?.batchNo }}</DrawerTitle>
            <DrawerDescription>共 {{ billItemsTotal }} 条账单流水对照结果</DrawerDescription>
          </DrawerHeader>
          <DrawerBody>
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>类型 / 单号</TableHead>
                  <TableHead class="text-right">渠道金额</TableHead>
                  <TableHead class="text-right">本地金额</TableHead>
                  <TableHead class="text-right">手续费</TableHead>
                  <TableHead>对账结果</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                <TableRow v-for="it in billItems" :key="it.id">
                  <TableCell class="font-mono text-xs">
                    <div>{{ it.tradeType }} · {{ it.bizNo || '—' }}</div>
                    <div class="text-muted-foreground">{{ it.gatewayTradeNo || '—' }}</div>
                  </TableCell>
                  <TableCell class="text-right"><MoneyText :cents="it.channelAmountCents" /></TableCell>
                  <TableCell class="text-right"><MoneyText :cents="it.localAmountCents" /></TableCell>
                  <TableCell class="text-right"><MoneyText :cents="it.channelFeeCents" /></TableCell>
                  <TableCell>
                    <StatusBadge :status="it.reconcileStatus" />
                    <p v-if="it.discrepancyReason" class="text-[11px] text-danger">{{ it.discrepancyReason }}</p>
                  </TableCell>
                </TableRow>
              </TableBody>
            </Table>
          </DrawerBody>
        </DrawerContent>
      </Drawer>
    </template>
  </div>
</template>
