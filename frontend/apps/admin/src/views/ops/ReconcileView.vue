<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { Play, RefreshCw } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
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
import type { ReconcileLogView } from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const api = getAdminApi()

const loading = ref(true)
const errorMessage = ref('')
const conflictNotice = ref('')
const logs = shallowRef<ReconcileLogView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20

const canTrigger = computed(() => auth.hasPermission('mall:ops:write'))
const totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))

async function fetchLogs() {
  loading.value = true
  errorMessage.value = ''
  try {
    const result = await api.listReconcileLogs({ page: page.value, pageSize })
    logs.value = result.items
    total.value = result.total
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载对账巡检日志失败'
  } finally {
    loading.value = false
  }
}

async function handleTriggerReconcile() {
  conflictNotice.value = ''
  try {
    const latest = await api.triggerReconcileNow()
    if (latest.balanced) {
      toast.success(`对账巡检完成（${latest.runNo}）：账目平衡，核对 ${latest.accountCount} 个账户`)
    } else {
      toast.error(`对账巡检发现差异（${latest.runNo}）：差异账户 ${latest.discrepancyCount} 个`)
    }
    page.value = 1
    await fetchLogs()
  } catch (error) {
    if (error instanceof ApiError && (error.status === 409 || error.errorCode === 'MALL_OPS_JOB_RUNNING')) {
      const msg = '当前已有对账巡检任务正在执行（409 MALL_OPS_JOB_RUNNING），请稍后刷新查看结果。'
      conflictNotice.value = msg
      toast.warning(msg)
      return
    }
    const msg = error instanceof Error ? error.message : '触发对账巡检失败'
    toast.error(msg)
  }
}

async function goPage(nextPage: number) {
  if (nextPage < 1 || nextPage > totalPages.value || nextPage === page.value) return
  page.value = nextPage
  await fetchLogs()
}

onMounted(() => {
  void fetchLogs()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">账本对账巡检</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          查看平台交易账本周期性及手动对账记录，验证借贷平衡与差异账户数。
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2.5">
        <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchLogs">
          <RefreshCw :class="{ 'animate-spin': loading }" />
          刷新列表
        </Button>

        <IdempotentButton
          v-if="canTrigger"
          data-testid="trigger-reconcile-btn"
          size="sm"
          :action="handleTriggerReconcile"
        >
          <Play class="size-3.5" />
          立即执行对账巡检
        </IdempotentButton>
      </div>
    </div>

    <div
      v-if="conflictNotice"
      role="status"
      class="rounded-xl border border-warning/35 bg-warning/10 px-4 py-3 text-sm text-warning"
    >
      {{ conflictNotice }}
    </div>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="fetchLogs" />

    <Card v-else>
      <CardHeader class="flex-row items-center justify-between gap-3">
        <div>
          <CardTitle>巡检历史日志</CardTitle>
          <CardDescription>共 {{ total }} 条对账执行记录</CardDescription>
        </div>
      </CardHeader>

      <CardContent class="p-0">
        <div v-if="loading" class="space-y-2 p-5">
          <Skeleton v-for="i in 4" :key="i" class="h-11 w-full" />
        </div>

        <div v-else-if="logs.length === 0" class="p-5">
          <EmptyState
            title="暂无对账巡检日志"
            description="点击右上角「立即执行对账巡检」可立即触发一次全量账本平衡核验。"
          />
        </div>

        <div v-else class="overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>运行编号</TableHead>
                <TableHead>触发方式</TableHead>
                <TableHead>账本代码</TableHead>
                <TableHead>平衡状态</TableHead>
                <TableHead class="text-right">核对账户数</TableHead>
                <TableHead class="text-right">差异数</TableHead>
                <TableHead>开始时间</TableHead>
                <TableHead>完成时间</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="row in logs" :key="row.id">
                <TableCell class="font-mono text-xs font-medium text-foreground">{{ row.runNo }}</TableCell>
                <TableCell>
                  <StatusBadge :status="row.triggerType" />
                </TableCell>
                <TableCell class="font-mono text-xs text-muted-foreground">{{ row.ledgerCode }}</TableCell>
                <TableCell>
                  <StatusBadge :status="row.balanced" />
                </TableCell>
                <TableCell class="text-right font-medium tabular-nums">{{ row.accountCount }}</TableCell>
                <TableCell
                  class="text-right font-medium tabular-nums"
                  :class="row.discrepancyCount > 0 ? 'text-danger' : 'text-foreground'"
                >
                  {{ row.discrepancyCount }}
                </TableCell>
                <TableCell>
                  <UtcDateTime :value="row.startedAt" />
                </TableCell>
                <TableCell>
                  <UtcDateTime :value="row.finishedAt" />
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </div>

        <div
          v-if="total > pageSize"
          class="flex items-center justify-between border-t border-border px-5 py-3 text-xs text-muted-foreground"
        >
          <span>第 {{ page }} / {{ totalPages }} 页</span>
          <div class="flex gap-2">
            <Button type="button" variant="outline" size="sm" :disabled="page <= 1" @click="goPage(page - 1)">
              上一页
            </Button>
            <Button
              type="button"
              variant="outline"
              size="sm"
              :disabled="page >= totalPages"
              @click="goPage(page + 1)"
            >
              下一页
            </Button>
          </div>
        </div>
      </CardContent>
    </Card>
  </div>
</template>
