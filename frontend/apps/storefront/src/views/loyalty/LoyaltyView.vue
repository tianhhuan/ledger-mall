<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { Award, CalendarCheck, CheckCircle2, Coins, Gift, RefreshCw, Sparkles, TrendingUp } from '@lucide/vue'
import { ApiError, createIdempotencyKey } from '@ledgermall/api'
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
  IdempotentButton,
  Input,
  MoneyText,
  Pagination,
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
import {
  createB2cLoyaltyApi,
  type B2cLoyaltyProfileView,
  type B2cPointsChangeType,
  type B2cPointsLedgerView,
  type B2cRedeemCouponResponse,
  type B2cCheckinRecordView,
  type B2cCheckinStatusView,
} from '@/api/b2cLoyaltyApi'

const loyaltyApi = createB2cLoyaltyApi()

const loading = ref(true)
const errorMessage = ref('')
const profile = shallowRef<B2cLoyaltyProfileView | null>(null)
const ledgerItems = shallowRef<B2cPointsLedgerView[]>([])
const ledgerTotal = ref(0)
const page = ref(1)
const pageSize = 10

const redeemForm = reactive({
  templateId: '',
  pointsCost: '10',
  idempotencyKey: createIdempotencyKey('rdm'),
})
const redeemError = ref('')
const redeemReplayNotice = ref('')
const redeeming = ref(false)
const redeemResult = shallowRef<B2cRedeemCouponResponse | null>(null)
const checkinAvailable = ref(false)
const checkinStatus = shallowRef<B2cCheckinStatusView | null>(null)
const checkinHistory = shallowRef<B2cCheckinRecordView[]>([])
const checkingIn = ref(false)
const checkinError = ref('')

const tierBadgeVariant = computed(() => {
  const code = profile.value?.account.tierCode.toUpperCase()
  switch (code) {
    case 'PLATINUM':
      return 'default' as const
    case 'GOLD':
      return 'warning' as const
    case 'SILVER':
      return 'info' as const
    default:
      return 'neutral' as const
  }
})

const rateMultiplierText = computed(() => {
  const bps = profile.value?.currentTier?.pointsRateBps ?? 10000
  return `${(bps / 10000).toFixed(2)}x`
})

const progressPercent = computed(() => {
  const acc = profile.value?.account
  const nextTier = profile.value?.nextTier
  if (!acc) return 0
  if (!nextTier || nextTier.minGrowthValue <= 0) return 100
  const base = profile.value?.currentTier?.minGrowthValue ?? 0
  const span = Math.max(1, nextTier.minGrowthValue - base)
  const pct = Math.round(((acc.growthValue - base) / span) * 100)
  return Math.max(0, Math.min(100, pct))
})

function changeTypeLabel(type: B2cPointsChangeType): {
  label: string
  variant: 'success' | 'danger' | 'info' | 'warning' | 'neutral'
} {
  switch (type) {
    case 'ORDER_EARN':
      return { label: '订单完成奖励', variant: 'success' }
    case 'AFTERSALE_CLAWBACK':
      return { label: '售后退款扣回', variant: 'danger' }
    case 'COUPON_REDEEM':
      return { label: '积分兑换优惠券', variant: 'info' }
    case 'ADMIN_ADJUST':
      return { label: '平台人工调账', variant: 'warning' }
    case 'CHECKIN_REWARD':
      return { label: '每日签到奖励', variant: 'success' }
    default:
      return { label: type, variant: 'neutral' }
  }
}

function regenerateIdempotencyKey() {
  redeemForm.idempotencyKey = createIdempotencyKey('rdm')
  redeemReplayNotice.value = ''
}

async function fetchLoyaltyData() {
  loading.value = true
  errorMessage.value = ''
  try {
    const [meRes, ledgerRes] = await Promise.all([
      loyaltyApi.getMyLoyalty(),
      loyaltyApi.listMyPointsLedger({ page: page.value, pageSize }),
    ])
    profile.value = meRes
    ledgerItems.value = ledgerRes.items
    ledgerTotal.value = ledgerRes.total
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载会员积分信息失败'
  } finally {
    loading.value = false
  }
}

async function fetchCheckinData() {
  checkinError.value = ''
  try {
    const [statusRes, historyRes] = await Promise.all([
      loyaltyApi.getCheckinStatus(),
      loyaltyApi.listCheckinHistory({ page: 1, pageSize: 10 }),
    ])
    checkinStatus.value = statusRes
    checkinHistory.value = historyRes.items
    checkinAvailable.value = true
  } catch {
    checkinAvailable.value = false
    checkinStatus.value = null
    checkinHistory.value = []
  }
}

async function handleCheckin() {
  if (checkingIn.value || !checkinStatus.value || checkinStatus.value.checkedInToday) return
  checkingIn.value = true
  checkinError.value = ''
  try {
    const res = await loyaltyApi.checkin()
    checkinStatus.value = res.status
    profile.value = profile.value ? { ...profile.value, account: res.account } : profile.value
    if (res.idempotentReplay) {
      toast.info('今日已签到，未重复发放积分')
    } else {
      toast.success(`签到成功，获得 ${res.record.totalPoints} 积分`)
    }
    await Promise.all([fetchLoyaltyData(), fetchCheckinData()])
  } catch (error) {
    if (error instanceof ApiError) {
      checkinError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    checkinError.value = error instanceof Error ? error.message : '签到失败'
  } finally {
    checkingIn.value = false
  }
}

function refreshAll() {
  void fetchLoyaltyData()
  void fetchCheckinData()
}

async function handleRedeemCoupon() {
  if (redeeming.value) return
  redeemError.value = ''
  redeemReplayNotice.value = ''

  const templateId = String(redeemForm.templateId ?? '').trim()
  const pointsCost = Number.parseInt(String(redeemForm.pointsCost ?? '').trim(), 10)
  const idempotencyKey = String(redeemForm.idempotencyKey ?? '').trim() || createIdempotencyKey('rdm')

  if (!templateId || !/^[1-9][0-9]*$/.test(templateId)) {
    redeemError.value = '请输入有效的数字自营优惠券模板 ID'
    return
  }
  if (!Number.isSafeInteger(pointsCost) || pointsCost <= 0) {
    redeemError.value = '兑换所需积分必须为正整数'
    return
  }

  redeeming.value = true
  try {
    const res = await loyaltyApi.redeemCoupon({
      idempotencyKey,
      templateId,
      pointsCost,
    })
    redeemResult.value = res
    if (profile.value) {
      profile.value = {
        ...profile.value,
        account: res.account,
      }
    }
    if (res.idempotentReplay) {
      redeemReplayNotice.value = `幂等重放提示：相同幂等键 (${idempotencyKey}) 已兑换成功，本次未重复扣减积分。`
      toast.info('命中幂等重放，未重复扣分')
    } else {
      toast.success(`成功兑换自营优惠券 ${res.coupon?.couponNo ?? ''}`)
    }
    await fetchLoyaltyData()
  } catch (error) {
    if (error instanceof ApiError) {
      if (error.errorCode === 'MALL_B2C_INSUFFICIENT_POINTS') {
        redeemError.value = `积分不足 (${error.errorCode})：${error.message}`
        return
      }
      redeemError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    redeemError.value = error instanceof Error ? error.message : '积分兑券失败'
  } finally {
    redeeming.value = false
  }
}

watch(page, () => {
  void fetchLoyaltyData()
})

onMounted(() => {
  void fetchLoyaltyData()
  void fetchCheckinData()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <div class="inline-flex items-center gap-1.5 rounded-full bg-accent px-2.5 py-0.5 text-[11px] font-medium text-accent-foreground">
          <Sparkles class="size-3" />
          <span>Path A 自营专属权益</span>
        </div>
        <h1 class="mt-1 text-xl font-semibold tracking-tight text-foreground">会员等级与积分中心</h1>
        <p class="mt-0.5 text-xs text-muted-foreground">
          确认收货自动累计成长值与可用积分，支持积分幂等兑换平台自营优惠券。
        </p>
      </div>

      <Button type="button" variant="outline" size="sm" @click="refreshAll">
        <RefreshCw class="size-3.5" />
        刷新账户
      </Button>
    </div>

    <div v-if="loading && !profile" class="space-y-4">
      <Skeleton class="h-44 w-full rounded-2xl" />
      <Skeleton class="h-56 w-full rounded-2xl" />
    </div>

    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchLoyaltyData" />

    <template v-else-if="profile">
      <!-- Tier & Points Summary -->
      <div class="grid gap-4 lg:grid-cols-3">
        <Card class="rounded-2xl border border-border shadow-panel lg:col-span-2">
          <CardHeader class="flex flex-row items-start justify-between gap-4">
            <div class="space-y-1">
              <div class="flex items-center gap-2">
                <Award class="size-5 text-primary" />
                <CardTitle class="text-lg">
                  {{ profile.currentTier?.tierName || profile.account.tierCode }}
                </CardTitle>
                <Badge :variant="tierBadgeVariant" data-testid="loyalty-tier-badge">
                  {{ profile.account.tierCode }}
                </Badge>
              </div>
              <CardDescription>
                当前积分倍率：<strong class="text-foreground tabular-nums">{{ rateMultiplierText }}</strong>
                （{{ profile.currentTier?.pointsRateBps ?? 10000 }} bps）
              </CardDescription>
            </div>
            <div class="text-right">
              <div class="text-xs text-muted-foreground">当前成长值</div>
              <div class="text-2xl font-bold text-foreground tabular-nums" data-testid="loyalty-growth-value">
                {{ profile.account.growthValue }}
              </div>
            </div>
          </CardHeader>
          <CardContent class="space-y-3">
            <div class="h-2.5 w-full overflow-hidden rounded-full bg-muted">
              <div
                class="h-full rounded-full bg-primary transition-all duration-300"
                :style="{ width: `${progressPercent}%` }"
              />
            </div>
            <div class="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground tabular-nums">
              <span v-if="profile.nextTier">
                距离下一级「{{ profile.nextTier.tierName }} ({{ profile.nextTier.tierCode }})」还差
                {{ Math.max(0, profile.nextTier.minGrowthValue - profile.account.growthValue) }} 成长值
              </span>
              <span v-else>已达到最高会员等级</span>
              <span>{{ progressPercent }}%</span>
            </div>
          </CardContent>
        </Card>

        <Card class="rounded-2xl border border-border shadow-panel">
          <CardHeader>
            <CardTitle class="flex items-center gap-2 text-base">
              <Coins class="size-4 text-primary" />
              <span>我的积分账户</span>
            </CardTitle>
          </CardHeader>
          <CardContent class="space-y-3">
            <div>
              <div class="text-xs text-muted-foreground">当前可用积分</div>
              <div class="text-3xl font-bold text-primary tabular-nums" data-testid="loyalty-points-balance">
                {{ profile.account.pointsBalance }}
              </div>
            </div>
            <div class="grid grid-cols-2 gap-2 border-t border-border pt-3 text-xs tabular-nums">
              <div>
                <div class="text-muted-foreground">累计获得</div>
                <div class="font-semibold text-success" data-testid="loyalty-points-earned">
                  +{{ profile.account.lifetimePointsEarned }}
                </div>
              </div>
              <div>
                <div class="text-muted-foreground">累计消耗</div>
                <div class="font-semibold text-foreground" data-testid="loyalty-points-spent">
                  {{ profile.account.lifetimePointsSpent }}
                </div>
              </div>
            </div>
          </CardContent>
        </Card>
      </div>

      <Card v-if="checkinAvailable && checkinStatus" class="rounded-2xl border border-border shadow-panel" data-testid="checkin-card">
        <CardHeader class="flex flex-row items-start justify-between gap-4">
          <div class="space-y-1">
            <CardTitle class="flex items-center gap-2 text-base">
              <CalendarCheck class="size-4 text-primary" />
              <span>每日签到</span>
            </CardTitle>
            <CardDescription v-if="checkinStatus.configured">
              业务日 {{ checkinStatus.todayBusinessDate }}（{{ checkinStatus.timezone }}）· 连续签到
              <strong class="text-foreground" data-testid="checkin-streak">{{ checkinStatus.currentStreakDays }}</strong> 天 ·
              周期第 {{ checkinStatus.nextCycleDay }} 天
            </CardDescription>
            <CardDescription v-else>当前租户尚未配置签到规则</CardDescription>
          </div>
          <Button
            type="button"
            data-testid="checkin-btn"
            :disabled="checkingIn || checkinStatus.checkedInToday"
            @click="handleCheckin"
          >
            <CheckCircle2 class="size-4" />
            {{ !checkinStatus.configured ? '签到规则未配置' : checkinStatus.checkedInToday ? '今日已签到' : `立即签到 +${checkinStatus.todayBasePoints + checkinStatus.todayBonusPoints}` }}
          </Button>
        </CardHeader>
        <CardContent class="space-y-4">
          <div v-if="checkinStatus.configured" class="grid grid-cols-7 gap-2" data-testid="checkin-calendar">
            <div
              v-for="day in checkinStatus.calendar"
              :key="day.businessDate"
              :data-testid="`checkin-day-${day.businessDate}`"
              class="rounded-lg border px-2 py-2 text-center text-[11px] tabular-nums"
              :class="day.checkedIn ? 'border-success/40 bg-success/10 text-success' : 'border-border bg-muted/20 text-muted-foreground'"
            >
              <div>{{ day.businessDate.slice(5) }}</div>
              <div class="font-semibold">{{ day.checkedIn ? `+${day.points}` : '—' }}</div>
              <div v-if="day.isToday" class="text-[10px] text-primary">今日</div>
            </div>
          </div>
          <p class="text-xs text-muted-foreground">
            基础 {{ checkinStatus.todayBasePoints }} 积分 · 今日周期奖励 {{ checkinStatus.todayBonusPoints }} 积分
            <span v-if="checkinStatus.currentRule">· 周期 {{ checkinStatus.currentRule.cycleDays }} 天</span>
          </p>
          <p v-if="checkinError" role="alert" data-testid="checkin-error" class="text-xs text-danger">{{ checkinError }}</p>
          <div class="space-y-1.5" data-testid="checkin-history">
            <div class="text-xs font-semibold text-foreground">最近签到历史</div>
            <div v-if="checkinHistory.length === 0" class="text-xs text-muted-foreground">暂无签到记录</div>
            <div
              v-for="item in checkinHistory"
              :key="item.id"
              :data-testid="`checkin-history-${item.businessDate}`"
              class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border px-3 py-1.5 text-xs"
            >
              <span>{{ item.businessDate }} · 连续 {{ item.streakDays }} 天（第 {{ item.cycleDay }} 天）</span>
              <span class="font-semibold text-success">+{{ item.totalPoints }} 积分</span>
            </div>
          </div>
        </CardContent>
      </Card>

      <!-- Points Redeem Self-Operated Coupon -->
      <Card class="rounded-2xl border border-border shadow-panel">
        <CardHeader>
          <CardTitle class="flex items-center gap-2 text-base">
            <Gift class="size-4 text-primary" />
            <span>积分兑换自营优惠券</span>
          </CardTitle>
          <CardDescription>
            输入平台自营优惠券模板 ID 与所需积分发起兑换；支持同一幂等键安全重试不重复扣分。
          </CardDescription>
        </CardHeader>
        <CardContent class="space-y-4">
          <form class="grid gap-3 sm:grid-cols-4 sm:items-end" @submit.prevent="handleRedeemCoupon">
            <div class="space-y-1.5">
              <label for="redeem-template-id" class="block text-xs font-medium text-foreground">
                自营券模板 ID
              </label>
              <Input
                id="redeem-template-id"
                v-model="redeemForm.templateId"
                placeholder="例如：1"
                data-testid="redeem-template-id"
              />
            </div>
            <div class="space-y-1.5">
              <label for="redeem-points-cost" class="block text-xs font-medium text-foreground">
                消耗积分
              </label>
              <Input
                id="redeem-points-cost"
                v-model="redeemForm.pointsCost"
                type="number"
                min="1"
                data-testid="redeem-points-cost"
              />
            </div>
            <div class="space-y-1.5">
              <label for="redeem-idem-key" class="flex items-center justify-between text-xs font-medium text-foreground">
                <span>幂等键</span>
                <button
                  type="button"
                  class="text-[11px] text-primary hover:underline"
                  data-testid="redeem-refresh-idem"
                  @click="regenerateIdempotencyKey"
                >
                  生成新键
                </button>
              </label>
              <Input
                id="redeem-idem-key"
                v-model="redeemForm.idempotencyKey"
                class="font-mono text-xs"
                data-testid="redeem-idem-key"
              />
            </div>
            <IdempotentButton
              type="button"
              :loading="redeeming"
              :action="handleRedeemCoupon"
              data-testid="redeem-submit-btn"
            >
              立即兑换
            </IdempotentButton>
          </form>

          <p
            v-if="redeemError"
            role="alert"
            data-testid="redeem-error"
            class="rounded-xl border border-danger/30 bg-danger/10 px-3.5 py-2.5 text-xs text-danger"
          >
            {{ redeemError }}
          </p>

          <p
            v-if="redeemReplayNotice"
            role="status"
            data-testid="redeem-replay-notice"
            class="rounded-xl border border-info/30 bg-info/10 px-3.5 py-2.5 text-xs text-info"
          >
            {{ redeemReplayNotice }}
          </p>

          <div
            v-if="redeemResult?.coupon"
            data-testid="redeem-success-card"
            class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-success/30 bg-success/10 p-4 text-xs"
          >
            <div class="space-y-1">
              <div class="flex items-center gap-2">
                <span class="text-sm font-semibold text-foreground">{{ redeemResult.coupon.templateName }}</span>
                <Badge variant="success">已发放到券包</Badge>
              </div>
              <div class="font-mono text-muted-foreground">券码：{{ redeemResult.coupon.couponNo }}</div>
            </div>
            <div class="text-right tabular-nums">
              <div class="font-semibold text-primary">
                <MoneyText v-if="redeemResult.coupon.discountType === 'FIXED_AMOUNT'" :cents="redeemResult.coupon.discountValue" />
                <span v-else>-{{ (redeemResult.coupon.discountValue / 100).toFixed(2).replace(/\.00$/, '') }}%</span>
              </div>
              <div class="text-muted-foreground">
                有效期至 <UtcDateTime :value="redeemResult.coupon.validTo" :include-seconds="false" />
              </div>
            </div>
          </div>
        </CardContent>
      </Card>

      <!-- Points Ledger Table -->
      <Card class="rounded-2xl border border-border shadow-panel">
        <CardHeader>
          <CardTitle class="flex items-center gap-2 text-base">
            <TrendingUp class="size-4 text-primary" />
            <span>积分明细流水</span>
          </CardTitle>
        </CardHeader>
        <CardContent class="space-y-4">
          <EmptyState
            v-if="ledgerItems.length === 0"
            title="暂无积分变动记录"
            description="完成一笔自营订单确认收货后，积分奖励将自动记入流水。"
          />

          <template v-else>
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>变动类型</TableHead>
                  <TableHead class="text-right">积分变动</TableHead>
                  <TableHead class="text-right">变动后余额</TableHead>
                  <TableHead class="text-right">成长值变动</TableHead>
                  <TableHead>备注 / 关联单号</TableHead>
                  <TableHead>时间</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                <TableRow
                  v-for="row in ledgerItems"
                  :key="row.id"
                  :data-testid="`ledger-row-${row.changeType}`"
                >
                  <TableCell>
                    <Badge :variant="changeTypeLabel(row.changeType).variant">
                      {{ changeTypeLabel(row.changeType).label }}
                    </Badge>
                  </TableCell>
                  <TableCell
                    class="text-right font-semibold tabular-nums"
                    :class="row.deltaPoints >= 0 ? 'text-success' : 'text-danger'"
                  >
                    {{ row.deltaPoints >= 0 ? `+${row.deltaPoints}` : row.deltaPoints }}
                  </TableCell>
                  <TableCell class="text-right tabular-nums">{{ row.balanceAfter }}</TableCell>
                  <TableCell class="text-right tabular-nums">
                    {{ row.growthDelta >= 0 ? `+${row.growthDelta}` : row.growthDelta }}
                  </TableCell>
                  <TableCell class="text-xs text-muted-foreground">
                    {{ row.remark || row.refId || '—' }}
                  </TableCell>
                  <TableCell>
                    <UtcDateTime :value="row.createdAt" />
                  </TableCell>
                </TableRow>
              </TableBody>
            </Table>

            <Pagination v-model:page="page" :total="ledgerTotal" :page-size="pageSize" />
          </template>
        </CardContent>
      </Card>
    </template>
  </div>
</template>
