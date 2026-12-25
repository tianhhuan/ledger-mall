<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue'
import { Clock3, RefreshCw, RotateCcw, Ticket, TrendingUp, Users, UsersRound } from '@lucide/vue'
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
  Select,
  Skeleton,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type { AnalyticsReportView } from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const api = getAdminApi()
const canWrite = computed(() => auth.hasPermission('mall:analytics:write'))

const rangeDays = ref<'7' | '30' | '90'>('30')
const merchantFilter = ref('')
const loading = ref(false)
const recomputing = ref(false)
const errorMessage = ref('')
const report = shallowRef<AnalyticsReportView | null>(null)

const rangeOptions = [
  { label: '近 7 天', value: '7' },
  { label: '近 30 天', value: '30' },
  { label: '近 90 天', value: '90' },
]

function resolveWindow(days: number): { from: string; to: string } {
  const to = new Date()
  const from = new Date(to.getTime() - days * 24 * 60 * 60 * 1000)
  return { from: from.toISOString(), to: to.toISOString() }
}

function formatRate(bps: number): string {
  return `${(bps / 100).toFixed(2)}%`
}

async function loadReport() {
  loading.value = true
  errorMessage.value = ''
  try {
    const window = resolveWindow(Number(rangeDays.value))
    const merchantId = merchantFilter.value.trim() || undefined
    report.value = await api.getAnalyticsReport({ ...window, merchantId })
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载经营分析日报失败'
  } finally {
    loading.value = false
  }
}

async function handleRecompute() {
  if (recomputing.value) return
  recomputing.value = true
  try {
    const window = resolveWindow(Number(rangeDays.value))
    const merchantId = merchantFilter.value.trim() || undefined
    const res = await api.recomputeAnalytics({ ...window, merchantId })
    toast.success(`历史重算完成，共更新 ${res.recomputedRows} 条日聚合`)
    await loadReport()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '历史重算失败')
  } finally {
    recomputing.value = false
  }
}

function handleRangeChange(val: string | number) {
  rangeDays.value = String(val) as '7' | '30' | '90'
  void loadReport()
}

onMounted(() => {
  void loadReport()
})
</script>

<template>
  <div class="space-y-5" data-testid="admin-analytics-report-view">
    <div class="flex flex-wrap items-start justify-between gap-3">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">经营分析日报</h1>
        <p class="mt-1 text-xs text-muted-foreground">
          按租户/商户/UTC 业务日聚合支付、退款、净成交、会员复购、发券核销、拼团成团率与真实埋点漏斗；历史重算幂等替换不重复累计。
        </p>
      </div>
      <div class="flex flex-wrap items-center gap-2">
        <div class="w-32">
          <Select
            :model-value="rangeDays"
            :options="rangeOptions"
            data-testid="admin-analytics-range"
            @update:model-value="handleRangeChange"
          />
        </div>
        <div class="w-40">
          <Input v-model="merchantFilter" placeholder="商户ID（可选）" data-testid="admin-analytics-merchant-filter" />
        </div>
        <Button type="button" variant="outline" size="sm" :disabled="loading" data-testid="admin-analytics-refresh-btn" @click="loadReport">
          <RefreshCw :class="{ 'animate-spin': loading }" /> 刷新
        </Button>
        <Button
          v-if="canWrite"
          type="button"
          variant="outline"
          size="sm"
          :disabled="loading || recomputing"
          data-testid="admin-analytics-recompute-btn"
          @click="handleRecompute"
        >
          <RotateCcw :class="{ 'animate-spin': recomputing }" /> 重算历史
        </Button>
      </div>
    </div>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="loadReport" />

    <div v-else-if="loading && !report" class="grid gap-4 sm:grid-cols-2 lg:grid-cols-5">
      <Skeleton v-for="i in 5" :key="i" class="h-24 rounded-xl" />
    </div>

    <template v-else-if="report">
      <div class="flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
        <Badge variant="neutral" data-testid="admin-analytics-scope">
          {{ report.merchantId ? `商户 #${report.merchantId}` : '全平台（merchant_id=0 汇总行）' }}
        </Badge>
        <span class="inline-flex items-center gap-1" data-testid="admin-analytics-updated-at">
          <Clock3 class="size-3.5" /> 数据更新时间（UTC）：<UtcDateTime :value="report.dataUpdatedAt" />
        </span>
        <span>窗口：{{ report.from }} ~ {{ report.to }}（UTC）</span>
      </div>

      <div class="grid gap-4 sm:grid-cols-2 lg:grid-cols-5">
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <div class="flex items-center justify-between text-xs text-muted-foreground">
            <span>支付 GMV（整数分）</span><TrendingUp class="size-4 text-primary" />
          </div>
          <p class="mt-2 text-2xl font-semibold"><MoneyText :cents="report.paidGmvCents" /></p>
          <p class="mt-1 text-[11px] text-muted-foreground" data-testid="admin-analytics-paid-gmv">
            paidGmvCents={{ report.paidGmvCents }}
          </p>
        </div>
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <div class="flex items-center justify-between text-xs text-muted-foreground">
            <span>退款总额</span><RotateCcw class="size-4 text-warning" />
          </div>
          <p class="mt-2 text-2xl font-semibold"><MoneyText :cents="report.refundTotalCents" tone="negative" /></p>
          <p class="mt-1 text-[11px] text-muted-foreground" data-testid="admin-analytics-refund-total">
            refundCount={{ report.refundCount }} · refundTotalCents={{ report.refundTotalCents }}
          </p>
        </div>
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <div class="flex items-center justify-between text-xs text-muted-foreground">
            <span>净成交额</span><Badge variant="outline">净额</Badge>
          </div>
          <p class="mt-2 text-2xl font-semibold"><MoneyText :cents="report.netTurnoverCents" tone="positive" /></p>
          <p class="mt-1 text-[11px] text-muted-foreground" data-testid="admin-analytics-net-turnover">
            netTurnoverCents={{ report.netTurnoverCents }}
          </p>
        </div>
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <div class="flex items-center justify-between text-xs text-muted-foreground">
            <span>有效已支付子单</span><Badge variant="outline">orders</Badge>
          </div>
          <p class="mt-2 text-2xl font-semibold tabular-nums" data-testid="admin-analytics-order-count">{{ report.paidOrderCount }}</p>
          <p class="mt-1 text-[11px] text-muted-foreground">商品实付分摊 {{ report.itemPayableCents }} 分</p>
        </div>
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <div class="flex items-center justify-between text-xs text-muted-foreground">
            <span>会员复购率</span><UsersRound class="size-4 text-primary" />
          </div>
          <p class="mt-2 text-2xl font-semibold tabular-nums" data-testid="admin-analytics-repeat-rate">{{ formatRate(report.repeatPurchaseRateBps) }}</p>
          <p class="mt-1 text-[11px] text-muted-foreground">
            付费会员 {{ report.paidMemberCount }} / 复购会员 {{ report.repeatMemberCount }}
          </p>
        </div>
      </div>

      <div class="grid gap-4 lg:grid-cols-3">
        <Card data-testid="admin-analytics-member-card">
          <CardHeader class="pb-2">
            <CardTitle class="flex items-center gap-2 text-sm"><Users class="size-4" /> 会员与复购口径</CardTitle>
            <CardDescription class="text-xs">窗口内有效已支付子单 ≥2 的会员计为复购会员</CardDescription>
          </CardHeader>
          <CardContent class="space-y-1 text-xs text-muted-foreground">
            <div>付费会员数：<span class="font-semibold text-foreground">{{ report.paidMemberCount }}</span></div>
            <div>复购会员数：<span class="font-semibold text-foreground">{{ report.repeatMemberCount }}</span></div>
            <div>复购率：<span class="font-semibold text-foreground">{{ formatRate(report.repeatPurchaseRateBps) }}</span></div>
          </CardContent>
        </Card>
        <Card data-testid="admin-analytics-coupon-card">
          <CardHeader class="pb-2">
            <CardTitle class="flex items-center gap-2 text-sm"><Ticket class="size-4" /> 发券与核销</CardTitle>
            <CardDescription class="text-xs">发券按 created_at 业务日，核销按 USED/used_at 业务日</CardDescription>
          </CardHeader>
          <CardContent class="space-y-1 text-xs text-muted-foreground">
            <div>发券数：<span class="font-semibold text-foreground">{{ report.couponIssuedCount }}</span></div>
            <div>核销数：<span class="font-semibold text-foreground">{{ report.couponUsedCount }}</span></div>
            <div>核销率：<span class="font-semibold text-foreground">{{ formatRate(report.couponRedemptionRateBps) }}</span></div>
          </CardContent>
        </Card>
        <Card data-testid="admin-analytics-group-buy-card">
          <CardHeader class="pb-2">
            <CardTitle class="flex items-center gap-2 text-sm"><Badge variant="danger">团</Badge> 拼团成团率</CardTitle>
            <CardDescription class="text-xs">成团率 = SUCCESS / (SUCCESS + FAILED)（按终结业务日）</CardDescription>
          </CardHeader>
          <CardContent class="space-y-1 text-xs text-muted-foreground">
            <div>开团数：<span class="font-semibold text-foreground">{{ report.groupCreatedCount }}</span> · 成功 {{ report.groupSucceededCount }} · 失败 {{ report.groupFailedCount }}</div>
            <div>成团率：<span class="font-semibold text-foreground">{{ formatRate(report.groupSuccessRateBps) }}</span></div>
            <div data-testid="admin-analytics-group-rate">{{ report.groupSuccessRateBps }} bps</div>
          </CardContent>
        </Card>
      </div>

      <Card data-testid="admin-analytics-funnel-card">
        <CardHeader class="pb-2">
          <CardTitle class="text-sm">浏览与支付漏斗（真实埋点事件，去重 visitor）</CardTitle>
          <CardDescription class="text-xs">
            浏览/加购/结算来自客户端埋点事件，已支付来自支付成功事件；不以订单数替代浏览埋点，重复 eventId 幂等去重。
          </CardDescription>
        </CardHeader>
        <CardContent class="grid gap-3 sm:grid-cols-4">
          <div class="rounded-xl border border-border p-3">
            <div class="text-xs text-muted-foreground">商品浏览访客</div>
            <div class="mt-1 text-xl font-semibold" data-testid="admin-funnel-product-view">{{ report.funnel.productViewVisitors }}</div>
          </div>
          <div class="rounded-xl border border-border p-3">
            <div class="text-xs text-muted-foreground">加购访客</div>
            <div class="mt-1 text-xl font-semibold" data-testid="admin-funnel-add-to-cart">{{ report.funnel.addToCartVisitors }}</div>
            <div class="text-[11px] text-muted-foreground">浏览→加购 {{ formatRate(report.funnel.viewToCartRateBps) }}</div>
          </div>
          <div class="rounded-xl border border-border p-3">
            <div class="text-xs text-muted-foreground">结算访客</div>
            <div class="mt-1 text-xl font-semibold" data-testid="admin-funnel-checkout">{{ report.funnel.checkoutVisitors }}</div>
            <div class="text-[11px] text-muted-foreground">加购→结算 {{ formatRate(report.funnel.cartToCheckoutRateBps) }}</div>
          </div>
          <div class="rounded-xl border border-border p-3">
            <div class="text-xs text-muted-foreground">支付访客</div>
            <div class="mt-1 text-xl font-semibold" data-testid="admin-funnel-paid">{{ report.funnel.paidVisitors }}</div>
            <div class="text-[11px] text-muted-foreground">结算→支付 {{ formatRate(report.funnel.checkoutToPaidRateBps) }} · 浏览→支付 {{ formatRate(report.funnel.viewToPaidRateBps) }}</div>
          </div>
        </CardContent>
      </Card>

      <Card data-testid="admin-analytics-daily-card">
        <CardHeader class="pb-2">
          <CardTitle class="text-sm">按业务日趋势（UTC）</CardTitle>
          <CardDescription class="text-xs">跨日退款按 refunded_at 计入退款日；重算按区间幂等替换日聚合行。</CardDescription>
        </CardHeader>
        <CardContent>
          <EmptyState v-if="report.daily.length === 0" title="暂无日聚合数据" description="支付、退款、发券、拼团或埋点事件发生后将生成日报。" />
          <div v-else class="overflow-x-auto">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>日期</TableHead>
                  <TableHead class="text-right">支付 GMV</TableHead>
                  <TableHead class="text-right">退款</TableHead>
                  <TableHead class="text-right">净成交</TableHead>
                  <TableHead class="text-right">订单</TableHead>
                  <TableHead class="text-right">付费/复购会员</TableHead>
                  <TableHead class="text-right">发券/核销</TableHead>
                  <TableHead class="text-right">开团/成/败</TableHead>
                  <TableHead class="text-right">浏览/加购/结算/支付</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                <TableRow v-for="p in report.daily" :key="p.date" :data-testid="`admin-analytics-day-${p.date}`">
                  <TableCell class="font-mono text-xs">{{ p.date }}</TableCell>
                  <TableCell class="text-right"><MoneyText :cents="p.paidGmvCents" /></TableCell>
                  <TableCell class="text-right"><MoneyText :cents="p.refundTotalCents" tone="negative" /></TableCell>
                  <TableCell class="text-right"><MoneyText :cents="p.netTurnoverCents" /></TableCell>
                  <TableCell class="text-right tabular-nums">{{ p.paidOrderCount }}</TableCell>
                  <TableCell class="text-right tabular-nums">{{ p.paidMemberCount }} / {{ p.repeatMemberCount }}</TableCell>
                  <TableCell class="text-right tabular-nums">{{ p.couponIssuedCount }} / {{ p.couponUsedCount }}</TableCell>
                  <TableCell class="text-right tabular-nums">{{ p.groupCreatedCount }} / {{ p.groupSucceededCount }} / {{ p.groupFailedCount }}</TableCell>
                  <TableCell class="text-right tabular-nums">{{ p.productViewVisitors }} / {{ p.addToCartVisitors }} / {{ p.checkoutVisitors }} / {{ p.paidVisitors }}</TableCell>
                </TableRow>
              </TableBody>
            </Table>
          </div>
        </CardContent>
      </Card>

      <div class="grid gap-4 lg:grid-cols-2">
        <Card data-testid="admin-product-ranking">
          <CardHeader class="pb-2"><CardTitle class="text-sm">商品销售额排行</CardTitle></CardHeader>
          <CardContent>
            <EmptyState v-if="report.productRanking.length === 0" title="暂无商品排行" description="有效支付订单生成后可见。" />
            <Table v-else>
              <TableHeader><TableRow><TableHead>SPU</TableHead><TableHead class="text-right">销量/退</TableHead><TableHead class="text-right">实付</TableHead><TableHead class="text-right">净额</TableHead></TableRow></TableHeader>
              <TableBody>
                <TableRow v-for="item in report.productRanking" :key="item.spuId">
                  <TableCell class="text-xs">{{ item.spuTitle }}</TableCell>
                  <TableCell class="text-right text-xs">{{ item.soldQty }} / {{ item.refundedQty }}</TableCell>
                  <TableCell class="text-right"><MoneyText :cents="item.payableAmountCents" /></TableCell>
                  <TableCell class="text-right"><MoneyText :cents="item.netSalesCents" /></TableCell>
                </TableRow>
              </TableBody>
            </Table>
          </CardContent>
        </Card>

        <Card data-testid="admin-member-ranking">
          <CardHeader class="pb-2"><CardTitle class="text-sm">会员消费排行</CardTitle></CardHeader>
          <CardContent>
            <EmptyState v-if="report.memberRanking.length === 0" title="暂无会员排行" description="会员有效支付后可见。" />
            <Table v-else>
              <TableHeader><TableRow><TableHead>会员</TableHead><TableHead class="text-right">订单</TableHead><TableHead class="text-right">实付</TableHead><TableHead class="text-right">退款/净消费</TableHead><TableHead>复购</TableHead></TableRow></TableHeader>
              <TableBody>
                <TableRow v-for="item in report.memberRanking" :key="item.memberId">
                  <TableCell class="text-xs">{{ item.nickname }} #{{ item.memberId }}</TableCell>
                  <TableCell class="text-right text-xs">{{ item.paidOrderCount }}</TableCell>
                  <TableCell class="text-right"><MoneyText :cents="item.paidGmvCents" /></TableCell>
                  <TableCell class="text-right text-xs"><MoneyText :cents="item.refundTotalCents" /> / <MoneyText :cents="item.netSpendCents" /></TableCell>
                  <TableCell><Badge :variant="item.repeatPurchaser ? 'success' : 'neutral'">{{ item.repeatPurchaser ? '复购' : '首购' }}</Badge></TableCell>
                </TableRow>
              </TableBody>
            </Table>
          </CardContent>
        </Card>

        <Card data-testid="admin-coupon-ranking">
          <CardHeader class="pb-2"><CardTitle class="text-sm">发券核销排行</CardTitle></CardHeader>
          <CardContent>
            <EmptyState v-if="report.couponRanking.length === 0" title="暂无优惠券数据" description="发券后可见核销情况。" />
            <Table v-else>
              <TableHeader><TableRow><TableHead>券模板</TableHead><TableHead class="text-right">发券</TableHead><TableHead class="text-right">核销</TableHead><TableHead class="text-right">核销率</TableHead></TableRow></TableHeader>
              <TableBody>
                <TableRow v-for="item in report.couponRanking" :key="item.templateId">
                  <TableCell class="text-xs">{{ item.templateName }}</TableCell>
                  <TableCell class="text-right text-xs">{{ item.issuedCount }}</TableCell>
                  <TableCell class="text-right text-xs">{{ item.usedCount }}</TableCell>
                  <TableCell class="text-right text-xs">{{ formatRate(item.redemptionRateBps) }}</TableCell>
                </TableRow>
              </TableBody>
            </Table>
          </CardContent>
        </Card>

        <Card data-testid="admin-groupbuy-ranking">
          <CardHeader class="pb-2"><CardTitle class="text-sm">拼团活动成团排行</CardTitle></CardHeader>
          <CardContent>
            <EmptyState v-if="report.groupBuyRanking.length === 0" title="暂无拼团活动数据" description="开团后可见成团率。" />
            <Table v-else>
              <TableHeader><TableRow><TableHead>活动</TableHead><TableHead class="text-right">开团</TableHead><TableHead class="text-right">成/败</TableHead><TableHead class="text-right">成团率</TableHead></TableRow></TableHeader>
              <TableBody>
                <TableRow v-for="item in report.groupBuyRanking" :key="item.activityId">
                  <TableCell class="text-xs">{{ item.activityTitle }}</TableCell>
                  <TableCell class="text-right text-xs">{{ item.createdGroups }}</TableCell>
                  <TableCell class="text-right text-xs">{{ item.succeededGroups }} / {{ item.failedGroups }}</TableCell>
                  <TableCell class="text-right text-xs">{{ formatRate(item.successRateBps) }}</TableCell>
                </TableRow>
              </TableBody>
            </Table>
          </CardContent>
        </Card>
      </div>
    </template>
  </div>
</template>
