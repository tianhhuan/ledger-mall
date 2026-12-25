<script setup lang="ts">
import { onMounted, ref, shallowRef } from 'vue'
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
} from '@ledgermall/ui'
import type { AnalyticsReportView } from '@/api/merchantClient'
import { getMerchantApi, useMerchantAuthStore } from '@/stores/auth'

const auth = useMerchantAuthStore()
const api = getMerchantApi()
const rangeDays = ref<'7' | '30' | '90'>('30')
const loading = ref(false)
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
  if (!auth.isAuthenticated) return
  loading.value = true
  errorMessage.value = ''
  try {
    const window = resolveWindow(Number(rangeDays.value))
    report.value = await api.getAnalyticsReport(window)
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载本店经营分析日报失败'
  } finally {
    loading.value = false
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
  <div class="space-y-5" data-testid="merchant-analytics-report-view">
    <div class="flex flex-wrap items-start justify-between gap-3">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">本店经营分析日报</h1>
        <p class="mt-1 text-xs text-muted-foreground">
          仅统计当前商户的支付、退款、净成交、会员复购、发券核销、拼团成团率与浏览漏斗；按 UTC 业务日聚合。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <div class="w-32">
          <Select :model-value="rangeDays" :options="rangeOptions" data-testid="merchant-analytics-range" @update:model-value="handleRangeChange" />
        </div>
        <Button type="button" variant="outline" size="sm" :disabled="loading" data-testid="merchant-analytics-refresh-btn" @click="loadReport">
          <RefreshCw :class="{ 'animate-spin': loading }" /> 刷新
        </Button>
      </div>
    </div>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="loadReport" />
    <div v-else-if="loading && !report" class="grid gap-4 sm:grid-cols-2 lg:grid-cols-5">
      <Skeleton v-for="i in 5" :key="i" class="h-24 rounded-xl" />
    </div>

    <template v-else-if="report">
      <div class="flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
        <Badge variant="neutral" data-testid="merchant-analytics-scope">本店 #{{ report.merchantId }}</Badge>
        <span class="inline-flex items-center gap-1" data-testid="merchant-analytics-updated-at">
          <Clock3 class="size-3.5" /> 数据更新时间（UTC）：<UtcDateTime :value="report.dataUpdatedAt" />
        </span>
        <span>窗口：{{ report.from }} ~ {{ report.to }}（UTC）</span>
      </div>

      <div class="grid gap-4 sm:grid-cols-2 lg:grid-cols-5">
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <div class="flex items-center justify-between text-xs text-muted-foreground"><span>支付 GMV</span><TrendingUp class="size-4 text-primary" /></div>
          <p class="mt-2 text-2xl font-semibold"><MoneyText :cents="report.paidGmvCents" /></p>
          <p class="mt-1 text-[11px] text-muted-foreground" data-testid="merchant-analytics-paid-gmv">paidGmvCents={{ report.paidGmvCents }}</p>
        </div>
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <div class="flex items-center justify-between text-xs text-muted-foreground"><span>退款总额</span><RotateCcw class="size-4 text-warning" /></div>
          <p class="mt-2 text-2xl font-semibold"><MoneyText :cents="report.refundTotalCents" tone="negative" /></p>
          <p class="mt-1 text-[11px] text-muted-foreground" data-testid="merchant-analytics-refund-total">refundCount={{ report.refundCount }} · refundTotalCents={{ report.refundTotalCents }}</p>
        </div>
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <div class="flex items-center justify-between text-xs text-muted-foreground"><span>净成交额</span><Badge variant="outline">净额</Badge></div>
          <p class="mt-2 text-2xl font-semibold"><MoneyText :cents="report.netTurnoverCents" tone="positive" /></p>
          <p class="mt-1 text-[11px] text-muted-foreground" data-testid="merchant-analytics-net-turnover">netTurnoverCents={{ report.netTurnoverCents }}</p>
        </div>
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <div class="flex items-center justify-between text-xs text-muted-foreground"><span>有效已支付子单</span><Badge variant="outline">orders</Badge></div>
          <p class="mt-2 text-2xl font-semibold tabular-nums" data-testid="merchant-analytics-order-count">{{ report.paidOrderCount }}</p>
          <p class="mt-1 text-[11px] text-muted-foreground">商品实付分摊 {{ report.itemPayableCents }} 分</p>
        </div>
        <div class="rounded-xl border border-border bg-muted/30 p-4">
          <div class="flex items-center justify-between text-xs text-muted-foreground"><span>会员复购率</span><UsersRound class="size-4 text-primary" /></div>
          <p class="mt-2 text-2xl font-semibold tabular-nums" data-testid="merchant-analytics-repeat-rate">{{ formatRate(report.repeatPurchaseRateBps) }}</p>
          <p class="mt-1 text-[11px] text-muted-foreground">付费会员 {{ report.paidMemberCount }} / 复购会员 {{ report.repeatMemberCount }}</p>
        </div>
      </div>

      <div class="grid gap-4 lg:grid-cols-3">
        <Card data-testid="merchant-analytics-member-card">
          <CardHeader class="pb-2"><CardTitle class="flex items-center gap-2 text-sm"><Users class="size-4" /> 会员与复购口径</CardTitle><CardDescription class="text-xs">本店有效已支付子单 ≥2 的会员计为复购会员</CardDescription></CardHeader>
          <CardContent class="space-y-1 text-xs text-muted-foreground">
            <div>付费会员数：<span class="font-semibold text-foreground">{{ report.paidMemberCount }}</span></div>
            <div>复购会员数：<span class="font-semibold text-foreground">{{ report.repeatMemberCount }}</span></div>
            <div>复购率：<span class="font-semibold text-foreground">{{ formatRate(report.repeatPurchaseRateBps) }}</span></div>
          </CardContent>
        </Card>
        <Card data-testid="merchant-analytics-coupon-card">
          <CardHeader class="pb-2"><CardTitle class="flex items-center gap-2 text-sm"><Ticket class="size-4" /> 发券与核销</CardTitle><CardDescription class="text-xs">仅统计本店优惠券模板发出的券</CardDescription></CardHeader>
          <CardContent class="space-y-1 text-xs text-muted-foreground">
            <div>发券数：<span class="font-semibold text-foreground">{{ report.couponIssuedCount }}</span></div>
            <div>核销数：<span class="font-semibold text-foreground">{{ report.couponUsedCount }}</span></div>
            <div>核销率：<span class="font-semibold text-foreground">{{ formatRate(report.couponRedemptionRateBps) }}</span></div>
          </CardContent>
        </Card>
        <Card data-testid="merchant-analytics-group-buy-card">
          <CardHeader class="pb-2"><CardTitle class="flex items-center gap-2 text-sm"><Badge variant="danger">团</Badge> 本店拼团成团率</CardTitle><CardDescription class="text-xs">成团率 = SUCCESS / (SUCCESS + FAILED)</CardDescription></CardHeader>
          <CardContent class="space-y-1 text-xs text-muted-foreground">
            <div>开团数：<span class="font-semibold text-foreground">{{ report.groupCreatedCount }}</span> · 成功 {{ report.groupSucceededCount }} · 失败 {{ report.groupFailedCount }}</div>
            <div>成团率：<span class="font-semibold text-foreground">{{ formatRate(report.groupSuccessRateBps) }}</span></div>
            <div data-testid="merchant-analytics-group-rate">{{ report.groupSuccessRateBps }} bps</div>
          </CardContent>
        </Card>
      </div>

      <Card data-testid="merchant-analytics-funnel-card">
        <CardHeader class="pb-2"><CardTitle class="text-sm">浏览与支付漏斗（真实埋点事件）</CardTitle><CardDescription class="text-xs">浏览/加购/结算来自客户端埋点，支付来自支付成功事件；不以订单数替代埋点。</CardDescription></CardHeader>
        <CardContent class="grid gap-3 sm:grid-cols-4">
          <div class="rounded-xl border border-border p-3"><div class="text-xs text-muted-foreground">商品浏览访客</div><div class="mt-1 text-xl font-semibold" data-testid="merchant-funnel-product-view">{{ report.funnel.productViewVisitors }}</div></div>
          <div class="rounded-xl border border-border p-3"><div class="text-xs text-muted-foreground">加购访客</div><div class="mt-1 text-xl font-semibold" data-testid="merchant-funnel-add-to-cart">{{ report.funnel.addToCartVisitors }}</div><div class="text-[11px] text-muted-foreground">浏览→加购 {{ formatRate(report.funnel.viewToCartRateBps) }}</div></div>
          <div class="rounded-xl border border-border p-3"><div class="text-xs text-muted-foreground">结算访客</div><div class="mt-1 text-xl font-semibold" data-testid="merchant-funnel-checkout">{{ report.funnel.checkoutVisitors }}</div><div class="text-[11px] text-muted-foreground">加购→结算 {{ formatRate(report.funnel.cartToCheckoutRateBps) }}</div></div>
          <div class="rounded-xl border border-border p-3"><div class="text-xs text-muted-foreground">支付访客</div><div class="mt-1 text-xl font-semibold" data-testid="merchant-funnel-paid">{{ report.funnel.paidVisitors }}</div><div class="text-[11px] text-muted-foreground">结算→支付 {{ formatRate(report.funnel.checkoutToPaidRateBps) }} · 浏览→支付 {{ formatRate(report.funnel.viewToPaidRateBps) }}</div></div>
        </CardContent>
      </Card>

      <Card data-testid="merchant-analytics-daily-card">
        <CardHeader class="pb-2"><CardTitle class="text-sm">按业务日趋势（UTC）</CardTitle><CardDescription class="text-xs">跨日退款按 refunded_at 计入退款日。</CardDescription></CardHeader>
        <CardContent>
          <EmptyState v-if="report.daily.length === 0" title="暂无日聚合数据" description="本店支付、退款、发券、拼团或埋点事件发生后将生成日报。" />
          <div v-else class="overflow-x-auto">
            <Table>
              <TableHeader><TableRow><TableHead>日期</TableHead><TableHead class="text-right">支付 GMV</TableHead><TableHead class="text-right">退款</TableHead><TableHead class="text-right">净成交</TableHead><TableHead class="text-right">订单</TableHead><TableHead class="text-right">付费/复购会员</TableHead><TableHead class="text-right">发券/核销</TableHead><TableHead class="text-right">开团/成/败</TableHead><TableHead class="text-right">浏览/加购/结算/支付</TableHead></TableRow></TableHeader>
              <TableBody>
                <TableRow v-for="p in report.daily" :key="p.date" :data-testid="`merchant-analytics-day-${p.date}`">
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
        <Card data-testid="merchant-product-ranking">
          <CardHeader class="pb-2"><CardTitle class="text-sm">本店商品销售额排行</CardTitle></CardHeader>
          <CardContent>
            <EmptyState v-if="report.productRanking.length === 0" title="暂无商品排行" description="本店有效支付订单生成后可见。" />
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
        <Card data-testid="merchant-member-ranking">
          <CardHeader class="pb-2"><CardTitle class="text-sm">本店会员消费排行</CardTitle></CardHeader>
          <CardContent>
            <EmptyState v-if="report.memberRanking.length === 0" title="暂无会员排行" description="本店会员有效支付后可见。" />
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
        <Card data-testid="merchant-coupon-ranking">
          <CardHeader class="pb-2"><CardTitle class="text-sm">本店发券核销排行</CardTitle></CardHeader>
          <CardContent>
            <EmptyState v-if="report.couponRanking.length === 0" title="暂无优惠券数据" description="本店发券后可见核销情况。" />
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
        <Card data-testid="merchant-groupbuy-ranking">
          <CardHeader class="pb-2"><CardTitle class="text-sm">本店拼团活动成团排行</CardTitle></CardHeader>
          <CardContent>
            <EmptyState v-if="report.groupBuyRanking.length === 0" title="暂无拼团活动数据" description="本店开团后可见成团率。" />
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
