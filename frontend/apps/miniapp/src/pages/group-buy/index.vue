<template>
  <view class="page">
    <view class="header">
      <text class="title">拼团专区</text>
      <navigator url="/pages/group-buy/mine" class="mine-link">我的拼团 ›</navigator>
    </view>
    <view v-if="loading" class="empty-tip">加载中...</view>
    <view v-else-if="activities.length === 0" class="empty-tip">暂无进行中的拼团活动</view>
    <view v-for="detail in activities" :key="detail.activity.id" class="activity">
      <view class="activity-head">
        <text class="activity-title">{{ detail.activity.title }}</text>
        <text class="activity-time">至 {{ formatTime(detail.activity.endAt) }}</text>
      </view>
      <view class="goods-grid">
        <view
          v-for="item in detail.items"
          :key="item.id"
          class="group-card"
          :data-testid="`mini-group-item-${item.skuId}`"
          @tap="openProduct(item.spuId, item.skuId)"
        >
          <text class="group-title">{{ item.spuTitle || '拼团商品' }}</text>
          <text class="group-sku">{{ item.skuName || '' }}</text>
          <text class="group-price">{{ formatCents(item.groupPriceCents) }}</text>
          <text class="group-stock">{{ item.groupSize }}人团 · 剩余{{ item.remainingStock }}份</text>
        </view>
      </view>
    </view>
  </view>
</template>
<script setup lang="ts">
import { onLoad } from '@dcloudio/uni-app'
import { ref } from 'vue'
import { formatCents } from '@ledgermall/api'
import { miniappApi } from '@/api/uniClient'

type GroupBuyDetail = Awaited<ReturnType<typeof miniappApi.listStoreGroupBuyActivities>>['items'][number]

const loading = ref(false)
const activities = ref<GroupBuyDetail[]>([])

function formatTime(iso: string): string {
  return iso.replace('T', ' ').slice(0, 16)
}

function openProduct(spuId: string, skuId: string) {
  uni.navigateTo({
    url: `/pages/product/detail?id=${encodeURIComponent(spuId)}&groupBuySkuId=${encodeURIComponent(skuId)}`,
  })
}

async function loadActivities() {
  loading.value = true
  try {
    const res = await miniappApi.listStoreGroupBuyActivities()
    activities.value = res.items.filter((detail) => detail.items.length > 0)
  } catch (err) {
    uni.showToast({ title: err instanceof Error ? err.message : '加载失败', icon: 'none' })
  } finally {
    loading.value = false
  }
}

onLoad(() => {
  void loadActivities()
})
</script>
<style scoped>
.page { padding: 24rpx; }
.header { display: flex; align-items: center; justify-content: space-between; margin-bottom: 24rpx; }
.title { font-size: 34rpx; font-weight: 700; color: #0f766e; }
.mine-link { font-size: 24rpx; color: #0f766e; }
.activity { margin-bottom: 28rpx; }
.activity-head { display: flex; justify-content: space-between; align-items: baseline; margin-bottom: 12rpx; }
.activity-title { font-size: 30rpx; font-weight: 600; }
.activity-time { font-size: 22rpx; color: #64748b; }
.goods-grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 16rpx; }
.group-card { background: #fff; border: 1px solid #fecaca; border-radius: 16rpx; padding: 20rpx; }
.group-title { display: block; font-size: 26rpx; font-weight: 500; }
.group-sku { display: block; font-size: 22rpx; color: #64748b; margin-top: 4rpx; }
.group-price { display: block; color: #dc2626; font-size: 30rpx; font-weight: 700; margin: 8rpx 0; }
.group-stock { font-size: 22rpx; color: #64748b; }
.empty-tip { text-align: center; color: #64748b; padding: 48rpx 0; }
</style>
