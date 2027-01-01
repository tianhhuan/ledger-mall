<template>
  <view class="page">
    <view v-if="loading" class="empty-tip">加载中...</view>
    <view v-else-if="error" class="empty-tip" @tap="loadAll">{{ error }} · 重试</view>
    <template v-else>
      <view v-if="share" class="card" data-testid="mini-group-share-view">
        <view class="row-between">
          <text class="activity-title">{{ share.activityTitle }}</text>
          <text class="status">{{ statusLabel }}</text>
        </view>
        <text class="meta">团号 {{ share.groupNo }} · 团长 {{ share.leaderDisplayName }}</text>
        <text class="product-title">{{ share.spuTitle }} · {{ share.skuName }}</text>
        <view class="row-between">
          <text class="group-price">{{ formatCents(share.groupPriceCents) }}</text>
          <text class="sale-price">原价 {{ formatCents(share.salePriceCents ?? share.groupPriceCents) }}</text>
        </view>
        <text class="meta">{{ share.joinedMembers }}/{{ share.requiredMembers }} 人已参与，实付 {{ share.paidMembers }} 人</text>
        <text v-if="share.status === 'PENDING'" class="countdown" data-testid="mini-group-countdown">
          剩余 {{ countdownText }}
        </text>
        <text v-if="share.status === 'PENDING' && expired" class="notice warn">该拼团邀请已过期，无法继续参团</text>
        <text v-else-if="share.status === 'PENDING' && full" class="notice">该团已满员，可复制邀请链接分享给好友</text>
        <text v-else-if="share.status === 'FAILED'" class="notice error" data-testid="mini-group-failed">
          拼团失败（{{ share.failureReason || '未成团' }}），已支付款项将原路退回
        </text>
        <text v-else-if="share.status === 'SUCCESS'" class="notice success" data-testid="mini-group-success">拼团已成团，商家将尽快发货</text>
        <view class="invite-row">
          <text class="invite-text" data-testid="mini-group-invite-link">{{ inviteLink }}</text>
          <button size="mini" data-testid="mini-group-copy-invite" @tap="copyInvite">复制</button>
        </view>
        <view v-if="canJoin" class="join-box">
          <text class="label">参团数量（限购 {{ share.purchaseLimit }} 件）</text>
          <input class="field" type="number" v-model="quantity" data-testid="mini-group-qty" />
          <button class="primary" :disabled="submitting" data-testid="mini-group-join-btn" @tap="requireLoginOrJoin">
            立即参团
          </button>
        </view>
      </view>

      <view v-if="openItem" class="card" data-testid="mini-group-open-view">
        <text class="activity-title">{{ openActivityTitle }}</text>
        <text class="product-title">{{ openItem.spuTitle }} · {{ openItem.skuName }}</text>
        <view class="row-between">
          <text class="group-price">{{ formatCents(openItem.groupPriceCents) }}</text>
          <text class="sale-price">原价 {{ formatCents(openItem.salePriceCents ?? openItem.groupPriceCents) }}</text>
        </view>
        <text class="meta">{{ openItem.groupSize }} 人成团 · 剩余 {{ openItem.remainingStock }} 份 · 限购 {{ openItem.purchaseLimit }} 件</text>
        <view class="join-box">
          <text class="label">购买数量</text>
          <input class="field" type="number" v-model="quantity" data-testid="mini-group-open-qty" />
          <button class="primary" :disabled="submitting" data-testid="mini-group-open-btn" @tap="requireLoginOrOpen">
            发起拼团
          </button>
        </view>
      </view>

      <MemberLogin v-if="needLogin" @ready="onLoginReady" />
    </template>
  </view>
</template>
<script setup lang="ts">
import { computed, ref } from 'vue'
import { onLoad, onShareAppMessage, onUnload } from '@dcloudio/uni-app'
import {
  ApiError,
  createIdempotencyKey,
  createServerClock,
  formatCents,
  formatServerCountdown,
  type ServerClockSnapshot,
} from '@ledgermall/api'
import { miniappApi as api } from '@/api/uniClient'
import MemberLogin from '../../components/MemberLogin.vue'
import { invokeWechatJsapiPay } from '../../utils/wechatAuth'
import { trackMiniEvent } from '../../utils/analytics'

type ShareView = Awaited<ReturnType<typeof api.getGroupBuyGroupShare>>
type ActivityDetail = Awaited<ReturnType<typeof api.getStoreGroupBuyActivity>>
type GroupItem = ActivityDetail['items'][number]

const loading = ref(false)
const error = ref('')
const share = ref<ShareView | null>(null)
const openActivityTitle = ref('')
const openItem = ref<GroupItem | null>(null)
const clock = ref<ServerClockSnapshot | null>(null)
const tick = ref(Date.now())
const quantity = ref('1')
const submitting = ref(false)
const needLogin = ref(false)
let pendingAction: 'join' | 'open' | null = null
let timer: ReturnType<typeof setInterval> | undefined
let idempotencyKey = createIdempotencyKey('gb')
let queryGroupNo = ''
let queryItemId = ''
let queryActivityId = ''

const statusLabels: Record<string, string> = { PENDING: '待成团', SUCCESS: '已成团', FAILED: '拼团失败' }
const statusLabel = computed(() => statusLabels[share.value?.status ?? ''] ?? share.value?.status ?? '')
const remainingMs = computed(() => {
  void tick.value
  return clock.value?.remainingMs(share.value?.expiresAt) ?? 0
})
const expired = computed(() => Boolean(share.value) && remainingMs.value <= 0)
const full = computed(() => Boolean(share.value && share.value.joinedMembers >= share.value.requiredMembers))
const canJoin = computed(() => Boolean(share.value && share.value.status === 'PENDING' && !expired.value && !full.value))
const countdownText = computed(() => remainingMs.value > 0 ? formatServerCountdown(remainingMs.value) : '已过期')
const inviteLink = computed(() => share.value ? `/pages/group-buy/group?groupNo=${share.value.groupNo}` : '')

onShareAppMessage(() => ({
  title: share.value ? `邀请你参团：${share.value.spuTitle}` : '邀请你一起拼团',
  path: share.value ? `/pages/group-buy/group?groupNo=${encodeURIComponent(share.value.groupNo)}` : '/pages/group-buy/index',
}))

async function loadAll() {
  loading.value = true
  error.value = ''
  try {
    if (queryGroupNo) {
      const res = await api.getGroupBuyGroupShare(queryGroupNo)
      share.value = res
      openItem.value = null
      clock.value = createServerClock(res.serverTime, Date.now())
    } else if (queryActivityId && queryItemId) {
      const detail = await api.getStoreGroupBuyActivity(queryActivityId)
      const item = detail.items.find((it) => it.id === queryItemId)
      if (!item) throw new Error('拼团商品不存在或已停售')
      openActivityTitle.value = detail.activity.title
      openItem.value = item
      share.value = null
    } else {
      throw new Error('缺少拼团参数')
    }
    tick.value = Date.now()
  } catch (err) {
    error.value = err instanceof Error ? err.message : '加载拼团信息失败'
  } finally {
    loading.value = false
  }
}

function requireLoginOrJoin() {
  if (!api.tokenStore.getAccessToken()) {
    pendingAction = 'join'
    needLogin.value = true
    return
  }
  void submitOrder('join')
}

function requireLoginOrOpen() {
  if (!api.tokenStore.getAccessToken()) {
    pendingAction = 'open'
    needLogin.value = true
    return
  }
  void submitOrder('open')
}

function onLoginReady() {
  needLogin.value = false
  const action = pendingAction
  pendingAction = null
  if (action === 'join') void submitOrder('join')
  else if (action === 'open') void submitOrder('open')
}

function receiverPayload(address?: Awaited<ReturnType<typeof api.listAddresses>>['items'][number]) {
  if (address) return { addressId: address.id }
  return {
    receiverName: '拼团买家',
    receiverMobile: '13800138000',
    receiverAddress: '浙江省杭州市西湖区文三路99号',
    receiverRegionCode: 'DEFAULT',
  }
}

async function submitOrder(mode: 'join' | 'open') {
  if (submitting.value) return
  const itemId = mode === 'join' ? share.value?.itemId : openItem.value?.id
  const maxLimit = mode === 'join' ? share.value?.purchaseLimit : openItem.value?.purchaseLimit
  if (!itemId) return
  const qty = Math.max(1, Number(quantity.value || 1))
  if (!Number.isInteger(qty) || (maxLimit && qty > maxLimit)) {
    uni.showToast({ title: `购买数量需在 1-${maxLimit} 件之间`, icon: 'none' })
    return
  }
  submitting.value = true
  try {
    const book = await api.listAddresses().catch(() => ({ items: [] as Awaited<ReturnType<typeof api.listAddresses>>['items'] }))
    const address = book.items.find((a) => a.isDefault) ?? book.items[0]
    const bindings = await api.bindings().catch(() => ({ items: [] as Awaited<ReturnType<typeof api.bindings>>['items'] }))
    const openId = bindings.items.find((b) => b.provider === 'WECHAT_MINIAPP')?.openId
    const payChannel = openId ? 'WECHAT_PAY' : 'MOCK_GATEWAY'
    const placed = await api.placeGroupBuyOrder({
      idempotencyKey,
      itemId,
      ...(mode === 'join' && share.value ? { groupId: share.value.groupId } : {}),
      quantity: qty,
      payChannel,
      ...(openId ? { tradeType: 'JSAPI', openId } : {}),
      ...receiverPayload(address),
    })
    idempotencyKey = createIdempotencyKey('gb')
    trackMiniEvent('CHECKOUT_START')
    if (openId) {
      const params = placed.order.paymentInitiation?.extraParams ??
        (await api.getPayOrder(placed.order.payOrder.payOrderNo)).paymentInitiation?.extraParams
      const { timeStamp, nonceStr, package: pkg, signType, paySign } = params ?? {}
      if (typeof timeStamp === 'string' && typeof nonceStr === 'string' && typeof pkg === 'string' &&
          typeof paySign === 'string' && (signType === 'RSA' || signType === 'MD5' || signType === 'HMAC-SHA256')) {
        await invokeWechatJsapiPay({ timeStamp, nonceStr, package: pkg, signType, paySign })
      }
    }
    uni.showToast({ title: mode === 'join' ? '参团成功' : '开团成功', icon: 'success' })
    if (mode === 'open' && placed.group?.groupNo) {
      uni.redirectTo({ url: `/pages/group-buy/group?groupNo=${encodeURIComponent(placed.group.groupNo)}` })
    } else {
      uni.redirectTo({ url: '/pages/group-buy/mine' })
    }
  } catch (err) {
    if (err instanceof ApiError && err.status >= 400 && err.status < 500) {
      idempotencyKey = createIdempotencyKey('gb')
    }
    uni.showToast({ title: err instanceof Error ? err.message : '拼团下单失败', icon: 'none' })
  } finally {
    submitting.value = false
  }
}

function copyInvite() {
  if (!inviteLink.value) return
  uni.setClipboardData({
    data: inviteLink.value,
    success() { uni.showToast({ title: '已复制邀请链接', icon: 'success' }) },
  })
}

onLoad((query) => {
  queryGroupNo = typeof query?.groupNo === 'string' ? query.groupNo.trim() : ''
  queryItemId = typeof query?.itemId === 'string' ? query.itemId.trim() : ''
  queryActivityId = typeof query?.activityId === 'string' ? query.activityId.trim() : ''
  void loadAll()
  timer = setInterval(() => { tick.value = Date.now() }, 1000)
})

onUnload(() => {
  if (timer) clearInterval(timer)
})
</script>
<style scoped>
.page { padding: 24rpx; }
.card { background: #fff; border-radius: 20rpx; padding: 24rpx; margin-bottom: 20rpx; line-height: 1.7; }
.row-between { display: flex; justify-content: space-between; align-items: center; gap: 12rpx; }
.activity-title { font-size: 30rpx; font-weight: 600; }
.status { font-size: 24rpx; color: #b45309; }
.meta { display: block; font-size: 24rpx; color: #64748b; }
.product-title { display: block; font-size: 28rpx; font-weight: 500; margin: 12rpx 0; }
.group-price { color: #dc2626; font-size: 34rpx; font-weight: 700; }
.sale-price { color: #94a3b8; font-size: 22rpx; text-decoration: line-through; }
.countdown { display: block; color: #dc2626; font-weight: 600; font-size: 28rpx; margin: 8rpx 0; }
.notice { display: block; background: #f1f5f9; border-radius: 12rpx; padding: 14rpx 18rpx; font-size: 24rpx; margin: 12rpx 0; }
.notice.warn { background: #fffbeb; color: #b45309; }
.notice.error { background: #fef2f2; color: #b91c1c; }
.notice.success { background: #ecfdf5; color: #047857; }
.invite-row { display: flex; align-items: center; justify-content: space-between; gap: 12rpx; margin: 12rpx 0; padding: 12rpx; border: 1px dashed #cbd5e1; border-radius: 12rpx; }
.invite-text { flex: 1; font-size: 22rpx; color: #64748b; word-break: break-all; }
.join-box { margin-top: 20rpx; }
.label { display: block; font-size: 24rpx; color: #475569; margin-bottom: 8rpx; }
.field { border: 1px solid #e2e8f0; border-radius: 12rpx; padding: 14rpx; margin-bottom: 14rpx; }
.primary { background: #0f766e; color: #fff; }
.empty-tip { text-align: center; color: #64748b; padding: 60rpx 0; }
</style>
