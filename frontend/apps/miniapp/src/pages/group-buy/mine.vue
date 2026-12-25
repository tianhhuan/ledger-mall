<template>
  <view class="page">
    <MemberLogin v-if="!signedIn" @ready="reload" />
    <template v-else>
      <view class="header">
        <text class="title">我的拼团</text>
        <navigator url="/pages/group-buy/index" class="zone-link">拼团专区 ›</navigator>
      </view>
      <view class="tabs">
        <button
          v-for="tab in tabs"
          :key="tab.value || 'ALL'"
          size="mini"
          :class="{ active: statusFilter === tab.value }"
          @tap="selectTab(tab.value)"
        >{{ tab.label }}</button>
      </view>
      <view v-if="busy && items.length === 0" class="empty-tip">加载中...</view>
      <view v-else-if="error" class="empty-tip" @tap="reload">{{ error }} · 重试</view>
      <view v-else-if="items.length === 0" class="empty-tip">暂无拼团记录</view>
      <view v-else>
        <view v-for="item in items" :key="item.participantId" class="card" :data-testid="`mini-my-group-${item.groupNo}`">
          <view class="row-between">
            <text class="product">{{ item.spuTitle }} · {{ item.skuName }}</text>
            <text class="status">{{ groupStatusLabel(item.groupStatus) }}</text>
          </view>
          <text class="meta">{{ item.activityTitle }} · {{ item.groupNo }}</text>
          <text class="meta">{{ formatCents(item.unitPriceCents) }} × {{ item.quantity }} · {{ item.joinedMembers }}/{{ item.requiredMembers }} 人</text>
          <text class="meta">参团状态：{{ participantStatusLabel(item.participantStatus) }}</text>
          <text v-if="item.groupStatus === 'PENDING'" class="countdown">剩余 {{ countdownFor(item) }}</text>
          <text v-if="item.groupStatus === 'FAILED'" class="error-text">失败原因：{{ item.failureReason || '未成团' }}</text>
          <view v-if="item.participantStatus === 'RELEASED'" class="notice">
            未支付占位已取消/释放：{{ item.releaseReason || '支付取消或拼团失效' }}
          </view>
          <view v-if="hasRefund(item)" class="refund" data-testid="mini-group-refund-progress">
            <text class="refund-title">退款进度</text>
            <text v-if="item.afterSaleNo" class="meta">售后单：{{ item.afterSaleNo }}</text>
            <text v-if="item.afterSaleStatus || item.refundStatusDetail" class="meta">
              状态：{{ item.afterSaleStatus || 'REFUNDING' }}{{ item.refundStatusDetail ? ` / ${item.refundStatusDetail}` : '' }}
            </text>
            <text v-if="item.refundBuyerCents != null" class="meta">退款金额：{{ formatCents(item.refundBuyerCents) }}</text>
            <text v-if="item.refundFailureReason" class="error-text">退款失败：{{ item.refundFailureReason }}</text>
          </view>
          <view class="actions">
            <button size="mini" @tap="openGroup(item.groupNo)">拼团详情</button>
            <button
              v-if="item.groupStatus === 'PENDING' && canShare(item)"
              size="mini"
              :data-testid="`mini-group-share-${item.groupNo}`"
              @tap="copyShare(item.groupNo)"
            >复制邀请</button>
          </view>
        </view>
      </view>
    </template>
  </view>
</template>
<script setup lang="ts">
import { onUnload } from '@dcloudio/uni-app'
import { ref } from 'vue'
import { createServerClock, formatCents, formatServerCountdown, type ServerClockSnapshot } from '@ledgermall/api'
import { miniappApi as api } from '@/api/uniClient'
import MemberLogin from '../../components/MemberLogin.vue'
import { useMemberPage } from '../../utils/memberPage'

type MineItem = Awaited<ReturnType<typeof api.listMyGroupBuys>>['items'][number]

const tabs: Array<{ value: '' | ParticipantStatus; label: string }> = [
  { value: '', label: '全部' }, { value: 'PAID', label: '待成团' },
  { value: 'SUCCESS', label: '已成团' }, { value: 'REFUNDING', label: '退款中' },
  { value: 'REFUNDED', label: '已退款' }, { value: 'REFUND_FAILED', label: '退款失败' },
  { value: 'RELEASED', label: '已取消' },
]
type ParticipantStatus = 'RESERVED' | 'PAID' | 'SUCCESS' | 'RELEASED' | 'REFUNDING' | 'REFUNDED' | 'REFUND_FAILED'
const statusFilter = ref<'' | ParticipantStatus>('')
const items = ref<MineItem[]>([])
const clock = ref<ServerClockSnapshot | null>(null)
const tick = ref(Date.now())
let timer: ReturnType<typeof setInterval> | undefined

async function loadMine(current: () => boolean) {
  const res = await api.listMyGroupBuys({ status: statusFilter.value || undefined, page: 1, pageSize: 20 })
  if (!current()) return
  items.value = res.items
  clock.value = createServerClock(res.serverTime, Date.now())
  tick.value = Date.now()
}
const { signedIn, busy, error, reload } = useMemberPage(loadMine, () => { items.value = []; clock.value = null })

function selectTab(value: '' | ParticipantStatus) {
  statusFilter.value = value
  reload()
}

function countdownFor(item: MineItem): string {
  void tick.value
  if (!clock.value) return formatServerCountdown(0)
  const ms = clock.value.remainingMs(item.expiresAt)
  return ms > 0 ? formatServerCountdown(ms) : '已过期'
}

function canShare(item: MineItem): boolean {
  return !clock.value || clock.value.remainingMs(item.expiresAt) > 0
}
function hasRefund(item: MineItem): boolean {
  return Boolean(item.afterSaleNo || item.refundedAt || item.refundFailureReason ||
    ['REFUNDING', 'REFUNDED', 'REFUND_FAILED'].includes(item.participantStatus))
}
function groupStatusLabel(status: string): string {
  return status === 'SUCCESS' ? '已成团' : status === 'FAILED' ? '拼团失败' : '待成团'
}
function participantStatusLabel(status: string): string {
  const labels: Record<string, string> = {
    RESERVED: '待支付', PAID: '已支付待成团', SUCCESS: '已成团', RELEASED: '已取消/释放',
    REFUNDING: '退款处理中', REFUNDED: '已退款', REFUND_FAILED: '退款失败',
  }
  return labels[status] ?? status
}
function openGroup(groupNo: string) {
  uni.navigateTo({ url: `/pages/group-buy/group?groupNo=${encodeURIComponent(groupNo)}` })
}
function copyShare(groupNo: string) {
  const link = `/pages/group-buy/group?groupNo=${groupNo}`
  uni.setClipboardData({ data: link, success() { uni.showToast({ title: '已复制邀请链接', icon: 'success' }) } })
}

onUnload(() => { if (timer) clearInterval(timer) })
timer = setInterval(() => { tick.value = Date.now() }, 1000)
</script>
<style scoped>
.page { padding: 24rpx; }
.header { display: flex; justify-content: space-between; align-items: center; margin-bottom: 16rpx; }
.title { font-size: 34rpx; font-weight: 700; color: #0f766e; }
.zone-link { font-size: 24rpx; color: #0f766e; }
.tabs { display: flex; flex-wrap: wrap; gap: 10rpx; margin-bottom: 18rpx; }
.tabs .active { background: #0f766e; color: #fff; }
.card { background: #fff; border-radius: 16rpx; padding: 20rpx; margin-bottom: 16rpx; line-height: 1.7; }
.row-between { display: flex; justify-content: space-between; align-items: center; gap: 12rpx; }
.product { font-size: 28rpx; font-weight: 600; }
.status { font-size: 24rpx; color: #b45309; }
.meta { display: block; font-size: 24rpx; color: #64748b; }
.countdown { display: block; color: #dc2626; font-size: 26rpx; font-weight: 600; }
.error-text { display: block; color: #b91c1c; font-size: 24rpx; }
.notice { margin-top: 10rpx; padding: 12rpx; background: #f1f5f9; border-radius: 12rpx; font-size: 24rpx; color: #475569; }
.refund { margin-top: 10rpx; padding: 12rpx; background: #f8fafc; border: 1px solid #e2e8f0; border-radius: 12rpx; }
.refund-title { display: block; font-size: 26rpx; font-weight: 600; }
.actions { display: flex; gap: 12rpx; margin-top: 12rpx; }
.empty-tip { text-align: center; color: #64748b; padding: 48rpx 0; }
</style>
