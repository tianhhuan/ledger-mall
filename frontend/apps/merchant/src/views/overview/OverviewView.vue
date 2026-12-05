<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  ArrowRight,
  Landmark,
  Package,
  ReceiptText,
  RefreshCw,
  ShieldCheck,
  ShoppingBag,
  Store,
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
  MoneyText,
  StatusBadge,
  toast,
} from '@ledgermall/ui'
import { useMerchantAuthStore } from '@/stores/auth'

const auth = useMerchantAuthStore()
const refreshing = ref(false)

const merchant = computed(() => auth.merchant)
const operator = computed(() => auth.operator)
const balance = computed(() => merchant.value?.settlementBalance)

const commissionText = computed(() => {
  const bps = merchant.value?.defaultCommissionBps
  if (bps === null || bps === undefined) return '—'
  return `${(bps / 100).toFixed(2)}%（${bps} bps）`
})

async function handleRefresh() {
  if (refreshing.value) return
  refreshing.value = true
  try {
    await auth.refreshMe()
    toast.success('商户档案与状态已刷新')
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '刷新商户信息失败')
  } finally {
    refreshing.value = false
  }
}
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">商户工作台总览</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          实时查看当前商户主体状态、操作员角色边界与快捷工作入口。
        </p>
      </div>

      <Button
        type="button"
        variant="outline"
        size="sm"
        :disabled="refreshing"
        data-testid="overview-refresh-btn"
        @click="handleRefresh"
      >
        <RefreshCw :class="{ 'animate-spin': refreshing }" />
        刷新概览
      </Button>
    </div>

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
            <CardTitle class="text-base">账本待结算应付账户（MERCHANT_SETTLEMENT_PAYABLE）</CardTitle>
          </div>
          <Badge variant="neutral">CNY · 实时账本</Badge>
        </div>
        <CardDescription>
          仅 OWNER 与 FINANCE 角色可见；提现申请将锁定账本冻结 Hold，撤回或驳回后即时释放。
        </CardDescription>
      </CardHeader>
      <CardContent class="grid gap-4 sm:grid-cols-3">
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
          创建本店 SPU/SKU、维护初始库存并提审商品，实时跟踪平台审核与上下架状态。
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
          查看本店已支付子订单明细，支持多包裹拆单发货并回传物流承运商与运单号。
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
          核对周期订单毛基数、平台抽佣与售后扣回明细，确认结算单后即可绑定发起提现。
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
