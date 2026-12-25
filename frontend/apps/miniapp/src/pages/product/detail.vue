<template>
  <view class="page">
    <view v-if="loading" class="empty-tip">加载中...</view>
    <template v-else-if="detail">
      <image
        v-if="detail.spu.mainImageUrl"
        :src="detail.spu.mainImageUrl"
        mode="aspectFill"
        class="cover"
      />
      <view class="card">
        <view v-if="detail.spu.merchantId" class="shop-entry" data-testid="mini-shop-link" @tap="openShop(String(detail.spu.merchantId))">
          <text>🏪 进入店铺 ›</text>
        </view>
        <text class="price">{{ formatCents(selectedSku?.salePriceCents ?? detail.spu.minPriceCents ?? 0) }}</text>
        <text class="title">{{ detail.spu.title }}</text>
        <button size="mini" :disabled="busy" @tap="toggleFavorite">{{ favorited ? '取消收藏' : '收藏商品' }}</button>
        <view v-if="error" @tap="reload">{{ error }} · 重试</view>
        <MemberLogin v-if="needLogin && !signedIn" @ready="resume" />
        <text v-if="detail.spu.subtitle" class="subtitle">{{ detail.spu.subtitle }}</text>
      </view>

      <view class="card">
        <text class="label">选择规格</text>
        <view class="sku-list">
          <view
            v-for="sku in detail.skus"
            :key="sku.id"
            class="sku-chip"
            :class="{ active: selectedSkuId === sku.id, disabled: !available(sku) }"
            @tap="select(sku)"
          >
            <text>{{ sku.skuName }} ({{ formatCents(sku.salePriceCents) }}) {{ available(sku) ? '' : '缺货或停售' }}</text>
          </view>
        </view>
        <view class="qty-row">
          <text class="label">购买数量</text>
          <view class="stepper">
            <button size="mini" :disabled="adding || quantity <= 1" @tap="quantity--">-</button>
            <text class="qty-val">{{ quantity }}</text>
            <button size="mini" :disabled="adding || !selectedSku || quantity >= selectedSku.availableQty" @tap="quantity++">+</button>
          </view>
        </view>
      </view>

      <view v-if="selectedGroupEntry" class="card" data-testid="mini-product-group-buy-panel">
        <view class="group-head">
          <text class="label">拼团专区 · {{ selectedGroupEntry.activityTitle }}</text>
          <text class="group-tip">{{ selectedGroupEntry.item.groupSize }} 人成团，到期未成团自动退款</text>
        </view>
        <view class="group-price-row">
          <text class="group-price" data-testid="mini-product-group-price">{{ formatCents(selectedGroupEntry.item.groupPriceCents) }}</text>
          <text v-if="selectedGroupEntry.item.salePriceCents" class="group-sale">{{ formatCents(selectedGroupEntry.item.salePriceCents) }}</text>
          <text class="group-limit">限购 {{ selectedGroupEntry.item.purchaseLimit }} 件 · 剩余 {{ selectedGroupEntry.item.remainingStock }}</text>
        </view>
        <button
          class="group-open-btn"
          :disabled="selectedGroupEntry.item.remainingStock <= 0"
          data-testid="mini-product-group-open"
          @tap="openGroupBuy('open')"
        >发起拼团</button>
        <view class="group-pending">
          <text class="group-subtitle">待成团列表</text>
          <text v-if="pendingGroups.length === 0" class="meta">暂无待成团，快来发起第一个团吧</text>
          <view v-for="group in pendingGroups" :key="group.groupNo" class="pending-row" :data-testid="`mini-pending-group-${group.groupNo}`">
            <view class="pending-info">
              <text>团长 {{ group.leaderDisplayName }} · {{ group.joinedMembers }}/{{ group.requiredMembers }} 人</text>
              <text class="countdown" :data-testid="`mini-group-countdown-${group.groupNo}`">
                {{ groupExpired(group) ? '已过期' : `剩余 ${groupCountdown(group.expiresAt)}` }}
              </text>
              <text class="invite-line" :data-testid="`mini-group-invite-${group.groupNo}`">/pages/group-buy/group?groupNo={{ group.groupNo }}</text>
            </view>
            <view class="pending-actions">
              <button size="mini" :data-testid="`mini-group-copy-${group.groupNo}`" @tap="copyGroupInvite(group.groupNo)">邀请</button>
              <button
                size="mini"
                class="group-join-btn"
                :disabled="group.joinedMembers >= group.requiredMembers || groupExpired(group)"
                :data-testid="`mini-group-join-${group.groupNo}`"
                @tap="openGroupBuy('join', group.groupNo)"
              >{{ group.joinedMembers >= group.requiredMembers ? '已满团' : '参团' }}</button>
            </view>
          </view>
        </view>
        <text class="zone-link" @tap="openGroupZone">进入拼团专区 ›</text>
      </view>

      <view class="footer-bar">
        <button class="btn-secondary" :disabled="adding || !selectedSku" :loading="adding" @tap="addToCart">加入购物车</button>
        <button class="btn-primary" :disabled="adding || !selectedSku" @tap="buyNow">立即购买</button>
      </view>
    </template>
    <button v-else-if="productId" @tap="loadDetail(productId)">加载失败，点击重试</button>
    <view v-else class="empty-tip">商品不存在</view>
  </view>
</template>

<script setup lang="ts">
import { onLoad, onUnload } from '@dcloudio/uni-app'
import { computed, ref, watch } from 'vue'
import { ApiError, createServerClock, formatCents, formatServerCountdown, type ServerClockSnapshot } from '@ledgermall/api'
import { miniappApi } from '../../api/uniClient'
import MemberLogin from '../../components/MemberLogin.vue'
import { useMemberPage } from '../../utils/memberPage'
import { trackMiniEvent } from '../../utils/analytics'

type SpuDetail = Awaited<ReturnType<typeof miniappApi.getSpuDetail>>
type SkuItem = SpuDetail['skus'][number]

const productId = ref('')
const adding = ref(false)
const favorited = ref(false)
const needLogin = ref(false)
let pendingCart = false
function openShop(merchantId: string) {
  uni.navigateTo({ url: `/pages/shop/index?merchantId=${merchantId}` })
}
const { busy, signedIn, error, reload, run } = useMemberPage(async current => {
  if (!productId.value) return
  const status = await miniappApi.favorite(productId.value)
  if (current()) favorited.value = status.favorited
}, () => { favorited.value = false })
function toggleFavorite() {
  if (!miniappApi.tokenStore.getAccessToken()) {
    pendingCart = false
    needLogin.value = true
    void reload()
    return
  }
  void run(async current => {
    const result = await miniappApi.favorite(productId.value, !favorited.value)
    if (current()) favorited.value = result.favorited
  })
}
async function resume() {
  needLogin.value = false
  await reload()
  if (pendingCart) await addToCart()
  else if (!favorited.value && !error.value) toggleFavorite()
}
const loading = ref(false)
const detail = ref<SpuDetail | null>(null)
const selectedSkuId = ref<string>('')
const quantity = ref(1)
type MiniGroupActivities = Awaited<ReturnType<typeof miniappApi.listStoreGroupBuyActivities>>
type GroupEntry = { activityId: string; activityTitle: string; item: MiniGroupActivities['items'][number]['items'][number] }
const groupActivities = ref<MiniGroupActivities['items']>([])
const pendingGroups = ref<Awaited<ReturnType<typeof miniappApi.listStoreGroupBuyGroups>>['items']>([])
const groupClock = ref<ServerClockSnapshot | null>(null)
const groupTick = ref(Date.now())
let groupTimer: ReturnType<typeof setInterval> | undefined
let preferredGroupBuySkuId = ''

const selectedSku = computed<SkuItem | null>(
  () =>
    detail.value?.skus.find((sku) => sku.id === selectedSkuId.value) ??
    null,
)

function available(sku: SkuItem) {
  return sku.status === 'ACTIVE' && sku.availableQty > 0
}

const selectedGroupEntry = computed<GroupEntry | null>(() => {
  for (const detailItem of groupActivities.value) {
    for (const item of detailItem.items) {
      if (item.skuId === selectedSkuId.value && item.status === 'ACTIVE') {
        return { activityId: detailItem.activity.id, activityTitle: detailItem.activity.title, item }
      }
    }
  }
  return null
})

async function loadPendingGroups() {
  const entry = selectedGroupEntry.value
  if (!entry) {
    pendingGroups.value = []
    groupClock.value = null
    return
  }
  try {
    const res = await miniappApi.listStoreGroupBuyGroups(entry.activityId, entry.item.id)
    pendingGroups.value = res.items
    groupClock.value = createServerClock(res.serverTime, Date.now())
    groupTick.value = Date.now()
  } catch {
    pendingGroups.value = []
    groupClock.value = null
  }
}

async function loadGroupActivities() {
  try {
    const res = await miniappApi.listStoreGroupBuyActivities()
    groupActivities.value = res.items
  } catch {
    groupActivities.value = []
  }
}

function groupCountdown(expiresAt: string): string {
  void groupTick.value
  if (!groupClock.value) return formatServerCountdown(0)
  const ms = groupClock.value.remainingMs(expiresAt)
  return ms > 0 ? formatServerCountdown(ms) : '00:00:00'
}

function groupExpired(group: { expiresAt: string }): boolean {
  void groupTick.value
  return !groupClock.value || groupClock.value.remainingMs(group.expiresAt) <= 0
}

function openGroupBuy(mode: 'open' | 'join', groupNo?: string) {
  const entry = selectedGroupEntry.value
  if (!entry) return
  const url = mode === 'join' && groupNo
    ? `/pages/group-buy/group?groupNo=${encodeURIComponent(groupNo)}`
    : `/pages/group-buy/group?itemId=${encodeURIComponent(entry.item.id)}&activityId=${encodeURIComponent(entry.activityId)}`
  uni.navigateTo({ url })
}

function copyGroupInvite(groupNo: string) {
  uni.setClipboardData({
    data: `/pages/group-buy/group?groupNo=${groupNo}`,
    success() { uni.showToast({ title: '已复制邀请链接', icon: 'success' }) },
  })
}

function openGroupZone() {
  uni.navigateTo({ url: '/pages/group-buy/index' })
}
function select(sku: SkuItem) {
  if (!adding.value && available(sku)) {
    selectedSkuId.value = sku.id
    quantity.value = 1
  }
}

async function loadDetail(spuId: string) {
  loading.value = true
  try {
    const res = await miniappApi.getSpuDetail(spuId)
    detail.value = res
    const preferred = preferredGroupBuySkuId
      ? res.skus.find(s => s.id === preferredGroupBuySkuId && available(s))
      : undefined
    selectedSkuId.value = preferred?.id ?? res.skus.find(available)?.id ?? ''
    trackMiniEvent('PRODUCT_VIEW', { spuId: res.spu.id, skuId: selectedSkuId.value || undefined })
    void loadGroupActivities()
  } catch (err) {
    uni.showToast({
      title: err instanceof Error ? err.message : '商品加载失败',
      icon: 'none',
    })
  } finally {
    loading.value = false
  }
}

async function addToCart() {
  const sku = selectedSku.value
  if (!sku || adding.value) return
  adding.value = true
  try {
    if (!miniappApi.tokenStore.getAccessToken()) {
      pendingCart = needLogin.value = true
      void reload()
      return
    }
    const token = miniappApi.tokenStore.getAccessToken()
    const cart = await miniappApi.getCart()
    if (!token || token !== miniappApi.tokenStore.getAccessToken()) throw new Error('账号变更，请重新加购')
    const existing = cart.items.find(item => item.skuId === sku.id)
    const next = (existing?.quantity ?? 0) + quantity.value
    if (next > (existing?.availableQty ?? sku.availableQty)) throw new Error('含购物车商品已超过库存')
    await miniappApi.upsertCartItem(sku.id, next, true)
    trackMiniEvent('ADD_TO_CART', { spuId: detail.value?.spu.id, skuId: sku.id })
    uni.showToast({ title: '已加入购物车', icon: 'success' })
  } catch (err) {
    uni.showToast({
      title: err instanceof ApiError && err.status === 401 ? '登录过期，请重新登录' : err instanceof Error ? err.message : '加购失败',
      icon: 'none',
    })
  } finally {
    adding.value = false
    if (!miniappApi.tokenStore.getAccessToken()) {
      pendingCart = needLogin.value = true
      void reload()
    }
  }
}

function buyNow() {
  if (!selectedSku.value) return
  uni.navigateTo({
    url: `/pages/checkout/index?skuId=${selectedSku.value.id}&quantity=${quantity.value}`,
  })
}

watch(
  () => selectedGroupEntry.value?.item.id,
  () => { void loadPendingGroups() },
)

onLoad((query) => {
  const id = typeof query?.id === 'string' ? query.id.trim() : ''
  preferredGroupBuySkuId = typeof query?.groupBuySkuId === 'string' ? query.groupBuySkuId.trim() : ''
  productId.value = id
  if (id) {
    void loadDetail(id)
  }
  groupTimer = setInterval(() => { groupTick.value = Date.now() }, 1000)
})

onUnload(() => {
  if (groupTimer) clearInterval(groupTimer)
})
</script>

<style scoped>
.page {
  padding-bottom: 130rpx;
}
.cover {
  width: 100%;
  height: 560rpx;
  background: #e2e8f0;
}
.card {
  margin: 20rpx 24rpx;
  padding: 24rpx;
  background: #ffffff;
  border-radius: 16rpx;
}
.price {
  display: block;
  font-size: 38rpx;
  font-weight: 700;
  color: #dc2626;
  margin-bottom: 10rpx;
}
.title {
  display: block;
  font-size: 32rpx;
  font-weight: 600;
}
.subtitle {
  display: block;
  margin-top: 8rpx;
  color: #64748b;
  font-size: 26rpx;
}
.label {
  display: block;
  font-weight: 600;
  margin-bottom: 16rpx;
}
.sku-list {
  display: flex;
  flex-wrap: wrap;
  gap: 12rpx;
  margin-bottom: 24rpx;
}
.sku-chip {
  padding: 12rpx 20rpx;
  border-radius: 12rpx;
  border: 1px solid #cbd5e1;
  font-size: 24rpx;
}
.sku-chip.disabled { opacity: 0.45; }
.sku-chip.active {
  border-color: #0f766e;
  background: #f0fdfa;
  color: #0f766e;
}
.qty-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.stepper {
  display: flex;
  align-items: center;
  gap: 16rpx;
}
.qty-val {
  min-width: 48rpx;
  text-align: center;
}
.footer-bar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  display: flex;
  gap: 16rpx;
  padding: 16rpx 24rpx;
  background: #ffffff;
  border-top: 1px solid #e2e8f0;
}
.btn-secondary {
  flex: 1;
  background: #f1f5f9;
  color: #0f172a;
}
.btn-primary {
  flex: 1;
  background: #0f766e;
  color: #ffffff;
}
.empty-tip {
  text-align: center;
  padding: 60rpx 0;
  color: #64748b;
}
.shop-entry {
  padding-bottom: 12rpx;
  font-size: 26rpx;
  color: #0f766e;
}
.group-head { display: flex; justify-content: space-between; align-items: baseline; margin-bottom: 12rpx; }
.group-tip { font-size: 22rpx; color: #64748b; }
.group-price-row { display: flex; align-items: baseline; gap: 12rpx; flex-wrap: wrap; margin-bottom: 12rpx; }
.group-price { color: #dc2626; font-size: 36rpx; font-weight: 700; }
.group-sale { color: #94a3b8; font-size: 22rpx; text-decoration: line-through; }
.group-limit { color: #64748b; font-size: 22rpx; }
.group-open-btn { background: #dc2626; color: #fff; margin-bottom: 16rpx; }
.group-subtitle { display: block; font-size: 26rpx; font-weight: 600; margin-bottom: 8rpx; }
.pending-row { display: flex; justify-content: space-between; align-items: center; gap: 12rpx; padding: 12rpx 0; border-bottom: 1px solid #f1f5f9; font-size: 24rpx; }
.pending-info { flex: 1; min-width: 0; }
.pending-actions { display: flex; gap: 8rpx; }
.countdown { display: block; color: #dc2626; font-weight: 600; }
.invite-line { display: block; color: #94a3b8; font-size: 20rpx; word-break: break-all; }
.group-join-btn { background: #0f766e; color: #fff; }
.zone-link { display: block; margin-top: 14rpx; color: #0f766e; font-size: 24rpx; }
</style>
