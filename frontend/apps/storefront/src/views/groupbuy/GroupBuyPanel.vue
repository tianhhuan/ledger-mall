<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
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
  Input,
  MoneyText,
  Select,
  toast,
} from '@ledgermall/ui'
import type {
  GroupBuyActivityDetailView,
  GroupBuyItemView,
  GroupBuyPendingGroupView,
  MemberAddressView,
  PaymentChannelView,
} from '@/api/storefrontClient'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { usePaySessionStore } from '@/stores/paySession'
import { copyTextToClipboard, groupBuyShareLink } from '@/utils/groupBuy'
import { trackStorefrontEvent } from '@/utils/analytics'

const props = defineProps<{ skuId: string }>()

const route = useRoute()
const router = useRouter()
const api = getStorefrontApi()
const auth = useMemberAuthStore()
const paySession = usePaySessionStore()

const loading = ref(false)
const submitting = ref(false)
const activities = shallowRef<GroupBuyActivityDetailView[]>([])
const pendingGroups = shallowRef<GroupBuyPendingGroupView[]>([])
const channels = shallowRef<PaymentChannelView[]>([])
const addresses = shallowRef<MemberAddressView[]>([])
const clock = shallowRef<ServerClockSnapshot | null>(null)
const tick = ref(Date.now())
const payChannel = ref('MOCK_GATEWAY')
const quantity = ref('1')
const idempotencyKey = ref(createIdempotencyKey('gb'))
let timer: ReturnType<typeof setInterval> | undefined

interface GroupEntry {
  activityId: string
  activityTitle: string
  item: GroupBuyItemView
}

const groupEntries = computed<GroupEntry[]>(() => {
  const out: GroupEntry[] = []
  for (const detail of activities.value) {
    for (const item of detail.items) {
      if (item.skuId === props.skuId && item.status === 'ACTIVE') {
        out.push({
          activityId: detail.activity.id,
          activityTitle: detail.activity.title,
          item,
        })
      }
    }
  }
  return out
})

const selectedEntry = computed<GroupEntry | null>(() => groupEntries.value[0] ?? null)

function remainingFor(expiresAt: string): number {
  void tick.value
  return clock.value?.remainingMs(expiresAt) ?? 0
}

function countdownLabel(expiresAt: string): string {
  const remaining = remainingFor(expiresAt)
  return remaining > 0 ? formatServerCountdown(remaining) : '已过期'
}

function isGroupFull(group: GroupBuyPendingGroupView): boolean {
  return group.joinedMembers >= group.requiredMembers
}

function isGroupExpired(group: GroupBuyPendingGroupView): boolean {
  return remainingFor(group.expiresAt) <= 0
}

async function fetchActivities() {
  loading.value = true
  try {
    const res = await api.listStoreGroupBuyActivities()
    activities.value = Array.isArray(res?.items) ? res.items.filter((d) => d && Array.isArray(d.items)) : []
  } catch {
    activities.value = []
  } finally {
    loading.value = false
  }
}

async function fetchPendingGroups(entry: GroupEntry | null) {
  if (!entry) {
    pendingGroups.value = []
    clock.value = null
    return
  }
  try {
    const res = await api.listStoreGroupBuyGroups(entry.activityId, {
      itemId: entry.item.id,
      page: 1,
      pageSize: 20,
    })
    pendingGroups.value = Array.isArray(res?.items) ? res.items : []
    clock.value = createServerClock(res?.serverTime, Date.now())
    tick.value = Date.now()
  } catch {
    pendingGroups.value = []
    clock.value = null
  }
}

async function loadCheckoutOptions() {
  try {
    const list = await api.listPaymentChannels()
    const enabled = list.filter((ch) => ch.enabled)
    channels.value = enabled
    if (enabled.length > 0 && !enabled.some((ch) => ch.channelCode === payChannel.value)) {
      payChannel.value = enabled[0].channelCode
    }
  } catch {
    channels.value = []
  }
  if (auth.isAuthenticated) {
    try {
      const res = await api.listAddresses()
      addresses.value = res.items
    } catch {
      addresses.value = []
    }
  } else {
    addresses.value = []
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

async function handlePlace(entry: GroupEntry, group?: GroupBuyPendingGroupView) {
  if (!auth.isAuthenticated) {
    toast.info('请先登录后参与拼团')
    await router.push({ name: 'login', query: { redirect: route.fullPath } })
    return
  }
  if (submitting.value) return
  const qty = Math.max(1, Number(quantity.value || 1))
  if (!Number.isInteger(qty) || qty > entry.item.purchaseLimit) {
    toast.error(`购买数量需在 1-${entry.item.purchaseLimit} 件之间`)
    return
  }
  submitting.value = true
  try {
    const receiver = receiverPayload()
    const placed = await api.placeGroupBuyOrder({
      idempotencyKey: idempotencyKey.value,
      itemId: entry.item.id,
      ...(group ? { groupId: group.groupId } : {}),
      quantity: qty,
      payChannel: payChannel.value,
      ...receiver,
    })
    idempotencyKey.value = createIdempotencyKey('gb')
    paySession.savePlacement(placed.order)
    trackStorefrontEvent(api, 'CHECKOUT_START', {
      spuId: entry.item.spuId,
      skuId: entry.item.skuId,
    })
    toast.success(group ? '参团下单成功，请完成支付' : '开团下单成功，请完成支付')
    await router.replace({
      name: 'pay',
      params: { payOrderNo: placed.order.payOrder.payOrderNo },
    })
  } catch (error) {
    if (error instanceof ApiError && error.status >= 400 && error.status < 500) {
      idempotencyKey.value = createIdempotencyKey('gb')
    }
    if (error instanceof ApiError) {
      toast.error(`${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`)
    } else {
      toast.error(error instanceof Error ? error.message : '拼团下单失败')
    }
  } finally {
    submitting.value = false
  }
}

async function copyInvite(groupNo: string) {
  const origin = typeof window !== 'undefined' && window.location?.origin ? window.location.origin : ''
  const ok = await copyTextToClipboard(groupBuyShareLink(origin, groupNo))
  if (ok) {
    toast.success('已复制拼团邀请链接')
  } else {
    toast.info(groupBuyShareLink(origin, groupNo))
  }
}

watch(
  () => selectedEntry.value?.item.id,
  () => {
    void fetchPendingGroups(selectedEntry.value)
  },
)

watch(
  () => props.skuId,
  () => {
    idempotencyKey.value = createIdempotencyKey('gb')
  },
)

onMounted(() => {
  void fetchActivities()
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
  <Card
    v-if="selectedEntry"
    class="rounded-2xl border border-danger/30 shadow-panel"
    data-testid="product-group-buy-panel"
  >
    <CardHeader class="flex flex-row items-center justify-between gap-3">
      <div>
        <CardTitle class="flex items-center gap-2 text-base">
          <Flame class="size-4 text-danger" />
          <span>拼团专区 · {{ selectedEntry.activityTitle }}</span>
        </CardTitle>
        <CardDescription class="text-xs">
          {{ selectedEntry.item.groupSize }} 人成团，未成团到期自动原路退款并释放库存。
        </CardDescription>
      </div>
      <Button type="button" variant="ghost" size="sm" @click="fetchActivities">
        <RefreshCw class="size-3.5" />
      </Button>
    </CardHeader>
    <CardContent class="space-y-4">
      <div class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-danger/20 bg-danger/5 p-4">
        <div class="space-y-1">
          <div class="text-sm font-semibold text-foreground">
            {{ selectedEntry.item.spuTitle || `商品 #${selectedEntry.item.spuId}` }}
            <span class="ml-1 text-xs font-normal text-muted-foreground">{{ selectedEntry.item.skuName }}</span>
          </div>
          <div class="text-xs text-muted-foreground">当前 SKU 拼团价</div>
          <div class="flex items-baseline gap-2">
            <MoneyText
              :cents="selectedEntry.item.groupPriceCents"
              class="text-2xl font-bold text-danger"
              data-testid="group-buy-price"
            />
            <MoneyText
              v-if="selectedEntry.item.salePriceCents"
              :cents="selectedEntry.item.salePriceCents"
              class="text-xs text-muted-foreground line-through"
            />
          </div>
          <div class="flex flex-wrap items-center gap-2 text-[11px] text-muted-foreground">
            <Badge variant="danger">{{ selectedEntry.item.groupSize }} 人团</Badge>
            <span>剩余团购库存 {{ selectedEntry.item.remainingStock }} 件</span>
            <span>每人限购 {{ selectedEntry.item.purchaseLimit }} 件</span>
            <span>有效 {{ selectedEntry.item.groupValidMinutes }} 分钟</span>
          </div>
        </div>
        <div class="flex flex-wrap items-end gap-2">
          <div class="w-20 space-y-1">
            <label class="text-[11px] text-muted-foreground">数量</label>
            <Input v-model="quantity" type="number" min="1" :max="selectedEntry.item.purchaseLimit" data-testid="group-buy-qty" />
          </div>
          <div class="w-36 space-y-1">
            <label class="text-[11px] text-muted-foreground">支付方式</label>
            <Select v-model="payChannel" data-testid="group-buy-channel">
              <option v-for="ch in channels" :key="ch.channelCode" :value="ch.channelCode">{{ ch.displayName }}</option>
              <option v-if="channels.length === 0" value="MOCK_GATEWAY">MOCK_GATEWAY</option>
            </Select>
          </div>
          <Button
            type="button"
            variant="destructive"
            :disabled="submitting || selectedEntry.item.remainingStock <= 0"
            data-testid="group-buy-open-btn"
            @click="handlePlace(selectedEntry)"
          >
            发起拼团
          </Button>
        </div>
      </div>

      <div class="space-y-2">
        <div class="flex items-center gap-2 text-sm font-medium text-foreground">
          <Users class="size-4 text-primary" />
          <span>待成团列表</span>
        </div>
        <EmptyState
          v-if="pendingGroups.length === 0"
          title="暂无待成团"
          description="点击「发起拼团」成为团长，邀请好友一起参团。"
          data-testid="pending-groups-empty"
        />
        <div v-else class="space-y-2" data-testid="pending-groups-list">
          <div
            v-for="group in pendingGroups"
            :key="group.groupNo"
            class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border p-3"
            :data-testid="`pending-group-${group.groupNo}`"
          >
            <div class="space-y-1 text-xs">
              <div class="flex flex-wrap items-center gap-2">
                <span class="font-semibold text-foreground">团长 {{ group.leaderDisplayName }}</span>
                <Badge variant="outline">{{ group.joinedMembers }}/{{ group.requiredMembers }} 人</Badge>
                <Badge v-if="isGroupFull(group)" variant="neutral">已满团</Badge>
                <Badge v-else-if="isGroupExpired(group)" variant="neutral">已过期</Badge>
              </div>
              <div class="flex items-center gap-1.5 text-muted-foreground">
                <Clock class="size-3.5" />
                <span>剩余</span>
                <span class="font-mono font-semibold text-danger" :data-testid="`group-countdown-${group.groupNo}`">
                  {{ countdownLabel(group.expiresAt) }}
                </span>
              </div>
            </div>
            <div class="flex flex-wrap items-center gap-2">
              <Button
                type="button"
                size="sm"
                variant="outline"
                :data-testid="`group-buy-share-${group.groupNo}`"
                @click="copyInvite(group.groupNo)"
              >
                <Copy class="size-3.5" />
                邀请链接
              </Button>
              <Button
                type="button"
                size="sm"
                variant="destructive"
                :disabled="submitting || isGroupFull(group) || isGroupExpired(group) || group.remainingStock <= 0"
                :data-testid="`group-buy-join-${group.groupNo}`"
                @click="handlePlace(selectedEntry, group)"
              >
                {{ isGroupFull(group) ? '已满团' : isGroupExpired(group) ? '已过期' : '立即参团' }}
              </Button>
            </div>
          </div>
        </div>
      </div>
    </CardContent>
  </Card>
</template>
