<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { Activity, AlertTriangle, Eye, RefreshCw, RotateCcw } from '@lucide/vue'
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
  DialogHeader,
  DialogTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
  Input,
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
  OpsHealthSummaryView,
  OutboxEventFilterStatus,
  OutboxEventView,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const api = getAdminApi()

const summaryLoading = ref(true)
const summaryError = ref('')
const summary = shallowRef<OpsHealthSummaryView | null>(null)

const listLoading = ref(true)
const listError = ref('')
const events = shallowRef<OutboxEventView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20

const statusFilter = ref<OutboxEventFilterStatus>('ABNORMAL')
const topicFilter = ref('')
const bizKeyFilter = ref('')

const selectedIds = ref<string[]>([])
const detailEvent = shallowRef<OutboxEventView | null>(null)
const detailOpen = ref(false)

const canWrite = computed(() => auth.hasPermission('mall:ops:write'))
const totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))

const selectableIds = computed(() =>
  events.value.filter((item) => item.status !== 'DONE').map((item) => item.id),
)

const allSelectableChecked = computed(
  () =>
    selectableIds.value.length > 0 &&
    selectableIds.value.every((id) => selectedIds.value.includes(id)),
)

async function fetchSummary() {
  summaryLoading.value = true
  summaryError.value = ''
  try {
    summary.value = await api.getOpsHealthSummary()
  } catch (error) {
    summaryError.value = error instanceof Error ? error.message : '加载系统健康指标失败'
  } finally {
    summaryLoading.value = false
  }
}

async function fetchEvents() {
  listLoading.value = true
  listError.value = ''
  try {
    const result = await api.listOutboxEvents({
      page: page.value,
      pageSize,
      status: statusFilter.value,
      topic: topicFilter.value.trim() || undefined,
      bizKey: bizKeyFilter.value.trim() || undefined,
    })
    events.value = result.items
    total.value = result.total
    selectedIds.value = []
  } catch (error) {
    listError.value = error instanceof Error ? error.message : '加载 Outbox 事件列表失败'
  } finally {
    listLoading.value = false
  }
}

async function refreshAll() {
  await Promise.all([fetchSummary(), fetchEvents()])
}

function toggleSelectAll() {
  if (allSelectableChecked.value) {
    selectedIds.value = []
  } else {
    selectedIds.value = [...selectableIds.value]
  }
}

function toggleRow(id: string) {
  if (selectedIds.value.includes(id)) {
    selectedIds.value = selectedIds.value.filter((item) => item !== id)
  } else {
    selectedIds.value = [...selectedIds.value, id]
  }
}

function openDetail(event: OutboxEventView) {
  detailEvent.value = event
  detailOpen.value = true
}

async function handleRetrySingle(event: OutboxEventView) {
  try {
    const updated = await api.retryOutboxEvent(event.id)
    toast.success(`事件 #${updated.id} 已重置为 PENDING 等待投递`)
    await refreshAll()
  } catch (error) {
    if (error instanceof ApiError && error.status === 409) {
      toast.warning(`事件 #${event.id} 已完成投递（DONE），无需重试`)
      await refreshAll()
      return
    }
    toast.error(error instanceof Error ? error.message : '重试失败')
  }
}

async function handleBatchRetry() {
  if (selectedIds.value.length === 0) {
    toast.warning('请先勾选需要重试的异常/死信事件')
    return
  }
  try {
    const res = await api.batchRetryOutboxEvents({ ids: selectedIds.value })
    toast.success(`批量重试完成：已重置 ${res.retriedCount} 条，跳过 ${res.skippedCount} 条`)
    await refreshAll()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '批量重试失败')
  }
}

function applyFilter() {
  page.value = 1
  void fetchEvents()
}

async function goPage(nextPage: number) {
  if (nextPage < 1 || nextPage > totalPages.value || nextPage === page.value) {
    return
  }
  page.value = nextPage
  await fetchEvents()
}

function statusTone(status: string): 'success' | 'warning' | 'danger' | 'neutral' {
  if (status === 'DONE') return 'success'
  if (status === 'DEAD') return 'danger'
  if (status === 'PENDING') return 'warning'
  return 'neutral'
}

function formatJson(value: unknown): string {
  if (value === null || value === undefined) return '-'
  try {
    return JSON.stringify(value, null, 2)
  } catch {
    return String(value)
  }
}

onMounted(() => {
  void refreshAll()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
      <div>
        <h2 class="text-xl font-semibold text-slate-900">系统健康与任务死信</h2>
        <p class="mt-1 text-sm text-slate-500">
          实时观测 HTTP 延迟、交易核心指标、账务对账与 Outbox 异步任务死信，支持单条与批量幂等重试。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <Button variant="outline" size="sm" :disabled="summaryLoading || listLoading" @click="refreshAll">
          <RefreshCw class="mr-1.5 h-3.5 w-3.5" :class="{ 'animate-spin': summaryLoading || listLoading }" />
          刷新指标与列表
        </Button>
      </div>
    </div>

    <!-- 核心指标卡片 -->
    <ErrorState
      v-if="summaryError && !summary"
      title="加载系统健康指标失败"
      :description="summaryError"
      @retry="fetchSummary"
    />

    <div v-else-if="summaryLoading && !summary" class="grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-4">
      <Skeleton v-for="idx in 4" :key="idx" class="h-32 w-full rounded-xl" />
    </div>

    <div v-else-if="summary" class="grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-4">
      <Card>
        <CardHeader class="pb-2">
          <CardDescription class="flex items-center justify-between">
            <span>HTTP 请求与延迟</span>
            <Activity class="h-4 w-4 text-slate-400" />
          </CardDescription>
          <CardTitle class="text-2xl tabular-nums">{{ summary.httpRequestsTotal }}</CardTitle>
        </CardHeader>
        <CardContent class="space-y-1 text-xs text-slate-500">
          <div class="flex justify-between">
            <span>P95 延迟</span>
            <span class="font-medium text-slate-700 tabular-nums">{{ summary.httpLatencyP95Ms }} ms</span>
          </div>
          <div class="flex justify-between">
            <span>P99 延迟</span>
            <span class="font-medium text-slate-700 tabular-nums">{{ summary.httpLatencyP99Ms }} ms</span>
          </div>
        </CardContent>
      </Card>

      <Card>
        <CardHeader class="pb-2">
          <CardDescription>下单与支付核心指标</CardDescription>
          <CardTitle class="text-2xl tabular-nums">{{ summary.ordersCreatedTotal }}</CardTitle>
        </CardHeader>
        <CardContent class="space-y-1 text-xs text-slate-500">
          <div class="flex justify-between">
            <span>支付成功 / 失败</span>
            <span class="font-medium tabular-nums">
              <span class="text-emerald-600">{{ summary.paymentSuccessTotal }}</span>
              /
              <span class="text-rose-600">{{ summary.paymentFailedTotal }}</span>
            </span>
          </div>
          <div class="flex justify-between">
            <span>秒杀命中 / 限流拦截</span>
            <span class="font-medium tabular-nums">
              <span class="text-slate-700">{{ summary.seckillHitTotal }}</span>
              /
              <span class="text-amber-600">{{ summary.seckillRateLimitedTotal }}</span>
            </span>
          </div>
        </CardContent>
      </Card>

      <Card>
        <CardHeader class="pb-2">
          <CardDescription>售后与仲裁垫付</CardDescription>
          <CardTitle class="text-2xl tabular-nums">{{ summary.afterSalesCreatedTotal }}</CardTitle>
        </CardHeader>
        <CardContent class="space-y-1 text-xs text-slate-500">
          <div class="flex justify-between">
            <span>仲裁平台垫付数</span>
            <span class="font-medium text-slate-700 tabular-nums">{{ summary.afterSalesArbitrationAdvanceTotal }}</span>
          </div>
          <div class="flex justify-between">
            <span>最近账本巡检差异</span>
            <span
              class="font-medium tabular-nums"
              :class="summary.reconcileLastDiscrepancyCount > 0 ? 'text-rose-600' : 'text-emerald-600'"
            >
              {{ summary.reconcileLastDiscrepancyCount }}
            </span>
          </div>
        </CardContent>
      </Card>

      <Card>
        <CardHeader class="pb-2">
          <CardDescription class="flex items-center justify-between">
            <span>Outbox 与支付补偿积压</span>
            <AlertTriangle
              v-if="summary.outboxDeadCount > 0"
              class="h-4 w-4 text-rose-500"
            />
          </CardDescription>
          <CardTitle
            class="text-2xl tabular-nums"
            :class="summary.outboxDeadCount > 0 ? 'text-rose-600' : 'text-slate-900'"
          >
            {{ summary.outboxDeadCount }} 死信
          </CardTitle>
        </CardHeader>
        <CardContent class="space-y-1 text-xs text-slate-500">
          <div class="flex justify-between">
            <span>待投递 / 重试中</span>
            <span class="font-medium text-slate-700 tabular-nums">
              {{ summary.outboxPendingCount }} / {{ summary.outboxRetryingCount }}
            </span>
          </div>
          <div class="flex justify-between">
            <span>支付补偿待处理</span>
            <span class="font-medium text-slate-700 tabular-nums">{{ summary.paymentCompensatePendingCount }}</span>
          </div>
        </CardContent>
      </Card>
    </div>

    <!-- Outbox 死信与异常治理列表 -->
    <Card>
      <CardHeader class="flex flex-col gap-4 border-b border-slate-100 pb-4">
        <div class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
          <div>
            <CardTitle class="text-base">Outbox 异常 / 死信事件治理</CardTitle>
            <CardDescription class="mt-0.5">
              默认展示 DEAD 与带失败记录的 PENDING 事件；重置为 PENDING 后将由 OutboxDispatcher 立即重新投递并写入审计日志。
            </CardDescription>
          </div>
          <IdempotentButton
            v-if="canWrite"
            size="sm"
            variant="default"
            :disabled="selectedIds.length === 0"
            :action="handleBatchRetry"
          >
            <RotateCcw class="mr-1.5 h-3.5 w-3.5" />
            批量重试 ({{ selectedIds.length }})
          </IdempotentButton>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <select
            v-model="statusFilter"
            aria-label="状态筛选"
            class="h-9 rounded-md border border-slate-200 bg-white px-3 text-sm text-slate-700"
            @change="applyFilter"
          >
            <option value="ABNORMAL">全部异常 (DEAD + 失败重试中)</option>
            <option value="DEAD">仅死信 (DEAD)</option>
            <option value="FAILED">仅重试中 (FAILED/RETRYING)</option>
            <option value="PENDING">待处理 (PENDING)</option>
            <option value="DONE">已完成 (DONE)</option>
          </select>
          <Input
            v-model="topicFilter"
            placeholder="按 Topic 精确筛选"
            class="h-9 w-48"
            @keyup.enter="applyFilter"
          />
          <Input
            v-model="bizKeyFilter"
            placeholder="按 BizKey 模糊搜索"
            class="h-9 w-56"
            @keyup.enter="applyFilter"
          />
          <Button size="sm" variant="outline" @click="applyFilter">查询</Button>
        </div>
      </CardHeader>

      <CardContent class="p-0">
        <div v-if="listLoading" class="space-y-3 p-6">
          <Skeleton v-for="idx in 5" :key="idx" class="h-10 w-full" />
        </div>

        <ErrorState
          v-else-if="listError"
          title="加载 Outbox 事件失败"
          :description="listError"
          @retry="fetchEvents"
        />

        <EmptyState
          v-else-if="events.length === 0"
          title="暂无匹配的 Outbox 异常或死信事件"
          description="当前筛选条件下没有需要人工干预的异步任务。"
        />

        <template v-else>
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead v-if="canWrite" class="w-10">
                  <input
                    type="checkbox"
                    aria-label="全选本页可重试事件"
                    :checked="allSelectableChecked"
                    :disabled="selectableIds.length === 0"
                    @change="toggleSelectAll"
                  />
                </TableHead>
                <TableHead>ID</TableHead>
                <TableHead>Topic</TableHead>
                <TableHead>BizKey</TableHead>
                <TableHead>状态</TableHead>
                <TableHead>重试次数</TableHead>
                <TableHead>最近错误</TableHead>
                <TableHead>更新时间</TableHead>
                <TableHead class="text-right">操作</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="event in events" :key="event.id">
                <TableCell v-if="canWrite">
                  <input
                    type="checkbox"
                    :aria-label="`选择事件 ${event.id}`"
                    :checked="selectedIds.includes(event.id)"
                    :disabled="event.status === 'DONE'"
                    @change="toggleRow(event.id)"
                  />
                </TableCell>
                <TableCell class="font-mono text-xs text-slate-600">{{ event.id }}</TableCell>
                <TableCell class="font-mono text-xs">{{ event.topic }}</TableCell>
                <TableCell class="max-w-[180px] truncate font-mono text-xs" :title="event.bizKey">
                  {{ event.bizKey }}
                </TableCell>
                <TableCell>
                  <StatusBadge :status="event.status" :variant="statusTone(event.status)" />
                </TableCell>
                <TableCell class="text-xs tabular-nums">
                  {{ event.retryCount }} / {{ event.maxRetries }}
                </TableCell>
                <TableCell class="max-w-[260px] truncate text-xs text-rose-600" :title="event.lastError ?? ''">
                  {{ event.lastError || '-' }}
                </TableCell>
                <TableCell class="text-xs text-slate-500">
                  <UtcDateTime :value="event.updatedAt" />
                </TableCell>
                <TableCell class="text-right">
                  <div class="flex items-center justify-end gap-1.5">
                    <Button size="sm" variant="ghost" @click="openDetail(event)">
                      <Eye class="mr-1 h-3.5 w-3.5" />
                      堆栈/详情
                    </Button>
                    <IdempotentButton
                      v-if="canWrite && event.status !== 'DONE'"
                      size="sm"
                      variant="outline"
                      :action="() => handleRetrySingle(event)"
                    >
                      <RotateCcw class="mr-1 h-3.5 w-3.5" />
                      一键重试
                    </IdempotentButton>
                  </div>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>

          <div class="flex items-center justify-between border-t border-slate-100 px-6 py-3 text-xs text-slate-500">
            <span>共 {{ total }} 条记录 · 第 {{ page }} / {{ totalPages }} 页</span>
            <div class="flex items-center gap-2">
              <Button variant="outline" size="sm" :disabled="page <= 1" @click="goPage(page - 1)">
                上一页
              </Button>
              <Button variant="outline" size="sm" :disabled="page >= totalPages" @click="goPage(page + 1)">
                下一页
              </Button>
            </div>
          </div>
        </template>
      </CardContent>
    </Card>

    <!-- 错误堆栈与 Payload 详情弹窗 -->
    <Dialog v-model:open="detailOpen">
      <DialogContent class="max-w-2xl">
        <DialogHeader>
          <DialogTitle>Outbox 事件详情 #{{ detailEvent?.id }}</DialogTitle>
          <DialogDescription>
            {{ detailEvent?.topic }} · {{ detailEvent?.bizKey }}
          </DialogDescription>
        </DialogHeader>
        <div v-if="detailEvent" class="space-y-4 text-xs">
          <div class="flex flex-wrap items-center gap-2">
            <Badge variant="outline">状态: {{ detailEvent.status }}</Badge>
            <Badge variant="outline">重试: {{ detailEvent.retryCount }} / {{ detailEvent.maxRetries }}</Badge>
            <Badge v-if="detailEvent.traceId" variant="outline">TraceId: {{ detailEvent.traceId }}</Badge>
          </div>
          <div>
            <div class="mb-1 font-medium text-slate-700">错误堆栈 / 原因 (lastError)</div>
            <pre class="max-h-48 overflow-auto rounded-md bg-rose-50 p-3 font-mono text-xs whitespace-pre-wrap text-rose-800">{{ detailEvent.lastError || '无错误信息' }}</pre>
          </div>
          <div>
            <div class="mb-1 font-medium text-slate-700">事件载荷 (payload)</div>
            <pre class="max-h-56 overflow-auto rounded-md bg-slate-900 p-3 font-mono text-xs whitespace-pre-wrap text-slate-100">{{ formatJson(detailEvent.payload) }}</pre>
          </div>
        </div>
      </DialogContent>
    </Dialog>
  </div>
</template>
