<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { useRouter } from 'vue-router'
import {
  ArrowRight,
  Boxes,
  FolderTree,
  RefreshCw,
  RotateCcw,
  Scale,
  ShieldCheck,
  ShoppingBag,
  TrendingUp,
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
  ErrorState,
  MoneyText,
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
} from '@ledgermall/ui'
import type {
  FinancialOverviewView,
  ProductSalesRankItem,
  ReconcileLogView,
  SystemModule,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const router = useRouter()
const auth = useAuthStore()
const api = getAdminApi()

const loading = ref(true)
const errorMessage = ref('')
const liveModules = shallowRef<SystemModule[]>([])
const latestReconcile = shallowRef<ReconcileLogView | null>(null)
const totalReconcileRuns = ref<number | null>(null)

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

const pathBadge = computed(() => {
  if (auth.deploymentPath === 'b2c') {
    return {
      title: 'Path A: B2C 自营',
      subtitle: '已挂载 mall + mall-b2c 模块，包含会员等级与积分中心',
      variant: 'info' as const,
    }
  }
  if (auth.deploymentPath === 'b2b2c') {
    return {
      title: 'Path B: B2B2C 多商户',
      subtitle: '已挂载 mall + mall-b2b2c 模块，包含商户治理、抽佣与结算打款',
      variant: 'default' as const,
    }
  }
  return {
    title: '未识别部署路径',
    subtitle: '请检查 /api/v1/system/modules 返回模块状态',
    variant: 'warning' as const,
  }
})

const enabledCount = computed(() => liveModules.value.filter((m) => m.enabled).length)
const canReadOps = computed(() => auth.hasPermission('mall:ops:read'))
const canReadCategories = computed(() => auth.hasPermission('mall:category:read'))
const canReadAnalytics = computed(() => auth.hasPermission('mall:analytics:read'))

function resolveWindow(days: number): { from: string; to: string } {
  const to = new Date()
  const from = new Date(to.getTime() - days * 24 * 60 * 60 * 1000)
  return { from: from.toISOString(), to: to.toISOString() }
}

async function loadAnalytics() {
  if (!canReadAnalytics.value) {
    overview.value = null
    productSales.value = []
    return
  }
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
    analyticsError.value = error instanceof Error ? error.message : '加载财务经营看板失败'
  } finally {
    analyticsLoading.value = false
  }
}

async function loadOverview() {
  loading.value = true
  errorMessage.value = ''
  try {
    const modules = await api.listSystemModules()
    liveModules.value = modules
    auth.modules = modules

    if (canReadOps.value) {
      const page = await api.listReconcileLogs({ page: 1, pageSize: 1 })
      latestReconcile.value = page.items[0] ?? null
      totalReconcileRuns.value = page.total
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载系统装配状态失败'
  } finally {
    loading.value = false
  }
  await loadAnalytics()
}

function handleRangeChange(val: string | number) {
  rangeDays.value = String(val) as '7' | '30' | '90'
  void loadAnalytics()
}

onMounted(() => {
  void loadOverview()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <div class="flex flex-wrap items-center gap-2.5">
          <h1 class="text-2xl font-semibold tracking-tight text-foreground">系统装配与财务经营总览</h1>
          <Badge :variant="pathBadge.variant" data-testid="overview-mode-badge">
            {{ pathBadge.title }}
          </Badge>
        </div>
        <p class="mt-1 text-sm text-muted-foreground">{{ pathBadge.subtitle }}</p>
      </div>

      <div class="flex items-center gap-2">
        <div v-if="canReadAnalytics" class="w-32">
          <Select
            :model-value="rangeDays"
            :options="rangeOptions"
            data-testid="overview-range-select"
            @update:model-value="handleRangeChange"
          />
        </div>
        <Button type="button" variant="outline" size="sm" :disabled="loading || analyticsLoading" @click="loadOverview">
          <RefreshCw :class="{ 'animate-spin': loading || analyticsLoading }" />
          刷新状态
        </Button>
      </div>
    </div>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="loadOverview" />

    <template v-else>
      <!-- Financial-Grade KPI Strip -->
      <Card v-if="canReadAnalytics" data-testid="admin-financial-overview-card">
        <CardHeader class="pb-3">
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div>
              <CardTitle class="text-base">财务级经营大盘（近 {{ rangeDays }} 天 · UTC 口径）</CardTitle>
              <CardDescription>
                支付 GMV 按 mall_pay_order.paid_at 聚合；退款总额按 mall_after_sale.refunded_at 聚合；订单趋势剔除 PENDING_PAYMENT 与 CLOSED。
              </CardDescription>
            </div>
            <Badge variant="neutral">整数分精确聚合</Badge>
          </div>
        </CardHeader>
        <CardContent class="space-y-5">
          <ErrorState v-if="analyticsError && !analyticsLoading" :message="analyticsError" @retry="loadAnalytics" />

          <div v-else-if="analyticsLoading && !overview" class="grid gap-4 sm:grid-cols-2 lg:grid-cols-5">
            <Skeleton v-for="i in 5" :key="i" class="h-24 rounded-xl" />
          </div>

          <template v-else-if="overview">
            <div class="grid gap-4 sm:grid-cols-2 lg:grid-cols-5">
              <div class="rounded-xl border border-border bg-muted/30 p-4">
                <div class="flex items-center justify-between text-xs text-muted-foreground">
                  <span>支付 GMV（paid_at）</span>
                  <TrendingUp class="size-4 text-primary" />
                </div>
                <p class="mt-2 text-2xl font-semibold text-foreground" data-testid="admin-overview-paid-gmv">
                  <MoneyText :cents="overview.paidGmvCents" />
                </p>
              </div>

              <div class="rounded-xl border border-border bg-muted/30 p-4">
                <div class="flex items-center justify-between text-xs text-muted-foreground">
                  <span>退款总额（refunded_at）</span>
                  <RotateCcw class="size-4 text-warning" />
                </div>
                <p class="mt-2 text-2xl font-semibold text-foreground" data-testid="admin-overview-refund-total">
                  <MoneyText :cents="overview.refundTotalCents" tone="negative" />
                </p>
              </div>

              <div class="rounded-xl border border-border bg-muted/30 p-4">
                <div class="flex items-center justify-between text-xs text-muted-foreground">
                  <span>净成交额（GMV - 退款）</span>
                  <Wallet class="size-4 text-success" />
                </div>
                <p class="mt-2 text-2xl font-semibold text-foreground" data-testid="admin-overview-net-turnover">
                  <MoneyText :cents="overview.netTurnoverCents" tone="positive" />
                </p>
              </div>

              <div class="rounded-xl border border-border bg-muted/30 p-4">
                <div class="flex items-center justify-between text-xs text-muted-foreground">
                  <span>有效付费订单数</span>
                  <ShoppingBag class="size-4 text-info" />
                </div>
                <p class="mt-2 text-2xl font-semibold tabular-nums text-foreground" data-testid="admin-overview-order-count">
                  {{ overview.paidOrderCount }}
                </p>
                <p class="mt-1 text-[11px] text-muted-foreground">剔除未支付与已关闭订单</p>
              </div>

              <div class="rounded-xl border border-border bg-muted/30 p-4">
                <div class="flex items-center justify-between text-xs text-muted-foreground">
                  <span>商品实付分摊总额</span>
                  <Boxes class="size-4 text-primary" />
                </div>
                <p class="mt-2 text-2xl font-semibold text-foreground" data-testid="admin-overview-item-payable">
                  <MoneyText :cents="overview.itemPayableAmountCents" />
                </p>
                <p class="mt-1 text-[11px] text-muted-foreground">汇总 mall_order_item 实付分摊</p>
              </div>
            </div>

            <div class="grid gap-4 lg:grid-cols-2">
              <div class="rounded-xl border border-border p-4">
                <h3 class="text-sm font-semibold text-foreground">按日财务与有效订单趋势</h3>
                <EmptyState
                  v-if="overview.trend.length === 0"
                  title="选定周期暂无已支付或退款流水"
                  description="订单完成支付或退款后将按 UTC 日期自动聚合。"
                />
                <Table v-else class="mt-3">
                  <TableHeader>
                    <TableRow>
                      <TableHead>日期 (UTC)</TableHead>
                      <TableHead class="text-right">有效订单</TableHead>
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
                <h3 class="text-sm font-semibold text-foreground">商品销售额排行（mall_order_item 实付分摊）</h3>
                <EmptyState
                  v-if="productSales.length === 0"
                  title="暂无商品销售记录"
                  description="剔除未支付与已关闭订单后暂无有效商品实付分摊记录。"
                />
                <Table v-else class="mt-3">
                  <TableHeader>
                    <TableRow>
                      <TableHead>SPU</TableHead>
                      <TableHead class="text-right">销量 / 退</TableHead>
                      <TableHead class="text-right">实付分摊额</TableHead>
                      <TableHead class="text-right">净销售额</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    <TableRow v-for="row in productSales" :key="row.spuId">
                      <TableCell class="max-w-44 truncate text-xs font-medium">{{ row.spuTitle }}</TableCell>
                      <TableCell class="text-right text-xs tabular-nums">
                        {{ row.soldQty }} / {{ row.refundedQty }}
                      </TableCell>
                      <TableCell class="text-right"><MoneyText :cents="row.payableAmountCents" /></TableCell>
                      <TableCell class="text-right"><MoneyText :cents="row.netSalesCents" tone="positive" /></TableCell>
                    </TableRow>
                  </TableBody>
                </Table>
              </div>
            </div>
          </template>
        </CardContent>
      </Card>

      <div class="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <Card>
          <CardContent class="p-5">
            <div class="flex items-center justify-between text-xs font-medium text-muted-foreground">
              <span>当前运行模式</span>
              <Boxes class="size-4 text-primary" />
            </div>
            <p class="mt-2 text-lg font-semibold text-foreground">{{ pathBadge.title }}</p>
            <p class="mt-1 text-xs text-muted-foreground">
              启用模块 {{ enabledCount }} / {{ liveModules.length }}
            </p>
          </CardContent>
        </Card>

        <Card>
          <CardContent class="p-5">
            <div class="flex items-center justify-between text-xs font-medium text-muted-foreground">
              <span>当前账号权限数</span>
              <ShieldCheck class="size-4 text-success" />
            </div>
            <p class="mt-2 text-2xl font-semibold tabular-nums text-foreground">
              {{ auth.permissions.length }}
            </p>
            <p class="mt-1 text-xs text-muted-foreground">
              {{ auth.isSuperAdmin ? '超级管理员（全权限放行）' : '按角色权限码控制' }}
            </p>
          </CardContent>
        </Card>

        <Card>
          <CardContent class="p-5">
            <div class="flex items-center justify-between text-xs font-medium text-muted-foreground">
              <span>最近对账巡检</span>
              <Scale class="size-4 text-info" />
            </div>
            <div v-if="loading" class="mt-2 space-y-2">
              <Skeleton class="h-6 w-24" />
              <Skeleton class="h-4 w-36" />
            </div>
            <template v-else-if="latestReconcile">
              <div class="mt-2 flex items-center gap-2">
                <StatusBadge :status="latestReconcile.balanced" />
                <span class="text-xs text-muted-foreground tabular-nums">
                  差异 {{ latestReconcile.discrepancyCount }}
                </span>
              </div>
              <p class="mt-1.5 text-xs text-muted-foreground">
                最近运行：<UtcDateTime :value="latestReconcile.finishedAt" />
              </p>
            </template>
            <template v-else>
              <p class="mt-2 text-sm font-medium text-muted-foreground">暂无巡检记录</p>
              <p class="mt-1 text-xs text-muted-foreground">
                历史总计 {{ totalReconcileRuns ?? 0 }} 次
              </p>
            </template>
          </CardContent>
        </Card>

        <Card>
          <CardContent class="flex h-full flex-col justify-between p-5">
            <p class="text-xs font-medium text-muted-foreground">高频管理入口</p>
            <div class="mt-3 flex flex-col gap-2">
              <Button
                v-if="canReadOps"
                type="button"
                variant="outline"
                size="sm"
                class="justify-between"
                @click="router.push('/ops/reconcile')"
              >
                <span class="flex items-center gap-1.5"><Scale class="size-3.5" />账本对账巡检</span>
                <ArrowRight class="size-3.5" />
              </Button>
              <Button
                v-if="canReadCategories"
                type="button"
                variant="outline"
                size="sm"
                class="justify-between"
                @click="router.push('/catalog/categories')"
              >
                <span class="flex items-center gap-1.5"><FolderTree class="size-3.5" />商品类目视图</span>
                <ArrowRight class="size-3.5" />
              </Button>
            </div>
          </CardContent>
        </Card>
      </div>

      <Card>
        <CardHeader>
          <CardTitle>已挂载系统模块（/api/v1/system/modules）</CardTitle>
          <CardDescription>动态模块发现结果决定侧边栏菜单可见性与路由守卫拦截策略</CardDescription>
        </CardHeader>
        <CardContent>
          <div v-if="loading" class="grid gap-3 md:grid-cols-2 lg:grid-cols-3">
            <Skeleton v-for="i in 3" :key="i" class="h-28 w-full rounded-xl" />
          </div>
          <div v-else class="grid gap-3 md:grid-cols-2 lg:grid-cols-3">
            <div
              v-for="mod in liveModules"
              :key="mod.key"
              class="flex flex-col justify-between rounded-xl border border-border bg-background/60 p-4"
            >
              <div>
                <div class="flex items-center justify-between gap-2">
                  <span class="font-mono text-sm font-semibold text-foreground">{{ mod.key }}</span>
                  <StatusBadge
                    :status="mod.enabled ? 'ENABLED' : 'DISABLED'"
                    :label="mod.enabled ? '已启用' : '未启用'"
                  />
                </div>
                <p class="mt-1 text-sm font-medium text-foreground">{{ mod.name }}</p>
                <p class="mt-1 line-clamp-2 text-xs text-muted-foreground">{{ mod.description }}</p>
              </div>
              <div class="mt-3 flex items-center justify-between border-t border-border/60 pt-2.5 text-[11px] text-muted-foreground">
                <span>v{{ mod.version }}</span>
                <span>{{ mod.builtin ? '内置核心' : '业务模块' }}</span>
              </div>
            </div>
          </div>
        </CardContent>
      </Card>
    </template>
  </div>
</template>
