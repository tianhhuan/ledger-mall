<template>
  <view class="page">
    <MemberLogin v-if="!signedIn" @ready="reload" />
    <view v-else-if="loading" class="empty-tip">加载中...</view>
    <view v-else-if="error" class="empty-tip" @tap="reload">{{ error }} · 重试</view>
    <view v-else-if="items.length === 0" class="empty-tip">购物车为空</view>
    <view v-else class="list">
      <view v-for="item in items" :key="item.skuId" class="cart-card">
        <view class="info">
          <text class="title">{{ item.spuTitle }} · {{ item.skuName }}</text>
          <text class="price">{{ formatCents(item.unitPriceCents) }}</text>
        </view>
        <view class="actions">
          <button size="mini" @tap="changeQty(item.skuId, Math.max(1, item.quantity - 1), item.selected)">-</button>
          <text class="qty">{{ item.quantity }}</text>
          <button size="mini" @tap="changeQty(item.skuId, item.quantity + 1, item.selected)">+</button>
          <button size="mini" class="del-btn" @tap="removeItem(item.skuId)">删除</button>
        </view>
      </view>
    </view>

    <view v-if="!loading && !error && items.length > 0" class="footer-bar">
      <view>
        <text class="total-label">合计：</text>
        <text class="total-price">{{ formatCents(selectedAmountCents) }}</text>
      </view>
      <button class="btn-primary" @tap="goCheckout">去结算</button>
    </view>
  </view>
</template>

<script setup lang="ts">
import MemberLogin from '../../components/MemberLogin.vue'
import { useMemberPage } from '../../utils/memberPage'
import { ref } from 'vue'
import { formatCents } from '@ledgermall/api'
import { miniappApi } from '@/api/uniClient'

type CartItem = Awaited<ReturnType<typeof miniappApi.getCart>>['items'][number]

const items = ref<CartItem[]>([])
const selectedAmountCents = ref(0)
function update(fetchCart: typeof miniappApi.getCart) {
  return async (current: () => boolean) => {
    const cart = await fetchCart()
    if (!current()) return
    items.value = cart.items
    selectedAmountCents.value = cart.selectedSubtotalCents
  }
}
const { signedIn, busy: loading, error, reload, run } = useMemberPage(update(miniappApi.getCart), () => {
  items.value = []
  selectedAmountCents.value = 0
})
function changeQty(skuId: string, qty: number, selected: boolean) {
  void run(update(() => miniappApi.upsertCartItem(skuId, qty, selected)))
}
function removeItem(skuId: string) {
  void run(update(() => miniappApi.removeCartItem(skuId)))
}

function goCheckout() {
  uni.navigateTo({ url: '/pages/checkout/index' })
}


</script>

<style scoped>
.page {
  padding: 24rpx 24rpx 140rpx;
}
.cart-card {
  background: #ffffff;
  border-radius: 16rpx;
  padding: 20rpx;
  margin-bottom: 16rpx;
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16rpx;
}
.info {
  flex: 1;
}
.title {
  display: block;
  font-size: 28rpx;
  font-weight: 500;
  margin-bottom: 8rpx;
}
.price {
  color: #dc2626;
  font-weight: 700;
}
.actions {
  display: flex;
  align-items: center;
  gap: 10rpx;
}
.qty {
  min-width: 40rpx;
  text-align: center;
}
.del-btn {
  color: #dc2626;
}
.footer-bar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  padding: 16rpx 24rpx;
  background: #ffffff;
  border-top: 1px solid #e2e8f0;
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.total-price {
  font-size: 34rpx;
  font-weight: 700;
  color: #dc2626;
}
.btn-primary {
  background: #0f766e;
  color: #ffffff;
}
.empty-tip {
  text-align: center;
  padding: 60rpx 0;
  color: #64748b;
}
</style>
