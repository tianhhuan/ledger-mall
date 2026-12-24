<template>
  <view class="page">
    <view class="header">
      <text class="title">限时秒杀</text>
    </view>
    <view v-if="loading" class="empty-tip">加载中...</view>
    <view v-else-if="activities.length === 0" class="empty-tip">暂无进行中的秒杀活动</view>
    <view v-for="activity in activities" :key="activity.activity.id" class="activity">
      <view class="activity-head">
        <text class="activity-title">{{ activity.activity.title }}</text>
        <text class="activity-time">至 {{ formatTime(activity.activity.endAt) }}</text>
      </view>
      <view class="goods-grid">
        <view
          v-for="item in activity.items"
          :key="item.id"
          class="seckill-card"
          @tap="openDetail(item.spuId)"
        >
          <text class="seckill-title">{{ item.spuTitle || '秒杀商品' }}</text>
          <text class="seckill-price">¥{{ formatCents(item.seckillPriceCents) }}</text>
          <text class="seckill-stock">仅剩 {{ item.remainingStock }} 件</text>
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

type SeckillDetail = Awaited<ReturnType<typeof miniappApi.listSeckillActivities>>['items'][number]

const loading = ref(false)
const activities = ref<SeckillDetail[]>([])

function formatTime(iso: string): string {
  return iso.replace('T', ' ').slice(0, 16)
}

function openDetail(spuId: string) {
  uni.navigateTo({ url: `/pages/product/detail?id=${encodeURIComponent(spuId)}` })
}

async function loadActivities() {
  loading.value = true
  try {
    const res = await miniappApi.listSeckillActivities()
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
.header { margin-bottom: 24rpx; }
.title { font-size: 34rpx; font-weight: 700; color: #0f766e; }
.activity { margin-bottom: 28rpx; }
.activity-head { display: flex; justify-content: space-between; align-items: baseline; margin-bottom: 12rpx; }
.activity-title { font-size: 30rpx; font-weight: 600; }
.activity-time { font-size: 22rpx; color: #64748b; }
.goods-grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 16rpx; }
.seckill-card { background: #fff; border: 1px solid #fecaca; border-radius: 16rpx; padding: 20rpx; }
.seckill-title { display: block; font-size: 26rpx; font-weight: 500; }
.seckill-price { display: block; color: #dc2626; font-size: 30rpx; font-weight: 700; margin: 8rpx 0; }
.seckill-stock { font-size: 22rpx; color: #64748b; }
.empty-tip { text-align: center; color: #64748b; padding: 48rpx 0; }
</style>
