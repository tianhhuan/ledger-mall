<script setup lang="ts">
import { computed, ref, shallowRef } from 'vue'
import { AlertTriangle, CheckCircle2, ShieldCheck, XCircle } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  ConfirmDialog,
  EmptyState,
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
import type { AfterSaleDecision, AfterSaleDetailView } from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'

const api = getMerchantApi()

const afterSaleNoInput = ref('')
const historyList = shallowRef<AfterSaleDetailView[]>([])
const activeDetail = shallowRef<AfterSaleDetailView | null>(null)
const actionError = ref('')

const confirmOpen = ref(false)
const confirmDecision = ref<AfterSaleDecision>('APPROVE')

const confirmMeta = computed(() => {
  if (confirmDecision.value === 'APPROVE') {
    return {
      title: '同意售后申请（初审通过）',
      description:
        '仅退款单将直接触发退款与账本冲正；退货退款单将进入待买家寄回阶段。',
      tone: 'default' as const,
      reasonRequired: false,
      confirmText: '确认同意退款',
    }
  }
  return {
    title: '驳回售后申请',
    description:
      '驳回后请说明明确原因，买家可进一步申请平台客服介入仲裁。',
    tone: 'danger' as const,
    reasonRequired: true,
    confirmText: '确认驳回',
  }
})

function upsertHistory(detail: AfterSaleDetailView) {
  const map = new Map<string, AfterSaleDetailView>()
  map.set(detail.afterSale.afterSaleNo, detail)
  for (const item of historyList.value) {
    if (!map.has(item.afterSale.afterSaleNo)) {
      map.set(item.afterSale.afterSaleNo, item)
    }
  }
  historyList.value = Array.from(map.values())
}

function triggerReview(decision: AfterSaleDecision) {
  actionError.value = ''
  if (!afterSaleNoInput.value.trim()) {
    actionError.value = '请先输入待初审的售后单号（afterSaleNo）'
    return
  }
  confirmDecision.value = decision
  confirmOpen.value = true
}

async function executeReview(remark: string) {
  const no = afterSaleNoInput.value.trim()
  try {
    const updated = await api.reviewAfterSale(no, {
      decision: confirmDecision.value,
      remark: remark || null,
    })
    activeDetail.value = updated
    upsertHistory(updated)
    toast.success(`售后单 ${no} 初审处理完成（${updated.afterSale.status}）`)
  } catch (error) {
    if (error instanceof ApiError) {
      throw new Error(`${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`)
    }
    throw error
  }
}
</script>

<template>
  <div class="space-y-6">
    <div>
      <h1 class="text-2xl font-semibold tracking-tight text-foreground">售后初审台</h1>
      <p class="mt-1 text-sm text-muted-foreground">
        处理归属本店买家的售后退款申请（仅限 MERCHANT_REVIEWING 状态），支持同意退款或驳回说明。
      </p>
    </div>

    <div
      data-testid="after-sale-timeout-banner"
      class="flex items-start gap-2.5 rounded-xl border border-warning/35 bg-warning/10 px-4 py-3 text-xs text-foreground"
    >
      <AlertTriangle class="mt-0.5 size-4 shrink-0 text-warning" />
      <span>
        超时未处理将由系统自动升级平台仲裁；请及时核对买家原因与申请退款金额并完成初审。
      </span>
    </div>

    <!-- Review Action Card -->
    <Card>
      <CardHeader>
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <CardTitle class="text-base">处理待初审售后单</CardTitle>
            <CardDescription>输入买家发起的售后单号（afterSaleNo），执行同意退款或驳回初审。</CardDescription>
          </div>
          <Badge variant="warning">队列焦点：MERCHANT_REVIEWING</Badge>
        </div>
      </CardHeader>
      <CardContent class="space-y-4">
        <div class="flex flex-wrap items-center gap-3">
          <Input
            v-model="afterSaleNoInput"
            class="max-w-sm"
            data-testid="after-sale-no-input"
            placeholder="输入售后单号，如 AS2026..."
          />
          <Button
            type="button"
            data-testid="after-sale-approve-btn"
            @click="triggerReview('APPROVE')"
          >
            <CheckCircle2 class="size-4" />
            同意退款
          </Button>
          <Button
            type="button"
            variant="destructive"
            data-testid="after-sale-reject-btn"
            @click="triggerReview('REJECT')"
          >
            <XCircle class="size-4" />
            驳回并填原因
          </Button>
        </div>

        <p
          v-if="actionError"
          role="alert"
          class="rounded-md bg-danger/10 px-3 py-2 text-xs text-danger"
        >
          {{ actionError }}
        </p>
      </CardContent>
    </Card>

    <!-- Active Detail Result -->
    <Card v-if="activeDetail" data-testid="after-sale-detail-card">
      <CardHeader>
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <CardTitle class="text-base font-mono">{{ activeDetail.afterSale.afterSaleNo }}</CardTitle>
            <CardDescription>关联子订单：{{ activeDetail.afterSale.orderNo }}</CardDescription>
          </div>
          <StatusBadge :status="activeDetail.afterSale.status" />
        </div>
      </CardHeader>
      <CardContent class="space-y-4">
        <div class="grid gap-3 rounded-xl border border-border p-4 text-xs sm:grid-cols-4">
          <div>
            <p class="text-muted-foreground">申请退买家金额</p>
            <p class="mt-1 text-base font-semibold">
              <MoneyText :cents="activeDetail.afterSale.refundBuyerCents" />
            </p>
          </div>
          <div>
            <p class="text-muted-foreground">售后类型</p>
            <p class="mt-1 font-medium text-foreground">{{ activeDetail.afterSale.afterSaleType }}</p>
          </div>
          <div>
            <p class="text-muted-foreground">买家原因码</p>
            <p class="mt-1 font-medium text-foreground">{{ activeDetail.afterSale.reasonCode }}</p>
          </div>
          <div>
            <p class="text-muted-foreground">初审截止时间</p>
            <p class="mt-1 text-foreground">
              <UtcDateTime :value="activeDetail.afterSale.merchantDeadlineAt" />
            </p>
          </div>
          <div v-if="activeDetail.afterSale.description" class="sm:col-span-4">
            <p class="text-muted-foreground">买家补充说明</p>
            <p class="mt-1 text-foreground">{{ activeDetail.afterSale.description }}</p>
          </div>
        </div>

        <div v-if="activeDetail.logs.length > 0" class="space-y-2">
          <h3 class="text-xs font-semibold text-muted-foreground uppercase">处理流水</h3>
          <div class="space-y-1.5">
            <div
              v-for="log in activeDetail.logs"
              :key="log.id"
              class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border px-3 py-2 text-xs"
            >
              <div class="flex items-center gap-2">
                <StatusBadge :status="log.toStatus" />
                <span class="font-medium text-foreground">{{ log.action }}</span>
                <span v-if="log.remark" class="text-muted-foreground">· {{ log.remark }}</span>
              </div>
              <UtcDateTime :value="log.createdAt" class="text-muted-foreground" />
            </div>
          </div>
        </div>
      </CardContent>
    </Card>

    <!-- Session History Table -->
    <Card>
      <CardHeader>
        <CardTitle class="text-base">本会话已处理售后记录</CardTitle>
      </CardHeader>
      <CardContent class="p-0">
        <div v-if="historyList.length === 0" class="p-6">
          <EmptyState
            title="暂无本会话处理记录"
            description="输入待初审的售后单号即可展示退款金额、买家原因并完成初审"
            :icon="ShieldCheck"
          />
        </div>
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>售后单号 / 订单号</TableHead>
              <TableHead>原因</TableHead>
              <TableHead>申请退款金额</TableHead>
              <TableHead>当前状态</TableHead>
              <TableHead>更新时间</TableHead>
              <TableHead class="text-right">操作</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="entry in historyList" :key="entry.afterSale.id">
              <TableCell class="font-mono text-xs">
                <div class="font-semibold">{{ entry.afterSale.afterSaleNo }}</div>
                <div class="text-muted-foreground">{{ entry.afterSale.orderNo }}</div>
              </TableCell>
              <TableCell class="text-xs">{{ entry.afterSale.reasonCode }}</TableCell>
              <TableCell class="text-xs">
                <MoneyText :cents="entry.afterSale.refundBuyerCents" />
              </TableCell>
              <TableCell>
                <StatusBadge :status="entry.afterSale.status" />
              </TableCell>
              <TableCell class="text-xs">
                <UtcDateTime :value="entry.afterSale.updatedAt" />
              </TableCell>
              <TableCell class="text-right">
                <Button
                  type="button"
                  variant="outline"
                  size="sm"
                  @click="activeDetail = entry; afterSaleNoInput = entry.afterSale.afterSaleNo"
                >
                  查看
                </Button>
              </TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </CardContent>
    </Card>

    <ConfirmDialog
      v-model:open="confirmOpen"
      :title="confirmMeta.title"
      :description="confirmMeta.description"
      :tone="confirmMeta.tone"
      :show-reason="true"
      :reason-required="confirmMeta.reasonRequired"
      reason-label="初审意见 / 原因"
      reason-placeholder="请填写售后初审说明"
      :confirm-text="confirmMeta.confirmText"
      :on-confirm="executeReview"
    />
  </div>
</template>
