<script setup lang="ts">
import { onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { Clock, Copy, Flame, RefreshCw, Users } from '@lucide/vue'
import {
  createServerClock,
  formatServerCountdown,
  type ServerClockSnapshot,
} from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  EmptyState,
  ErrorState,
  MoneyText,
  Pagination,
  Skeleton,
  StatusBadge,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type {
  GroupBuyMineItemView,
  GroupBuyParticipantStatus,
} from '@/api/storefrontClient'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import {
  copyTextToClipboard,
  groupBuyParticipantStatusLabel,
  groupBuyShareLink,
  groupBuyStatusLabel,
} from '@/utils/groupBuy'

const route = useRoute()
const router = useRouter()
const api = getStorefrontApi()
const auth = useMemberAuthStore()

const STATUS_TABS: Array<{ key: '' | GroupBuyParticipantStatus; label: string }> = [
  { key: '', label: '全部' },
  { key: 'RESERVED', label: '待支付' },
  { key: 'PAID', label: '待成团' },
  { key: 'SUCCESS', label: '已成团' },
  { key: 'REFUNDING', label: '退款中' },
  { key: 'REFUNDED', label: '已退款' },
  { key: 'REFUND_FAILED', label: '退款失败' },
  { key: 'RELEASED', label: '已取消/释放' },
]

const loading = ref(true)
const errorMessage = ref('')
const items = shallowRef<GroupBuyMineItemView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 10
const statusFilter = ref<'' | GroupBuyParticipantStatus>('')
const clock = shallowRef<ServerClockSnapshot | null>(null)
const tick = ref(Date.now())
let timer: ReturnType<typeof setInterval> | undefined

function countdownFor(item: GroupBuyMineItemView): string {
  void tick.value
  if (!clock.value) return formatServerCountdown(0)
  const remaining = clock.value.remainingMs(item.expiresAt)
  return remaining > 0 ? formatServerCountdown(remaining) : '已过期'
}

function isPendingExpired(item: GroupBuyMineItemView): boolean {
  void tick.value
  return !clock.value || clock.value.remainingMs(item.expiresAt) <= 0
}

function canShare(item: GroupBuyMineItemView): boolean {
  return item.groupStatus === 'PENDING' && !isPendingExpired(item)
}

async function fetchMine() {
  if (!auth.isAuthenticated) {
    await router.push({ name: 'login', query: { redirect: route.fullPath } })
    return
  }
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listMyGroupBuys({
      status: statusFilter.value || undefined,
      page: page.value,
      pageSize,
    })
    items.value = res.items
    total.value = res.total
    clock.value = createServerClock(res.serverTime, Date.now())
    tick.value = Date.now()
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载我的拼团失败'
  } finally {
    loading.value = false
  }
}

function selectStatus(status: '' | GroupBuyParticipantStatus) {
  statusFilter.value = status
  page.value = 1
  void fetchMine()
}

async function copyShareLink(item: GroupBuyMineItemView) {
  const origin = typeof window !== 'undefined' && window.location?.origin ? window.location.origin : ''
  const link = groupBuyShareLink(origin, item.groupNo)
  const ok = await copyTextToClipboard(link)
  if (ok) {
    toast.success('已复制拼团邀请链接')
  } else {
    toast.info(link)
  }
}

watch(page, () => {
  void fetchMine()
})

onMounted(() => {
  void fetchMine()
  timer = setInterval(() => {
    tick.value = Date.now()
  }, 1000)
})

onUnmounted(() => {
  if (timer) clearInterval(timer)
})
</script>

<template>
  <div class="space-y-5" data-testid="my-group-buys-view">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="flex items-center gap-2 text-xl font-semibold tracking-tight text-foreground">
          <Flame class="size-5 text-danger" />
          <span>我的拼团</span>
        </h1>
        <p class="mt-0.5 text-xs text-muted-foreground">
          查看开团/参团进度、支付取消释放、成团状态与失败退款进度。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <RouterLink to="/group-buys">
          <Button type="button" variant="outline" size="sm">拼团专区</Button>
        </RouterLink>
        <Button type="button" variant="outline" size="sm" @click="fetchMine">
          <RefreshCw class="size-3.5" /> 刷新
        </Button>
      </div>
    </div>

    <div class="flex items-center gap-1.5 overflow-x-auto rounded-2xl border border-border bg-card p-3 shadow-panel">
      <Button
        v-for="tab in STATUS_TABS"
        :key="tab.key || 'ALL'"
        type="button"
        size="sm"
        class="shrink-0"
        :variant="statusFilter === tab.key ? 'default' : 'outline'"
        :data-testid="`my-group-buy-tab-${tab.key || 'ALL'}`"
        @click="selectStatus(tab.key)"
      >
        {{ tab.label }}
      </Button>
    </div>

    <div v-if="loading" class="space-y-3">
      <Skeleton v-for="n in 3" :key="n" class="h-36 w-full rounded-2xl" />
    </div>
    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchMine" />
    <EmptyState
      v-else-if="items.length === 0"
      title="暂无拼团记录"
      description="去拼团专区发起或参与拼团吧。"
    />
    <template v-else>
      <div class="space-y-3">
        <Card
          v-for="item in items"
          :key="item.participantId"
          class="rounded-2xl border border-border shadow-panel"
          :data-testid="`my-group-buy-${item.groupNo}`"
        >
          <CardContent class="space-y-3 p-4">
            <div class="flex flex-wrap items-start justify-between gap-3">
              <div class="space-y-1">
                <div class="flex flex-wrap items-center gap-2">
                  <span class="text-sm font-semibold text-foreground">{{ item.spuTitle }}</span>
                  <span class="text-xs text-muted-foreground">{{ item.skuName }}</span>
                  <Badge v-if="item.leader" variant="danger">团长</Badge>
                  <Badge :variant="item.groupStatus === 'SUCCESS' ? 'success' : item.groupStatus === 'FAILED' ? 'danger' : 'warning'">
                    {{ groupBuyStatusLabel(item.groupStatus) }}
                  </Badge>
                  <Badge variant="outline">{{ groupBuyParticipantStatusLabel(item.participantStatus) }}</Badge>
                </div>
                <div class="text-xs text-muted-foreground">
                  {{ item.activityTitle }} · 团号 {{ item.groupNo }}
                </div>
                <div class="flex flex-wrap items-center gap-3 text-xs">
                  <MoneyText :cents="item.unitPriceCents" class="font-semibold text-danger" />
                  <span class="text-muted-foreground">× {{ item.quantity }} 件</span>
                  <span class="inline-flex items-center gap-1 text-muted-foreground">
                    <Users class="size-3.5" /> {{ item.joinedMembers }}/{{ item.requiredMembers }} 人（实付 {{ item.paidMembers }}）
                  </span>
                </div>
              </div>
              <div class="flex flex-col items-end gap-1 text-xs">
                <div v-if="item.groupStatus === 'PENDING'" class="flex items-center gap-1.5 text-muted-foreground">
                  <Clock class="size-3.5" />
                  <span>剩余</span>
                  <span class="font-mono font-semibold text-danger">{{ countdownFor(item) }}</span>
                </div>
                <div v-else class="text-muted-foreground">
                  截止 <UtcDateTime :value="item.expiresAt" />
                </div>
                <div v-if="item.groupStatus === 'SUCCESS' && item.succeededAt" class="text-success">
                  成团时间 <UtcDateTime :value="item.succeededAt" />
                </div>
                <div v-if="item.groupStatus === 'FAILED'" class="text-danger">
                  失败原因：{{ item.failureReason || '未成团' }}
                </div>
              </div>
            </div>

            <div v-if="item.participantStatus === 'RELEASED'" class="rounded-xl border border-border bg-muted/40 p-3 text-xs">
              未支付占位已取消/释放（{{ item.releaseReason || '支付取消或拼团失效' }}），占用的名额与库存已归还。
              <span v-if="item.releasedAt">释放时间：<UtcDateTime :value="item.releasedAt" /></span>
            </div>

            <div
              v-if="item.afterSaleNo || item.refundedAt || item.refundFailureReason || item.participantStatus === 'REFUNDED' || item.participantStatus === 'REFUNDING' || item.participantStatus === 'REFUND_FAILED'"
              class="space-y-1 rounded-xl border border-border bg-muted/30 p-3 text-xs"
              data-testid="group-buy-refund-progress"
            >
              <div class="flex flex-wrap items-center gap-2">
                <span class="font-medium">退款进度</span>
                <StatusBadge v-if="item.afterSaleStatus" :status="item.afterSaleStatus" />
                <Badge v-if="item.refundStatusDetail" variant="outline">{{ item.refundStatusDetail }}</Badge>
              </div>
              <div v-if="item.afterSaleNo" class="font-mono text-[11px] text-muted-foreground">
                售后单：{{ item.afterSaleNo }}
              </div>
              <div v-if="item.refundBuyerCents != null" class="flex items-center gap-1">
                <span class="text-muted-foreground">退款金额</span>
                <MoneyText :cents="item.refundBuyerCents" class="font-semibold" />
              </div>
              <div v-if="item.refundedAt" class="text-success">
                已退款时间：<UtcDateTime :value="item.refundedAt" />
              </div>
              <div v-if="item.refundFailureReason" class="text-danger">
                退款失败原因：{{ item.refundFailureReason }}
              </div>
            </div>

            <div class="flex flex-wrap items-center gap-2">
              <RouterLink v-if="item.orderNo" :to="`/orders/${item.orderNo}`">
                <Button type="button" size="sm" variant="outline">查看订单</Button>
              </RouterLink>
              <RouterLink :to="`/group-buys/groups/${item.groupNo}`">
                <Button type="button" size="sm" variant="outline">拼团详情</Button>
              </RouterLink>
              <Button
                v-if="canShare(item)"
                type="button"
                size="sm"
                variant="outline"
                :data-testid="`my-group-buy-share-${item.groupNo}`"
                @click="copyShareLink(item)"
              >
                <Copy class="size-3.5" /> 复制邀请链接
              </Button>
              <span v-if="item.groupStatus === 'PENDING' && isPendingExpired(item)" class="text-xs text-muted-foreground">
                邀请链接已过期
              </span>
            </div>
          </CardContent>
        </Card>
      </div>
      <Pagination v-model:page="page" :total="total" :page-size="pageSize" />
    </template>
  </div>
</template>
