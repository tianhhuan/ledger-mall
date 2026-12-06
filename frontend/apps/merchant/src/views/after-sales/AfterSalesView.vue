<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import {
  AlertTriangle,
  CheckCircle2,
  PackageCheck,
  RefreshCw,
  RotateCcw,
  ShieldCheck,
  XCircle,
} from '@lucide/vue'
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
  MoneyText,
  Pagination,
  Skeleton,
  StatusBadge,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  Tabs,
  TabsList,
  TabsTrigger,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type {
  AfterSaleDecision,
  AfterSaleDetailView,
  AfterSaleStatus,
  AfterSaleView,
} from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'

const api = getMerchantApi()

const STATUS_TABS: Array<{ label: string; value: '' | AfterSaleStatus }> = [
  { label: '全部', value: '' },
  { label: '待商户审核', value: 'MERCHANT_REVIEWING' },
  { label: '待买家退货', value: 'WAIT_BUYER_RETURN' },
  { label: '买家已寄回', value: 'BUYER_RETURNED' },
  { label: '退款处理中', value: 'REFUNDING' },
  { label: '平台仲裁中', value: 'PLATFORM_ARBITRATING' },
  { label: '已退款', value: 'REFUNDED' },
  { label: '已驳回', value: 'MERCHANT_REJECTED' },
]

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
})

const detailOpen = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const activeDetail = shallowRef<AfterSaleDetailView | null>(null)
const detailActionError = ref('')

const confirmOpen = ref(false)
const confirmDecision = ref<AfterSaleDecision>('APPROVE')

const confirmReceiptOpen = ref(false)
const confirmReceiptRestock = ref(true)
const confirmReceiptRemark = ref('')

const confirmMeta = computed(() => {
  if (confirmDecision.value === 'APPROVE') {
    return {
      title: '同意售后申请（初审通过）',
      description:
        '仅退款单将校验商户可用余额并预占扣回资金后触发退款与账本冲正；若可用余额不足将直接拦截并返回提示，单据保持待审核状态；退货退款单将进入待买家寄回阶段。',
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

function formatApiError(error: unknown, fallback: string): string {
  if (error instanceof ApiError) {
    const codePrefix = error.errorCode ? `[${error.errorCode}] ` : ''
    return `${codePrefix}${error.message}`
  }
  return error instanceof Error ? error.message : fallback
}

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
    })
    list.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = formatApiError(error, '加载本店售后单列表失败')
  } finally {
    loading.value = false
  }
}

function handleTabChange() {
  page.value = 1
  void fetchAfterSales()
}

function applySearch() {
  page.value = 1
  void fetchAfterSales()
}

function resetFilters() {
  filters.status = ''
  filters.afterSaleNo = ''
  filters.orderNo = ''
  page.value = 1
  void fetchAfterSales()
}

async function openDetail(row: AfterSaleView) {
  detailOpen.value = true
  detailLoading.value = true
  detailError.value = ''
  detailActionError.value = ''
  try {
    activeDetail.value = await api.getAfterSale(row.afterSaleNo)
  } catch (error) {
    detailError.value = formatApiError(error, '加载售后单详情失败')
  } finally {
    detailLoading.value = false
  }
}

function triggerReview(decision: AfterSaleDecision) {
  if (!activeDetail.value) return
  detailActionError.value = ''
  confirmDecision.value = decision
  confirmOpen.value = true
}

async function executeReview(remark: string) {
  if (!activeDetail.value) return
  const no = activeDetail.value.afterSale.afterSaleNo
  detailActionError.value = ''
  try {
    const updated = await api.reviewAfterSale(no, {
      decision: confirmDecision.value,
      remark: remark || null,
    })
    activeDetail.value = updated
    toast.success(`售后单 ${no} 初审处理完成（${updated.afterSale.status}）`)
    await fetchAfterSales()
  } catch (error) {
    const formatted = formatApiError(error, '售后初审执行失败')
    detailActionError.value = formatted
    await fetchAfterSales()
    throw new Error(formatted)
  }
}

async function handleRetryRefund() {
  if (!activeDetail.value) return
  const no = activeDetail.value.afterSale.afterSaleNo
  detailActionError.value = ''
  try {
    const updated = await api.retryAfterSaleRefund(no)
    activeDetail.value = updated
    toast.success(`售后单 ${no} 退款重试入账完成（${updated.afterSale.status}）`)
    await fetchAfterSales()
  } catch (error) {
    detailActionError.value = formatApiError(error, '重试退款入账失败')
    await fetchAfterSales()
  }
}

function openConfirmReceiptModal() {
  if (!activeDetail.value) return
  confirmReceiptRestock.value = activeDetail.value.afterSale.restockOnRefund ?? true
  confirmReceiptRemark.value = ''
  confirmReceiptOpen.value = true
}

async function handleConfirmReturnReceipt() {
  if (!activeDetail.value) return
  const no = activeDetail.value.afterSale.afterSaleNo
  detailActionError.value = ''
  try {
    const updated = await api.confirmReturnReceipt(no, {
      restockOnRefund: confirmReceiptRestock.value,
      remark: confirmReceiptRemark.value.trim() || null,
    })
    activeDetail.value = updated
    confirmReceiptOpen.value = false
    toast.success(`售后单 ${no} 已确认收货并触发退款（${updated.afterSale.status}）`)
    await fetchAfterSales()
  } catch (error) {
    const formatted = formatApiError(error, '确认收货退款失败')
    detailActionError.value = formatted
    confirmReceiptOpen.value = false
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
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">本店售后工作台</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          实时查询并处理归属本店买家的售后单（待商户审核、退款处理中重试入账、平台仲裁中及历史终态）。
        </p>
      </div>

      <Button
        type="button"
        variant="outline"
        size="sm"
        data-testid="merchant-after-sale-refresh-btn"
        :disabled="loading"
        @click="fetchAfterSales"
      >
        <RefreshCw :class="{ 'animate-spin': loading }" />
        刷新列表
      </Button>
    </div>

    <div
      data-testid="after-sale-timeout-banner"
      class="flex items-start gap-2.5 rounded-xl border border-warning/35 bg-warning/10 px-4 py-3 text-xs text-foreground"
    >
      <AlertTriangle class="mt-0.5 size-4 shrink-0 text-warning" />
      <span>
        超时未处理的待审核售后单将由系统自动升级平台仲裁；已结算订单同意退款将先校验可用余额并预占扣回资金，余额不足时单据不会推进至退款中。
      </span>
    </div>

    <Tabs v-model="filters.status" @update:model-value="handleTabChange">
      <TabsList class="flex-wrap">
        <TabsTrigger
          v-for="tab in STATUS_TABS"
          :key="tab.value || 'ALL'"
          :value="tab.value"
          :data-testid="`merchant-as-tab-${tab.value || 'ALL'}`"
        >
          {{ tab.label }}
        </TabsTrigger>
      </TabsList>
    </Tabs>

    <Card>
      <CardContent class="grid gap-3 p-4 sm:grid-cols-3">
        <Input
          v-model="filters.afterSaleNo"
          data-testid="merchant-as-search-no"
          placeholder="搜索售后单号 afterSaleNo"
          @keyup.enter="applySearch"
        />
        <Input
          v-model="filters.orderNo"
          data-testid="merchant-as-search-order"
          placeholder="搜索关联订单号 orderNo"
          @keyup.enter="applySearch"
        />
        <div class="flex items-center gap-2">
          <Button type="button" size="sm" class="flex-1" data-testid="merchant-as-search-btn" @click="applySearch">
            查询
          </Button>
          <Button type="button" variant="outline" size="sm" data-testid="merchant-as-reset-btn" @click="resetFilters">
            重置
          </Button>
        </div>
      </CardContent>
    </Card>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="fetchAfterSales" />

    <Card v-else>
      <CardHeader>
        <CardTitle>本店售后单列表</CardTitle>
        <CardDescription>共 {{ total }} 条售后记录（按创建时间倒序）</CardDescription>
      </CardHeader>

      <CardContent class="p-0">
        <div v-if="loading" class="space-y-2 p-5">
          <Skeleton v-for="i in 4" :key="i" class="h-12 w-full" />
        </div>

        <div v-else-if="list.length === 0" class="p-6">
          <EmptyState
            title="暂无符合条件的售后单"
            description="当前筛选条件下没有本店售后记录。"
            :icon="ShieldCheck"
          />
        </div>

        <div v-else class="overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>售后单号 / 订单号</TableHead>
                <TableHead>类型</TableHead>
                <TableHead>原因</TableHead>
                <TableHead class="text-right">申请退款金额</TableHead>
                <TableHead>结算状态</TableHead>
                <TableHead>当前状态</TableHead>
                <TableHead>创建时间</TableHead>
                <TableHead class="text-right">操作</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow
                v-for="row in list"
                :key="row.id"
                class="cursor-pointer hover:bg-muted/40"
                :data-testid="`merchant-as-row-${row.afterSaleNo}`"
                @click="openDetail(row)"
              >
                <TableCell class="font-mono text-xs">
                  <div class="font-semibold text-foreground">{{ row.afterSaleNo }}</div>
                  <div class="text-[11px] text-muted-foreground">订单 {{ row.orderNo }}</div>
                </TableCell>
                <TableCell>
                  <Badge variant="outline">{{ row.afterSaleType === 'RETURN_REFUND' ? '退货退款' : '仅退款' }}</Badge>
                </TableCell>
                <TableCell class="text-xs">{{ row.reasonCode }}</TableCell>
                <TableCell class="text-right font-semibold">
                  <MoneyText :cents="row.refundBuyerCents" />
                </TableCell>
                <TableCell>
                  <Badge :variant="row.orderSettledSnapshot ? 'warning' : 'neutral'">
                    {{ row.orderSettledSnapshot ? '已结算' : '未结算' }}
                  </Badge>
                </TableCell>
                <TableCell>
                  <StatusBadge :status="row.status" />
                </TableCell>
                <TableCell class="text-xs">
                  <UtcDateTime :value="row.createdAt" />
                </TableCell>
                <TableCell class="text-right">
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    :data-testid="`merchant-as-inspect-${row.afterSaleNo}`"
                    @click.stop="openDetail(row)"
                  >
                    查看详情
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
            售后详情 · {{ activeDetail?.afterSale.afterSaleNo }}
          </DrawerTitle>
          <DrawerDescription class="text-xs text-muted-foreground">
            关联子订单 {{ activeDetail?.afterSale.orderNo }} · 退款明细、处理操作与流转审计流水
          </DrawerDescription>
        </DrawerHeader>

        <DrawerBody class="space-y-5">
          <div v-if="detailLoading" class="space-y-3">
            <Skeleton class="h-24 w-full" />
            <Skeleton class="h-36 w-full" />
          </div>

          <ErrorState v-else-if="detailError" :message="detailError" />

          <template v-else-if="activeDetail">
            <div
              v-if="activeDetail.afterSale.status === 'REFUNDING'"
              data-testid="merchant-after-sale-refunding-banner"
              class="flex items-start gap-2.5 rounded-xl border border-warning/45 bg-warning/12 px-4 py-3 text-xs text-foreground"
            >
              <AlertTriangle class="mt-0.5 size-4 shrink-0 text-warning" />
              <div class="space-y-1">
                <p class="font-semibold">退款入账处理中断（REFUNDING）</p>
                <p class="text-muted-foreground">
                  外部支付通道或账本冲正阶段发生中断，资金 Hold 仍保持保护锁定。请点击下方「重试退款入账」完成幂等续跑与状态收口。
                </p>
              </div>
            </div>

            <div class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border bg-muted/40 p-4">
              <div class="flex flex-wrap items-center gap-2">
                <StatusBadge :status="activeDetail.afterSale.status" />
                <Badge variant="outline">
                  {{ activeDetail.afterSale.afterSaleType === 'RETURN_REFUND' ? '退货退款' : '仅退款' }}
                </Badge>
                <Badge :variant="activeDetail.afterSale.orderSettledSnapshot ? 'warning' : 'neutral'">
                  {{ activeDetail.afterSale.orderSettledSnapshot ? '已结算订单（需扣回分账）' : '未结算订单' }}
                </Badge>
              </div>

              <div class="flex flex-wrap items-center gap-2">
                <template v-if="activeDetail.afterSale.status === 'MERCHANT_REVIEWING'">
                  <Button
                    type="button"
                    size="sm"
                    data-testid="after-sale-approve-btn"
                    @click="triggerReview('APPROVE')"
                  >
                    <CheckCircle2 class="size-3.5" />
                    同意退款
                  </Button>
                  <Button
                    type="button"
                    variant="destructive"
                    size="sm"
                    data-testid="after-sale-reject-btn"
                    @click="triggerReview('REJECT')"
                  >
                    <XCircle class="size-3.5" />
                    驳回并填原因
                  </Button>
                </template>
                <template v-else-if="activeDetail.afterSale.status === 'BUYER_RETURNED' || activeDetail.afterSale.status === 'WAIT_BUYER_RETURN'">
                  <Button
                    type="button"
                    size="sm"
                    data-testid="merchant-after-sale-confirm-receipt-btn"
                    @click="openConfirmReceiptModal"
                  >
                    <PackageCheck class="size-3.5" />
                    确认收货并退款
                  </Button>
                </template>
                <template v-else-if="activeDetail.afterSale.status === 'REFUNDING'">
                  <IdempotentButton
                    size="sm"
                    data-testid="merchant-after-sale-retry-btn"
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
              data-testid="merchant-after-sale-action-error"
              class="rounded-lg border border-danger/30 bg-danger/10 px-3.5 py-2.5 text-xs text-danger"
            >
              {{ detailActionError }}
            </p>

            <div class="grid gap-3 sm:grid-cols-3">
              <div class="rounded-xl border border-border p-3.5">
                <p class="text-xs text-muted-foreground">申请退买家实付</p>
                <p class="mt-1 text-base font-semibold">
                  <MoneyText :cents="activeDetail.afterSale.refundBuyerCents" />
                </p>
                <p class="mt-0.5 text-xs text-muted-foreground">
                  商品 <MoneyText :cents="activeDetail.afterSale.refundGoodsCents" /> · 运费
                  <MoneyText :cents="activeDetail.afterSale.refundShippingCents" />
                </p>
              </div>
              <div class="rounded-xl border border-border p-3.5">
                <p class="text-xs text-muted-foreground">优惠与佣金拆分</p>
                <p class="mt-1 text-xs text-foreground">
                  平台补贴退回：<MoneyText :cents="activeDetail.afterSale.refundPlatformPromoCents" />
                </p>
                <p class="mt-1 text-xs text-foreground">
                  商户优惠退回：<MoneyText :cents="activeDetail.afterSale.refundMerchantPromoCents" />
                </p>
              </div>
              <div class="rounded-xl border border-border p-3.5">
                <p class="text-xs text-muted-foreground">买家原因与SLA</p>
                <p class="mt-1 text-xs font-medium text-foreground">{{ activeDetail.afterSale.reasonCode }}</p>
                <p class="mt-0.5 text-xs text-muted-foreground">
                  {{ activeDetail.afterSale.description || '无补充说明' }}
                </p>
                <p v-if="activeDetail.afterSale.merchantDeadlineAt" class="mt-1 text-[11px] text-muted-foreground">
                  初审截止：<UtcDateTime :value="activeDetail.afterSale.merchantDeadlineAt" />
                </p>
                <p v-if="activeDetail.afterSale.returnTrackingNo" class="mt-1 text-[11px] text-foreground">
                  退货物流：{{ activeDetail.afterSale.returnCarrierCode || '—' }} · {{ activeDetail.afterSale.returnTrackingNo }}
                </p>
              </div>
            </div>

            <div v-if="activeDetail.logs.length > 0" class="space-y-2">
              <h3 class="text-xs font-semibold uppercase text-muted-foreground">处理流水</h3>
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
      reason-label="初审意见 / 原因"
      reason-placeholder="请填写售后初审说明"
      :confirm-text="confirmMeta.confirmText"
      :on-confirm="executeReview"
    />

    <Dialog v-model:open="confirmReceiptOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>确认退货收货并退款</DialogTitle>
          <DialogDescription>
            确认已收到买家退回商品，系统将冻结商户资金并自动发起退款（若余额不足将安全拦截）。
          </DialogDescription>
        </DialogHeader>
        <div class="space-y-3 text-xs">
          <label class="flex items-center gap-2">
            <input
              v-model="confirmReceiptRestock"
              type="checkbox"
              data-testid="confirm-receipt-restock"
            />
            <span class="font-medium text-foreground">退货商品入库并恢复可售库存 (restockOnRefund)</span>
          </label>
          <div class="space-y-1">
            <label class="font-medium text-foreground">验货/收货备注（可选）</label>
            <Input
              v-model="confirmReceiptRemark"
              data-testid="confirm-receipt-remark"
              placeholder="如 商品完好已验收入库"
            />
          </div>
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="confirmReceiptOpen = false">取消</Button>
          <IdempotentButton
            data-testid="merchant-after-sale-confirm-receipt-submit"
            :action="handleConfirmReturnReceipt"
          >
            确认收货退款
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>
