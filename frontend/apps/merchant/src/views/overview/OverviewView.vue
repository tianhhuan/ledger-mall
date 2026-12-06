<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import {
  ArrowRight,
  Boxes,
  Landmark,
  Package,
  ReceiptText,
  RefreshCw,
  RotateCcw,
  ShieldCheck,
  ShoppingBag,
  Store,
  TrendingUp,
  Users,
  Wallet,
} from '@lucide/vue'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  EmptyState,
  MoneyText,
  Select,
  StatusBadge,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  toast,
} from '@ledgermall/ui'
import type { FinancialOverviewView, ProductSalesRankItem } from '@/api/merchantClient'
import { getMerchantApi, useMerchantAuthStore } from '@/stores/auth'

const auth = useMerchantAuthStore()
const api = getMerchantApi()
const refreshing = ref(false)

const merchant = computed(() => auth.merchant)
const operator = computed(() => auth.operator)
const balance = computed(() => merchant.value?.settlementBalance)
const depositBalance = computed(() => merchant.value?.depositBalance)

const rangeDays = ref<'7' | '30' | '90'>('30')
const analyticsLoading = ref(false)
const analyticsError = ref('')
const overview = shallowRef<FinancialOverviewView | null>(null)
const productSales = shallowRef<ProductSalesRankItem[]>([])

const rangeOptions = [
  { label: '近 7 天', value: '7' },
  { label: '近 30 天', value: '30' },
  { label: '近 90 天', value: '90' },
]

const commissionText = computed(() => {
  const bps = merchant.value?.defaultCommissionBps
  if (bps === null || bps === undefined) return '—'
  return `${(bps / 100).toFixed(2)}%（${bps} bps）`
})

function resolveWindow(days: number): { from: string; to: string } {
  const to = new Date()
  const from = new Date(to.getTime() - days * 24 * 60 * 60 * 1000)
  return { from: from.toISOString(), to: to.toISOString() }
}

async function loadAnalytics() {
  if (!auth.isAuthenticated) return
  analyticsLoading.value = true
  analyticsError.value = ''
  try {
    const window = resolveWindow(Number(rangeDays.value))
    const [ov, sales] = await Promise.all([
      api.getFinancialOverview(window),
      api.listProductSales({ ...window, limit: 10 }),
    ])
    overview.value = ov
    productSales.value = sales.items
  } catch (error) {
    analyticsError.value = error instanceof Error ? error.message : '加载经营统计失败'
  } finally {
    analyticsLoading.value = false
  }
}

async function handleRefresh() {
  if (refreshing.value) return
  refreshing.value = true
  try {
    await auth.refreshMe()
    await loadAnalytics()
    toast.success('商户档案与经营数据已刷新')
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '刷新商户信息失败')
  } finally {
    refreshing.value = false
  }
}

function handleRangeChange(val: string | number) {
  rangeDays.value = String(val) as '7' | '30' | '90'
  void loadAnalytics()
}

onMounted(() => {
  void loadAnalytics()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">商户工作台与财务经营总览</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          实时查看当前商户主体状态、财务级经营大盘、账户余额与快捷工作入口。
        </p>
      </div>

      <div class="flex items-center gap-2">
        <div class="w-32">
          <Select
            :model-value="rangeDays"
            :options="rangeOptions"
            data-testid="merchant-overview-range-select"
            @update:model-value="handleRangeChange"
          />
        </div>
        <Button
          type="button"
          variant="outline"
          size="sm"
          :disabled="refreshing || analyticsLoading"
          data-testid="overview-refresh-btn"
          @click="handleRefresh"
        >
          <RefreshCw :class="{ 'animate-spin': refreshing || analyticsLoading }" />
          刷新概览
        </Button>
      </div>
    </div>

    <!-- Financial-Grade Business Overview -->
    <Card data-testid="merchant-financial-overview-card">
      <CardHeader class="pb-3">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <CardTitle class="text-base">财务级经营大盘（近 {{ rangeDays }} 天 · UTC 口径）</CardTitle>
            <CardDescription>
              支付 GMV 按 mall_pay_order.paid_at 聚合；退款总额按 mall_after_sale.refunded_at 聚合；订单趋势剔除 PENDING_PAYMENT 与 CLOSED。
            </CardDescription>
          </div>
          <Badge variant="neutral">本店精确聚合</Badge>
        </div>
      </CardHeader>
      <CardContent class="space-y-4">
        <p v-if="analyticsError && !overview" class="text-xs text-muted-foreground">
          {{ analyticsError }}
        </p>
        <div class="grid gap-4 sm:grid-cols-2 lg:grid-cols-5">
          <div class="rounded-xl border border-border bg-muted/30 p-4">
            <div class="flex items-center justify-between text-xs text-muted-foreground">
              <span>支付 GMV（paid_at）</span>
              <TrendingUp class="size-4 text-primary" />
            </div>
            <p class="mt-2 text-2xl font-semibold text-foreground" data-testid="merchant-overview-paid-gmv">
              <MoneyText :cents="overview?.paidGmvCents ?? 0" />
            </p>
          </div>
          <div class="rounded-xl border border-border bg-muted/30 p-4">
            <div class="flex items-center justify-between text-xs text-muted-foreground">
              <span>退款总额（refunded_at）</span>
              <RotateCcw class="size-4 text-warning" />
            </div>
            <p class="mt-2 text-2xl font-semibold text-foreground" data-testid="merchant-overview-refund-total">
              <MoneyText :cents="overview?.refundTotalCents ?? 0" tone="negative" />
            </p>
          </div>
          <div class="rounded-xl border border-border bg-muted/30 p-4">
            <div class="flex items-center justify-between text-xs text-muted-foreground">
              <span>净成交额（GMV - 退款）</span>
              <Wallet class="size-4 text-success" />
            </div>
            <p class="mt-2 text-2xl font-semibold text-foreground" data-testid="merchant-overview-net-turnover">
              <MoneyText :cents="overview?.netTurnoverCents ?? 0" tone="positive" />
            </p>
          </div>
          <div class="rounded-xl border border-border bg-muted/30 p-4">
            <div class="flex items-center justify-between text-xs text-muted-foreground">
              <span>有效付费订单数</span>
              <ShoppingBag class="size-4 text-info" />
            </div>
            <p class="mt-2 text-2xl font-semibold tabular-nums text-foreground" data-testid="merchant-overview-order-count">
              {{ overview?.paidOrderCount ?? 0 }}
            </p>
            <p class="mt-1 text-[11px] text-muted-foreground">剔除未支付与已关闭</p>
          </div>
          <div class="rounded-xl border border-border bg-muted/30 p-4">
            <div class="flex items-center justify-between text-xs text-muted-foreground">
              <span>商品实付分摊总额</span>
              <Boxes class="size-4 text-primary" />
            </div>
            <p class="mt-2 text-2xl font-semibold text-foreground" data-testid="merchant-overview-item-payable">
              <MoneyText :cents="overview?.itemPayableAmountCents ?? 0" />
            </p>
            <p class="mt-1 text-[11px] text-muted-foreground">mall_order_item 实付分摊</p>
          </div>
        </div>

        <div v-if="overview" class="grid gap-4 lg:grid-cols-2">
          <div class="rounded-xl border border-border p-4">
            <h3 class="text-sm font-semibold text-foreground">按日趋势明细</h3>
            <EmptyState
              v-if="overview.trend.length === 0"
              title="选定周期暂无成交或退款"
              description="订单支付或售后退款后自动按 UTC 日期统计。"
            />
            <Table v-else class="mt-2">
              <TableHeader>
                <TableRow>
                  <TableHead>日期</TableHead>
                  <TableHead class="text-right">订单数</TableHead>
                  <TableHead class="text-right">支付 GMV</TableHead>
                  <TableHead class="text-right">退款</TableHead>
                  <TableHead class="text-right">净成交额</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                <TableRow v-for="pt in overview.trend" :key="pt.date">
                  <TableCell class="font-mono text-xs">{{ pt.date }}</TableCell>
                  <TableCell class="text-right tabular-nums">{{ pt.orderCount }}</TableCell>
                  <TableCell class="text-right"><MoneyText :cents="pt.paidGmvCents" /></TableCell>
                  <TableCell class="text-right"><MoneyText :cents="pt.refundTotalCents" tone="negative" /></TableCell>
                  <TableCell class="text-right"><MoneyText :cents="pt.netTurnoverCents" tone="positive" /></TableCell>
                </TableRow>
              </TableBody>
            </Table>
          </div>

          <div class="rounded-xl border border-border p-4">
            <h3 class="text-sm font-semibold text-foreground">本店商品销售额排行</h3>
            <EmptyState
              v-if="productSales.length === 0"
              title="暂无商品销售明细"
              description="仅统计已支付有效订单的商品实付分摊额。"
            />
            <Table v-else class="mt-2">
              <TableHeader>
                <TableRow>
                  <TableHead>SPU</TableHead>
                  <TableHead class="text-right">销量/退</TableHead>
                  <TableHead class="text-right">实付分摊额</TableHead>
                  <TableHead class="text-right">净销售额</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                <TableRow v-for="item in productSales" :key="item.spuId">
                  <TableCell class="max-w-44 truncate text-xs font-medium">{{ item.spuTitle }}</TableCell>
                  <TableCell class="text-right text-xs tabular-nums">{{ item.soldQty }} / {{ item.refundedQty }}</TableCell>
                  <TableCell class="text-right"><MoneyText :cents="item.payableAmountCents" /></TableCell>
                  <TableCell class="text-right"><MoneyText :cents="item.netSalesCents" tone="positive" /></TableCell>
                </TableRow>
              </TableBody>
            </Table>
          </div>
        </div>
      </CardContent>
    </Card>

    <!-- Merchant Identity Card -->
    <Card data-testid="merchant-identity-card">
      <CardHeader class="flex flex-row flex-wrap items-start justify-between gap-4">
        <div class="flex items-center gap-3">
          <span class="grid size-11 place-items-center rounded-xl bg-primary/10 text-primary">
            <Store class="size-5" />
          </span>
          <div>
            <div class="flex flex-wrap items-center gap-2">
              <CardTitle class="text-lg">{{ merchant?.merchantName || '—' }}</CardTitle>
              <StatusBadge v-if="merchant?.status" :status="merchant.status" />
              <Badge v-if="merchant?.productAuditExempt" variant="info">商品免审</Badge>
              <Badge v-if="merchant?.settlementDelayDays" variant="neutral">
                结算 T+{{ merchant.settlementDelayDays }}
              </Badge>
            </div>
            <CardDescription class="mt-0.5">
              商户编码：<span class="font-mono">{{ merchant?.merchantCode || '—' }}</span>
              · 商户 ID：<span class="font-mono">{{ merchant?.merchantId || '—' }}</span>
            </CardDescription>
          </div>
        </div>

        <div class="flex items-center gap-2">
          <Badge variant="info" data-testid="overview-role-badge">
            当前角色：{{ auth.role || '—' }}
          </Badge>
          <Badge variant="neutral">
            操作员：{{ operator?.displayName || operator?.username || '—' }}
          </Badge>
        </div>
      </CardHeader>

      <CardContent class="grid gap-4 border-t border-border pt-5 sm:grid-cols-2 lg:grid-cols-4">
        <div>
          <p class="text-xs text-muted-foreground">平台核定默认抽佣率</p>
          <p class="mt-1 text-sm font-semibold text-foreground" data-testid="overview-commission-bps">
            {{ commissionText }}
          </p>
        </div>
        <div>
          <p class="text-xs text-muted-foreground">最低提现门槛</p>
          <p class="mt-1 text-sm font-semibold text-foreground">
            <MoneyText :cents="merchant?.minWithdrawCents ?? 0" />
          </p>
        </div>
        <div>
          <p class="text-xs text-muted-foreground">结算收款银行（脱敏）</p>
          <p class="mt-1 font-mono text-sm font-medium text-foreground">
            {{ merchant?.settlementBankAccountMasked || '—' }}
          </p>
          <p class="text-xs text-muted-foreground">
            {{ merchant?.settlementBankName || '—' }}
          </p>
        </div>
        <div>
          <p class="text-xs text-muted-foreground">联系人</p>
          <p class="mt-1 text-sm font-medium text-foreground">
            {{ merchant?.contactName || '—' }} · {{ merchant?.contactMobile || '—' }}
          </p>
        </div>
      </CardContent>
    </Card>

    <!-- Ledger Balance Card (OWNER / FINANCE ONLY) -->
    <Card v-if="auth.hasFinanceAccess" data-testid="overview-ledger-card">
      <CardHeader>
        <div class="flex items-center justify-between gap-2">
          <div class="flex items-center gap-2">
            <Landmark class="size-4 text-primary" />
            <CardTitle class="text-base">账本待结算应付账户与保证金（OWNER / FINANCE）</CardTitle>
          </div>
          <Badge variant="neutral">CNY · 实时账本</Badge>
        </div>
        <CardDescription>
          仅 OWNER 与 FINANCE 角色可见；提现申请将锁定账本冻结 Hold，撤回或驳回后即时释放。
        </CardDescription>
      </CardHeader>
      <CardContent class="grid gap-4 sm:grid-cols-4">
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <p class="text-xs text-muted-foreground">可用可提现余额</p>
          <p class="mt-1.5 text-2xl font-semibold text-foreground" data-testid="overview-available-balance">
            <MoneyText :cents="balance?.availableBalanceCents ?? 0" tone="positive" />
          </p>
        </div>
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <p class="text-xs text-muted-foreground">提现冻结中（Hold）</p>
          <p class="mt-1.5 text-2xl font-semibold text-foreground" data-testid="overview-frozen-balance">
            <MoneyText :cents="balance?.frozenBalanceCents ?? 0" tone="muted" />
          </p>
        </div>
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <p class="text-xs text-muted-foreground">账本总余额</p>
          <p class="mt-1.5 text-2xl font-semibold text-foreground" data-testid="overview-total-balance">
            <MoneyText :cents="balance?.totalBalanceCents ?? 0" />
          </p>
        </div>
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <p class="text-xs text-muted-foreground">店铺保证金（MERCHANT_DEPOSIT）</p>
          <p class="mt-1.5 text-2xl font-semibold text-foreground" data-testid="overview-deposit-balance">
            <MoneyText :cents="depositBalance?.totalBalanceCents ?? 0" />
          </p>
        </div>
      </CardContent>
    </Card>

    <!-- Role-scoped Quick Cards -->
    <div class="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
      <RouterLink
        v-if="auth.role === 'OWNER'"
        to="/operators"
        class="group rounded-xl border border-border bg-card p-5 transition-colors hover:border-primary/40 hover:bg-accent/30"
      >
        <div class="flex items-center justify-between">
          <Users class="size-5 text-primary" />
          <ArrowRight class="size-4 text-muted-foreground transition-transform group-hover:translate-x-0.5" />
        </div>
        <h2 class="mt-3 text-base font-semibold text-foreground">操作员与安全管理</h2>
        <p class="mt-1 text-xs text-muted-foreground">
          创建 OPERATOR / FINANCE 子账号，冻结违规账号并立即递增 op:min_ver 踢出在线会话。
        </p>
      </RouterLink>

      <RouterLink
        v-if="auth.hasOperationsAccess"
        to="/products"
        data-testid="quick-card-products"
        class="group rounded-xl border border-border bg-card p-5 transition-colors hover:border-primary/40 hover:bg-accent/30"
      >
        <div class="flex items-center justify-between">
          <Package class="size-5 text-primary" />
          <ArrowRight class="size-4 text-muted-foreground transition-transform group-hover:translate-x-0.5" />
        </div>
        <h2 class="mt-3 text-base font-semibold text-foreground">商品与库存管理</h2>
        <p class="mt-1 text-xs text-muted-foreground">
          创建本店 SPU/SKU、维护初始库存与保障标签、管理店铺两级分类并提审商品。
        </p>
      </RouterLink>

      <RouterLink
        v-if="auth.hasOperationsAccess"
        to="/orders"
        data-testid="quick-card-orders"
        class="group rounded-xl border border-border bg-card p-5 transition-colors hover:border-primary/40 hover:bg-accent/30"
      >
        <div class="flex items-center justify-between">
          <ShoppingBag class="size-5 text-primary" />
          <ArrowRight class="size-4 text-muted-foreground transition-transform group-hover:translate-x-0.5" />
        </div>
        <h2 class="mt-3 text-base font-semibold text-foreground">订单与多包裹发货</h2>
        <p class="mt-1 text-xs text-muted-foreground">
          查看本店已支付子订单明细，支持多包裹拆单发货、流式导出订单 CSV 与物流追踪。
        </p>
      </RouterLink>

      <RouterLink
        v-if="auth.hasOperationsAccess"
        to="/after-sales"
        data-testid="quick-card-after-sales"
        class="group rounded-xl border border-border bg-card p-5 transition-colors hover:border-primary/40 hover:bg-accent/30"
      >
        <div class="flex items-center justify-between">
          <ShieldCheck class="size-5 text-primary" />
          <ArrowRight class="size-4 text-muted-foreground transition-transform group-hover:translate-x-0.5" />
        </div>
        <h2 class="mt-3 text-base font-semibold text-foreground">售后初审台</h2>
        <p class="mt-1 text-xs text-muted-foreground">
          处理买家退货/退款初审，支持同意退款或驳回说明（超时未处理将自动升级平台仲裁）。
        </p>
      </RouterLink>

      <RouterLink
        v-if="auth.hasFinanceAccess"
        to="/settlements"
        data-testid="quick-card-settlements"
        class="group rounded-xl border border-border bg-card p-5 transition-colors hover:border-primary/40 hover:bg-accent/30"
      >
        <div class="flex items-center justify-between">
          <ReceiptText class="size-5 text-primary" />
          <ArrowRight class="size-4 text-muted-foreground transition-transform group-hover:translate-x-0.5" />
        </div>
        <h2 class="mt-3 text-base font-semibold text-foreground">结算对账单</h2>
        <p class="mt-1 text-xs text-muted-foreground">
          核对周期订单毛基数、平台抽佣与售后扣回明细，确认结算单并支持流式导出 CSV。
        </p>
      </RouterLink>

      <RouterLink
        v-if="auth.hasFinanceAccess"
        to="/withdrawals"
        data-testid="quick-card-withdrawals"
        class="group rounded-xl border border-border bg-card p-5 transition-colors hover:border-primary/40 hover:bg-accent/30"
      >
        <div class="flex items-center justify-between">
          <Wallet class="size-5 text-primary" />
          <ArrowRight class="size-4 text-muted-foreground transition-transform group-hover:translate-x-0.5" />
        </div>
        <h2 class="mt-3 text-base font-semibold text-foreground">提现与打款追踪</h2>
        <p class="mt-1 text-xs text-muted-foreground">
          按账本可用余额或已确认结算单发起提现，支持撤回待审申请与追踪两阶段打款结果。
        </p>
      </RouterLink>
    </div>
  </div>
</template>
