<template>
  <view class="page">
    <view v-if="loading" class="empty-tip">加载中...</view>
    <template v-else-if="detail">
      <view class="card">
        <text class="status">{{ detail.order.status }}</text>
        <text class="meta">订单号：{{ detail.order.orderNo }}</text>
        <text class="meta">下单时间：{{ formatUtcDateTime(detail.order.createdAt) }}</text>
        <text class="meta">
          收件人：{{ detail.order.receiverName }} {{ detail.order.receiverMobile }}
        </text>
        <text class="meta">地址：{{ detail.order.receiverAddress }}</text>
      </view>

      <view class="card">
        <text class="section-title">商品明细</text>
        <view v-for="item in detail.items" :key="item.id" class="item-row">
          <text class="item-title">{{ item.spuTitle }} ({{ item.skuName }}) x{{ item.quantity }}</text>
          <text class="item-price">¥{{ formatCents(item.payableAmountCents) }}</text>
        </view>
        <view class="total-row">
          <text>实付金额</text>
          <text class="price">¥{{ formatCents(detail.order.payableAmountCents) }}</text>
        </view>
      </view>

      <view v-if="detail.order.status === 'SHIPPED'" class="footer-bar">
        <button class="btn-primary" @tap="confirmReceipt">确认收货</button>
      </view>
    </template>
  </view>
</template>

<script setup lang="ts">
import { onLoad } from '@dcloudio/uni-app'
import { ref } from 'vue'
import { formatCents, formatUtcDateTime } from '@ledgermall/api'
import { miniappApi } from '@/api/uniClient'

type OrderDetail = Awaited<ReturnType<typeof miniappApi.getOrderDetail>>

const loading = ref(false)
const orderNo = ref('')
const detail = ref<OrderDetail | null>(null)

async function loadDetail() {
  if (!orderNo.value) return
  loading.value = true
  try {
    detail.value = await miniappApi.getOrderDetail(orderNo.value)
  } catch (err) {
    uni.showToast({
      title: err instanceof Error ? err.message : '订单加载失败',
      icon: 'none',
    })
  } finally {
    loading.value = false
  }
}

async function confirmReceipt() {
  if (!orderNo.value) return
  try {
    await miniappApi.completeOrder(orderNo.value)
    uni.showToast({ title: '已确认收货', icon: 'success' })
    await loadDetail()
  } catch (err) {
    uni.showToast({
      title: err instanceof Error ? err.message : '确认收货失败',
      icon: 'none',
    })
  }
}

onLoad((query) => {
  if (query?.orderNo) {
    orderNo.value = decodeURIComponent(String(query.orderNo))
    void loadDetail()
  }
})
</script>

<style scoped>
.page {
  padding: 24rpx 24rpx 140rpx;
}
.card {
  background: #ffffff;
  border-radius: 16rpx;
  padding: 24rpx;
  margin-bottom: 20rpx;
}
.status {
  display: block;
  font-size: 34rpx;
  font-weight: 700;
  color: #0f766e;
  margin-bottom: 12rpx;
}
.meta {
  display: block;
  color: #475569;
  font-size: 26rpx;
  margin-bottom: 6rpx;
}
.section-title {
  display: block;
  font-weight: 600;
  margin-bottom: 14rpx;
}
.item-row,
.total-row {
  display: flex;
  justify-content: space-between;
  margin-bottom: 10rpx;
}
.total-row {
  border-top: 1px solid #e2e8f0;
  padding-top: 12rpx;
  font-weight: 700;
}
.price {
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
