<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { AlertTriangle, CheckCircle2, PackageCheck, RefreshCw, RotateCcw, ShieldCheck, XCircle } from '@lucide/vue'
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
  AfterSaleDetailView,
  AfterSaleStatus,
  AfterSaleView,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const api = getAdminApi()
const auth = useAuthStore()

const loading = ref(true)
const errorMessage = ref('')
const list = shallowRef<AfterSaleView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20

const filters = reactive({
  status: '' as '' | AfterSaleStatus,
  afterSaleNo: '',
  orderNo: '',
  merchantId: '',
})

const canWrite = computed(() => auth.hasPermission('mall:after-sale:write'))
const canArbitrate = computed(() => auth.hasPermission('mall:after-sale:arbitrate'))

const detailOpen = ref(false)
const detailLoading = ref(false)
const detail = shallowRef<AfterSaleDetailView | null>(null)
const detailActionError = ref('')

type ActionKind =
  | 'merchant-approve'
  | 'merchant-reject'
  | 'confirm-receipt'
  | 'arbitrate-approve'
  | 'arbitrate-reject'

const confirmOpen = ref(false)
const confirmKind = ref<ActionKind>('merchant-approve')

const confirmMeta = computed(() => {
  switch (confirmKind.value) {
    case 'merchant-approve':
      return {
        title: '同意售后申请（初审通过）',
        description: '仅退款单将直接触发退款与账本冲正；退货退款单将流转为待买家寄回。',
        tone: 'default' as const,
        reasonRequired: false,
        confirmText: '确认同意退款',
      }
    case 'merchant-reject':
      return {
        title: '驳回售后申请',
        description: '请填写明确的驳回原因，买家可后续发起平台仲裁升级。',
        tone: 'danger' as const,
        reasonRequired: true,
        confirmText: '确认驳回',
      }
    case 'confirm-receipt':
      return {
        title: '确认退货收货并退款',
        description: '确认已收到买家退回商品，系统将按既定规则执行退款与回库。',
        tone: 'default' as const,
        reasonRequired: false,
        confirmText: '确认收货退款',
      }
    case 'arbitrate-approve':
      return {
        title: '平台仲裁：同意退款',
        description: '平台终局裁决同意退款，将立即触发财务退款及结算逆向分摊。',
        tone: 'warning' as const,
        reasonRequired: false,
        confirmText: '仲裁同意退款',
      }
    case 'arbitrate-reject':
      return {
        title: '平台仲裁：驳回售后并关单',
        description: '平台终局裁决驳回售后申请，请填写仲裁结论说明。',
        tone: 'danger' as const,
        reasonRequired: true,
        confirmText: '仲裁驳回',
      }
  }
})

async function fetchAfterSales() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listAfterSales({
      page: page.value,
      pageSize,
      status: filters.status || undefined,
      afterSaleNo: filters.afterSaleNo.trim() || undefined,
      orderNo: filters.orderNo.trim() || undefined,
      merchantId: filters.merchantId.trim() || undefined,
    })
    list.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载售后列表失败'
  } finally {
    loading.value = false
  }
}

function applyFilters() {
  page.value = 1
  void fetchAfterSales()
}

function resetFilters() {
  filters.status = ''
  filters.afterSaleNo = ''
  filters.orderNo = ''
  filters.merchantId = ''
  page.value = 1
  void fetchAfterSales()
}

async function openDetail(row: AfterSaleView) {
  detailOpen.value = true
  detailLoading.value = true
  detailActionError.value = ''
  try {
    detail.value = await api.getAfterSale(row.afterSaleNo)
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '加载售后详情失败')
  } finally {
    detailLoading.value = false
  }
}

function triggerConfirm(kind: ActionKind) {
  detailActionError.value = ''
  confirmKind.value = kind
  confirmOpen.value = true
}

function formatApiError(error: unknown, fallback: string): string {
  if (error instanceof ApiError) {
    return `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
  }
  return error instanceof Error ? error.message : fallback
}

async function executeConfirmedAction(reason: string) {
  if (!detail.value) return
  const no = detail.value.afterSale.afterSaleNo
  detailActionError.value = ''
  try {
    let updated: AfterSaleDetailView
    if (confirmKind.value === 'merchant-approve') {
      updated = await api.merchantReviewAfterSale(no, { decision: 'APPROVE', remark: reason || null })
    } else if (confirmKind.value === 'merchant-reject') {
      updated = await api.merchantReviewAfterSale(no, { decision: 'REJECT', remark: reason || null })
    } else if (confirmKind.value === 'confirm-receipt') {
      updated = await api.confirmReturnReceipt(no, { remark: reason || null })
    } else if (confirmKind.value === 'arbitrate-approve') {
      updated = await api.arbitrateAfterSale(no, { decision: 'APPROVE', remark: reason || null })
    } else {
      updated = await api.arbitrateAfterSale(no, { decision: 'REJECT', remark: reason || null })
    }
    detail.value = updated
    toast.success('售后处理完成')
    await fetchAfterSales()
  } catch (error) {
    const msg = formatApiError(error, '售后处理失败')
    detailActionError.value = msg
    await fetchAfterSales()
    throw new Error(msg)
  }
}

async function handleRetryRefund() {
  if (!detail.value) return
  const no = detail.value.afterSale.afterSaleNo
  detailActionError.value = ''
  try {
    const updated = await api.retryAfterSaleRefund(no)
    detail.value = updated
    toast.success(`售后单 ${no} 退款重试入账完成（${updated.afterSale.status}）`)
    await fetchAfterSales()
  } catch (error) {
    detailActionError.value = formatApiError(error, '重试退款入账失败')
    await fetchAfterSales()
  }
}

onMounted(() => {
  void fetchAfterSales()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">售后审核与平台仲裁台</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          处理退款/退货审核、退货确认收货及争议订单的平台终局仲裁。
        </p>
      </div>

      <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchAfterSales">
        <RefreshCw :class="{ 'animate-spin': loading }" />
        刷新列表
      </Button>
    </div>

    <Card>
      <CardContent class="grid gap-3 p-4 sm:grid-cols-2 lg:grid-cols-5">
        <Select
          v-model="filters.status"
          :options="[
            { label: '全部状态', value: '' },
            { label: '待商户审核 (MERCHANT_REVIEWING)', value: 'MERCHANT_REVIEWING' },
            { label: '平台审核中 (PLATFORM_REVIEWING)', value: 'PLATFORM_REVIEWING' },
            { label: '平台仲裁中 (PLATFORM_ARBITRATING)', value: 'PLATFORM_ARBITRATING' },
            { label: '买家已寄回 (BUYER_RETURNED)', value: 'BUYER_RETURNED' },
            { label: '退款处理中 (REFUNDING)', value: 'REFUNDING' },
            { label: '已退款 (REFUNDED)', value: 'REFUNDED' },
            { label: '商户已驳回 (MERCHANT_REJECTED)', value: 'MERCHANT_REJECTED' },
            { label: '驳回关闭 (CLOSED_REJECTED)', value: 'CLOSED_REJECTED' },
            { label: '已取消 (CANCELLED)', value: 'CANCELLED' },
          ]"
        />
        <Input v-model="filters.afterSaleNo" placeholder="售后单号 afterSaleNo" @keyup.enter="applyFilters" />
        <Input v-model="filters.orderNo" placeholder="关联订单号 orderNo" @keyup.enter="applyFilters" />
        <Input v-model="filters.merchantId" placeholder="商户 ID (可选)" @keyup.enter="applyFilters" />
        <div class="flex items-center gap-2">
          <Button type="button" size="sm" class="flex-1" @click="applyFilters">筛选</Button>
          <Button type="button" variant="outline" size="sm" @click="resetFilters">重置</Button>
        </div>
      </CardContent>
    </Card>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="fetchAfterSales" />

    <Card v-else>
      <CardHeader>
        <CardTitle>售后工单列表</CardTitle>
        <CardDescription>共 {{ total }} 条售后记录</CardDescription>
      </CardHeader>

      <CardContent class="p-0">
        <div v-if="loading" class="space-y-2 p-5">
          <Skeleton v-for="i in 4" :key="i" class="h-12 w-full" />
        </div>

        <div v-else-if="list.length === 0" class="p-5">
          <EmptyState
            title="暂无售后工单"
            description="当前筛选条件下没有需要处理的售后单。"
          >
            <template #icon>
              <ShieldCheck class="size-5" />
            </template>
          </EmptyState>
        </div>

        <div v-else class="overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>售后单号 / 订单号</TableHead>
                <TableHead>类型</TableHead>
                <TableHead class="text-right">申请退款</TableHead>
                <TableHead>订单结算快照</TableHead>
                <TableHead>状态</TableHead>
                <TableHead>申请时间</TableHead>
                <TableHead class="text-right">操作</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="row in list" :key="row.id">
                <TableCell>
                  <p class="font-mono text-xs font-medium text-foreground">{{ row.afterSaleNo }}</p>
                  <p class="font-mono text-[11px] text-muted-foreground">订单 {{ row.orderNo }}</p>
                </TableCell>
                <TableCell>
                  <Badge variant="outline">{{ row.afterSaleType === 'RETURN_REFUND' ? '退货退款' : '仅退款' }}</Badge>
                </TableCell>
                <TableCell class="text-right font-semibold">
                  <MoneyText :cents="row.refundBuyerCents" />
                </TableCell>
                <TableCell>
                  <Badge :variant="row.orderSettledSnapshot ? 'warning' : 'neutral'">
                    {{ row.orderSettledSnapshot ? '已结算订单' : '未结算订单' }}
                  </Badge>
                </TableCell>
                <TableCell>
                  <StatusBadge :status="row.status" />
                </TableCell>
                <TableCell>
                  <UtcDateTime :value="row.createdAt" />
                </TableCell>
                <TableCell class="text-right">
                  <Button type="button" variant="outline" size="sm" class="h-8 px-2.5 text-xs" @click="openDetail(row)">
                    查看与处理
                  </Button>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </div>

        <Pagination
          v-model:page="page"
          :page-size="pageSize"
          :total="total"
          :disabled="loading"
          @change="fetchAfterSales"
        />
      </CardContent>
    </Card>

    <!-- Detail Drawer -->
    <Drawer v-model:open="detailOpen">
      <DrawerContent size="xl">
        <DrawerHeader>
          <DrawerTitle class="text-base font-semibold">
            售后详情 · {{ detail?.afterSale.afterSaleNo }}
          </DrawerTitle>
          <DrawerDescription class="text-xs text-muted-foreground">
            关联订单 {{ detail?.afterSale.orderNo }} · 退款金额拆分与操作审计轨迹
          </DrawerDescription>
        </DrawerHeader>

        <DrawerBody class="space-y-6">
          <div v-if="detailLoading" class="space-y-3">
            <Skeleton class="h-24 w-full" />
            <Skeleton class="h-36 w-full" />
          </div>

          <template v-else-if="detail">
            <div
              v-if="detail.afterSale.status === 'REFUNDING'"
              data-testid="admin-after-sale-refunding-banner"
              class="flex items-start gap-2.5 rounded-xl border border-warning/45 bg-warning/12 px-4 py-3 text-xs text-foreground"
            >
              <AlertTriangle class="mt-0.5 size-4 shrink-0 text-warning" />
              <div class="space-y-1">
                <p class="font-semibold">退款入账处理中断（REFUNDING）</p>
                <p class="text-muted-foreground">
                  外部退款或账本冲正尚未完成，可点击「重试退款入账」幂等恢复推进至 REFUNDED。
                </p>
              </div>
            </div>

            <div class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border bg-muted/40 p-4">
              <div class="flex flex-wrap items-center gap-2">
                <StatusBadge :status="detail.afterSale.status" />
                <Badge variant="outline">
                  {{ detail.afterSale.afterSaleType === 'RETURN_REFUND' ? '退货退款' : '仅退款' }}
                </Badge>
                <Badge :variant="detail.afterSale.orderSettledSnapshot ? 'warning' : 'neutral'">
                  {{ detail.afterSale.orderSettledSnapshot ? '关联订单已结算（需扣回分账）' : '关联订单未结算' }}
                </Badge>
              </div>

              <!-- Action Bar -->
              <div class="flex flex-wrap items-center gap-2">
                <template v-if="detail.afterSale.status === 'MERCHANT_REVIEWING' && canWrite">
                  <Button type="button" size="sm" @click="triggerConfirm('merchant-approve')">
                    <CheckCircle2 class="size-3.5" />
                    同意退款
                  </Button>
                  <Button type="button" variant="destructive" size="sm" @click="triggerConfirm('merchant-reject')">
                    <XCircle class="size-3.5" />
                    驳回并填原因
                  </Button>
                </template>
                <template v-else-if="detail.afterSale.status === 'BUYER_RETURNED' && canWrite">
                  <Button type="button" size="sm" @click="triggerConfirm('confirm-receipt')">
                    <PackageCheck class="size-3.5" />
                    确认收货并退款
                  </Button>
                </template>
                <template
                  v-else-if="
                    (detail.afterSale.status === 'PLATFORM_REVIEWING' ||
                      detail.afterSale.status === 'PLATFORM_ARBITRATING') &&
                    canArbitrate
                  "
                >
                  <Button type="button" size="sm" @click="triggerConfirm('arbitrate-approve')">
                    <CheckCircle2 class="size-3.5" />
                    同意退款（仲裁）
                  </Button>
                  <Button type="button" variant="destructive" size="sm" @click="triggerConfirm('arbitrate-reject')">
                    <XCircle class="size-3.5" />
                    驳回并填原因
                  </Button>
                </template>
                <template v-else-if="detail.afterSale.status === 'REFUNDING' && canWrite">
                  <IdempotentButton
                    size="sm"
                    data-testid="admin-after-sale-retry-btn"
                    :action="handleRetryRefund"
                  >
                    <RotateCcw class="size-3.5" />
                    重试退款入账
                  </IdempotentButton>
                </template>
              </div>
            </div>

            <p
              v-if="detailActionError"
              role="alert"
              data-testid="admin-after-sale-action-error"
              class="rounded-lg border border-danger/30 bg-danger/10 px-3.5 py-2.5 text-xs text-danger"
            >
              {{ detailActionError }}
            </p>

            <div class="grid gap-3 sm:grid-cols-3">
              <div class="rounded-xl border border-border p-3.5">
                <p class="text-xs text-muted-foreground">退还买家实付</p>
                <p class="mt-1 text-base font-semibold">
                  <MoneyText :cents="detail.afterSale.refundBuyerCents" />
                </p>
                <p class="mt-0.5 text-xs text-muted-foreground">
                  商品 <MoneyText :cents="detail.afterSale.refundGoodsCents" /> · 运费
                  <MoneyText :cents="detail.afterSale.refundShippingCents" />
                </p>
              </div>
              <div class="rounded-xl border border-border p-3.5">
                <p class="text-xs text-muted-foreground">优惠扣回拆分</p>
                <p class="mt-1 text-xs text-foreground">
                  平台补贴退回：<MoneyText :cents="detail.afterSale.refundPlatformPromoCents" />
                </p>
                <p class="mt-1 text-xs text-foreground">
                  商户优惠退回：<MoneyText :cents="detail.afterSale.refundMerchantPromoCents" />
                </p>
              </div>
              <div class="rounded-xl border border-border p-3.5">
                <p class="text-xs text-muted-foreground">售后原因说明</p>
                <p class="mt-1 text-xs font-medium text-foreground">{{ detail.afterSale.reasonCode }}</p>
                <p class="mt-0.5 text-xs text-muted-foreground">{{ detail.afterSale.description || '无补充说明' }}</p>
              </div>
            </div>

            <!-- Logs -->
            <div class="space-y-2">
              <h3 class="text-sm font-semibold text-foreground">售后流转审计日志</h3>
              <div class="overflow-x-auto rounded-xl border border-border">
                <Table>
                  <TableHeader>
                    <TableRow>
                      <TableHead>动作</TableHead>
                      <TableHead>状态变更</TableHead>
                      <TableHead>操作角色</TableHead>
                      <TableHead>备注</TableHead>
                      <TableHead>时间</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    <TableRow v-for="log in detail.logs" :key="log.id">
                      <TableCell class="font-mono text-xs">{{ log.action }}</TableCell>
                      <TableCell class="text-xs">
                        {{ log.fromStatus || '—' }} → {{ log.toStatus }}
                      </TableCell>
                      <TableCell>
                        <Badge variant="outline">{{ log.actorType }}</Badge>
                      </TableCell>
                      <TableCell class="text-xs text-muted-foreground">{{ log.remark || '—' }}</TableCell>
                      <TableCell>
                        <UtcDateTime :value="log.createdAt" />
                      </TableCell>
                    </TableRow>
                  </TableBody>
                </Table>
              </div>
            </div>
          </template>
        </DrawerBody>
      </DrawerContent>
    </Drawer>

    <ConfirmDialog
      v-model:open="confirmOpen"
      :title="confirmMeta.title"
      :description="confirmMeta.description"
      :tone="confirmMeta.tone"
      :show-reason="true"
      :reason-required="confirmMeta.reasonRequired"
      :confirm-text="confirmMeta.confirmText"
      :on-confirm="executeConfirmedAction"
    />
  </div>
</template>
