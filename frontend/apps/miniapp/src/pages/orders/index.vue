<template>
  <view class="page">
    <MemberLogin v-if="!signedIn" @ready="reload" />
    <view v-else-if="loading" class="empty-tip">加载中...</view>
    <view v-else-if="error" class="empty-tip" @tap="reload">{{ error }} · 重试</view>
    <view v-else-if="orders.length === 0" class="empty-tip">暂无订单</view>
    <view v-else class="list">
      <view
        v-for="order in orders"
        :key="order.orderNo"
        class="order-card"
        @tap="openDetail(order.orderNo)"
      >
        <view class="row-top">
          <text class="order-no">{{ order.orderNo }}</text>
          <text class="status">{{ order.status }}</text>
        </view>
        <view class="row-mid">
          <text class="time">{{ formatUtcDateTime(order.createdAt) }}</text>
          <text class="price">{{ formatCents(order.payableAmountCents) }}</text>
        </view>
        <view v-if="order.status === 'SHIPPED'" class="row-actions" @tap.stop>
          <button size="mini" class="btn-primary" @tap="confirmReceipt(order.orderNo)">
            确认收货
          </button>
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import MemberLogin from '../../components/MemberLogin.vue'
import { useMemberPage } from '../../utils/memberPage'
import { ref } from 'vue'
import { formatCents, formatUtcDateTime } from '@ledgermall/api'
import { miniappApi } from '@/api/uniClient'

type OrderSummary = Awaited<ReturnType<typeof miniappApi.listOrders>>['items'][number]

const orders = ref<OrderSummary[]>([])
async function loadOrders(current: () => boolean) {
  const res = await miniappApi.listOrders({ page: 1, pageSize: 20 })
  if (current()) orders.value = res.items
}
const { signedIn, busy: loading, error, reload, run } = useMemberPage(loadOrders, () => { orders.value = [] })

function openDetail(orderNo: string) {
  uni.navigateTo({ url: `/pages/orders/detail?orderNo=${encodeURIComponent(orderNo)}` })
}

function confirmReceipt(orderNo: string) {
  void run(async current => {
    await miniappApi.completeOrder(orderNo)
    if (!current()) return
    uni.showToast({ title: '已确认收货', icon: 'success' })
    await loadOrders(current)
  })
}
</script>

<style scoped>
.page {
  padding: 24rpx;
}
.order-card {
  background: #ffffff;
  border-radius: 16rpx;
  padding: 20rpx;
  margin-bottom: 16rpx;
}
.row-top,
.row-mid {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 10rpx;
}
.order-no {
  font-weight: 600;
}
.status {
  color: #0f766e;
  font-size: 24rpx;
}
.time {
  color: #64748b;
  font-size: 24rpx;
}
.price {
  color: #dc2626;
  font-weight: 700;
}
.row-actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 8rpx;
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
