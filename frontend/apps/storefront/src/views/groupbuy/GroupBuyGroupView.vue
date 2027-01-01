<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, shallowRef } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { Clock, Copy, Flame, RefreshCw, Users } from '@lucide/vue'
import {
  ApiError,
  createIdempotencyKey,
  createServerClock,
  formatServerCountdown,
  type ServerClockSnapshot,
} from '@ledgermall/api'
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
  Select,
  Skeleton,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type {
  GroupBuyShareView,
  MemberAddressView,
  PaymentChannelView,
} from '@/api/storefrontClient'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { usePaySessionStore } from '@/stores/paySession'
import {
  copyTextToClipboard,
  groupBuyShareLink,
  groupBuyStatusLabel,
} from '@/utils/groupBuy'

const route = useRoute()
const router = useRouter()
const api = getStorefrontApi()
const auth = useMemberAuthStore()
const paySession = usePaySessionStore()

const loading = ref(true)
const errorMessage = ref('')
const share = shallowRef<GroupBuyShareView | null>(null)
const clock = shallowRef<ServerClockSnapshot | null>(null)
const tick = ref(Date.now())
const channels = shallowRef<PaymentChannelView[]>([])
const addresses = shallowRef<MemberAddressView[]>([])
const payChannel = ref('MOCK_GATEWAY')
const quantity = ref('1')
const submitting = ref(false)
const idempotencyKey = ref(createIdempotencyKey('gb'))
let timer: ReturnType<typeof setInterval> | undefined

const groupNo = computed(() => String(route.params.groupNo ?? ''))

const remainingMs = computed(() => {
  void tick.value
  return clock.value?.remainingMs(share.value?.expiresAt) ?? 0
})
const expired = computed(() => remainingMs.value <= 0)
const full = computed(() => Boolean(share.value && share.value.joinedMembers >= share.value.requiredMembers))
const canJoin = computed(() =>
  Boolean(share.value && share.value.status === 'PENDING' && !expired.value && !full.value),
)
const countdownText = computed(() =>
  remainingMs.value > 0 ? formatServerCountdown(remainingMs.value) : '已过期',
)

const inviteLink = computed(() => {
  const origin = typeof window !== 'undefined' && window.location?.origin ? window.location.origin : ''
  return groupBuyShareLink(origin, groupNo.value)
})

async function fetchShare() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.getGroupBuyGroupShare(groupNo.value)
    share.value = res
    clock.value = createServerClock(res.serverTime, Date.now())
    tick.value = Date.now()
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载拼团分享信息失败'
  } finally {
    loading.value = false
  }
}

async function loadCheckoutOptions() {
  try {
    const list = await api.listPaymentChannels()
    channels.value = list.filter((ch) => ch.enabled)
    if (channels.value.length > 0 && !channels.value.some((ch) => ch.channelCode === payChannel.value)) {
      payChannel.value = channels.value[0].channelCode
    }
  } catch {
    channels.value = []
  }
  if (auth.isAuthenticated) {
    try {
      addresses.value = (await api.listAddresses()).items
    } catch {
      addresses.value = []
    }
  }
}

function receiverPayload() {
  const defaultAddress = addresses.value.find((a) => a.isDefault) ?? addresses.value[0]
  if (defaultAddress) {
    return { addressId: defaultAddress.id }
  }
  return {
    receiverName: auth.member?.nickname || '拼团买家',
    receiverMobile: auth.member?.mobile || '13800138000',
    receiverAddress: '浙江省杭州市西湖区文三路99号',
    receiverRegionCode: 'DEFAULT',
  }
}

async function handleJoin() {
  if (!share.value) return
  if (!auth.isAuthenticated) {
    toast.info('请先登录后参团')
    await router.push({ name: 'login', query: { redirect: route.fullPath } })
    return
  }
  if (submitting.value) return
  const qty = Math.max(1, Number(quantity.value || 1))
  if (!Number.isInteger(qty) || qty > share.value.purchaseLimit) {
    toast.error(`购买数量需在 1-${share.value.purchaseLimit} 件之间`)
    return
  }
  submitting.value = true
  try {
    const placed = await api.placeGroupBuyOrder({
      idempotencyKey: idempotencyKey.value,
      itemId: share.value.itemId,
      groupId: share.value.groupId,
      quantity: qty,
      payChannel: payChannel.value,
      ...receiverPayload(),
    })
    idempotencyKey.value = createIdempotencyKey('gb')
    paySession.savePlacement(placed.order)
    toast.success('参团下单成功，请完成支付')
    await router.replace({ name: 'pay', params: { payOrderNo: placed.order.payOrder.payOrderNo } })
  } catch (error) {
    if (error instanceof ApiError && error.status >= 400 && error.status < 500) {
      idempotencyKey.value = createIdempotencyKey('gb')
    }
    if (error instanceof ApiError) {
      toast.error(`${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`)
    } else {
      toast.error(error instanceof Error ? error.message : '参团下单失败')
    }
  } finally {
    submitting.value = false
  }
}

async function copyInvite() {
  const ok = await copyTextToClipboard(inviteLink.value)
  if (ok) {
    toast.success('已复制拼团邀请链接')
  } else {
    toast.info(inviteLink.value)
  }
}

onMounted(() => {
  void fetchShare()
  void loadCheckoutOptions()
  timer = setInterval(() => {
    tick.value = Date.now()
  }, 1000)
})

onUnmounted(() => {
  if (timer) clearInterval(timer)
})
</script>

<template>
  <div class="space-y-4" data-testid="group-buy-share-view">
    <div class="flex items-center justify-between gap-2">
      <Button type="button" variant="ghost" size="sm" @click="router.push('/group-buys')">返回拼团专区</Button>
      <Button type="button" variant="ghost" size="sm" @click="fetchShare"><RefreshCw class="size-3.5" /> 刷新</Button>
    </div>
    <div v-if="loading"><Skeleton class="h-64 w-full rounded-2xl" /></div>
    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchShare" />
    <Card v-else-if="share" class="rounded-2xl border border-border shadow-panel">
      <CardHeader>
        <div class="flex flex-wrap items-start justify-between gap-2">
          <div>
            <CardTitle class="flex items-center gap-2 text-lg">
              <Flame class="size-5 text-danger" />
              <span>{{ share.activityTitle }}</span>
            </CardTitle>
            <CardDescription class="mt-1 text-xs">
              团号 {{ share.groupNo }} · 团长 {{ share.leaderDisplayName }}
            </CardDescription>
          </div>
          <Badge :variant="share.status === 'SUCCESS' ? 'success' : share.status === 'FAILED' ? 'danger' : 'warning'">
            {{ groupBuyStatusLabel(share.status) }}
          </Badge>
        </div>
      </CardHeader>
      <CardContent class="space-y-4">
        <div class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border p-4">
          <div class="space-y-1">
            <div class="text-sm font-semibold">{{ share.spuTitle }}</div>
            <div class="text-xs text-muted-foreground">{{ share.skuName }}</div>
            <div class="flex items-baseline gap-2">
              <MoneyText :cents="share.groupPriceCents" class="text-xl font-bold text-danger" data-testid="share-group-price" />
              <MoneyText v-if="share.salePriceCents" :cents="share.salePriceCents" class="text-xs text-muted-foreground line-through" />
            </div>
          </div>
          <div class="space-y-1 text-right text-xs">
            <div class="flex items-center justify-end gap-1.5">
              <Users class="size-4 text-primary" />
              <span class="font-semibold">{{ share.joinedMembers }}/{{ share.requiredMembers }} 人</span>
              <Badge v-if="full" variant="neutral">已满团</Badge>
            </div>
            <div class="flex items-center justify-end gap-1.5 text-muted-foreground">
              <Clock class="size-3.5" />
              <span data-testid="share-countdown">{{ countdownText }}</span>
            </div>
            <div class="text-[11px] text-muted-foreground">
              截止 <UtcDateTime :value="share.expiresAt" />
            </div>
          </div>
        </div>

        <div v-if="share.status === 'PENDING' && expired" class="rounded-xl border border-warning/30 bg-warning/10 p-3 text-xs">
          该拼团邀请已过期，无法继续参团。
          <RouterLink to="/group-buys" class="ml-1 text-primary underline">查看其他拼团</RouterLink>
        </div>
        <div v-else-if="share.status === 'PENDING' && full" class="rounded-xl border border-border bg-muted/40 p-3 text-xs">
          该团已满员，可复制邀请链接分享给好友或自行发起新团。
        </div>
        <div v-else-if="share.status === 'FAILED'" class="rounded-xl border border-danger/30 bg-danger/10 p-3 text-xs text-danger">
          拼团已失败（{{ share.failureReason || '未成团' }}），已支付款项将按原路退回。
          <RouterLink to="/group-buys/mine" class="ml-1 underline">查看退款进度</RouterLink>
        </div>
        <div v-else-if="share.status === 'SUCCESS'" class="rounded-xl border border-success/30 bg-success/10 p-3 text-xs text-success">
          拼团已成团，订单将尽快安排发货。
          <RouterLink to="/orders" class="ml-1 underline">查看我的订单</RouterLink>
        </div>

        <div v-if="canJoin" class="grid gap-2 rounded-xl border border-border p-4 sm:grid-cols-4">
          <div class="space-y-1">
            <label class="text-xs text-muted-foreground">购买数量</label>
            <Input v-model="quantity" type="number" min="1" :max="share.purchaseLimit" data-testid="share-join-qty" />
          </div>
          <div class="space-y-1">
            <label class="text-xs text-muted-foreground">支付方式</label>
            <Select v-model="payChannel" data-testid="share-join-channel">
              <option v-for="ch in channels" :key="ch.channelCode" :value="ch.channelCode">{{ ch.displayName }}</option>
              <option v-if="channels.length === 0" value="MOCK_GATEWAY">MOCK_GATEWAY</option>
            </Select>
          </div>
          <div class="flex items-end sm:col-span-2">
            <IdempotentButton
              class="w-full"
              :disabled="submitting"
              data-testid="share-join-btn"
              :action="handleJoin"
            >
              立即参团
            </IdempotentButton>
          </div>
        </div>

        <div class="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-dashed border-border p-3">
          <div class="min-w-0">
            <div class="text-xs font-medium">邀请链接</div>
            <div class="truncate font-mono text-[11px] text-muted-foreground" data-testid="share-invite-link">{{ inviteLink }}</div>
          </div>
          <Button type="button" size="sm" variant="outline" data-testid="share-copy-btn" @click="copyInvite">
            <Copy class="size-3.5" /> 复制链接
          </Button>
        </div>
      </CardContent>
    </Card>
    <EmptyState v-else title="拼团不存在" description="请确认邀请链接是否正确。" />
  </div>
</template>
