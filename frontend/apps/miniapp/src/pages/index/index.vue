<template>
  <view class="page">
    <view class="header">
      <text class="brand">LedgerMall</text>
      <view class="search-input" @tap="discover">浏览分类 · 搜索商品</view>
    </view>

    <view class="section" style="display:flex;justify-content:space-around">
      <navigator url="/pages/articles/index?kind=NOTICE">商城公告</navigator>
      <navigator url="/pages/articles/index?kind=ARTICLE">精选文章</navigator>
      <navigator url="/pages/articles/index?kind=HELP">帮助中心</navigator>
    </view>
    <view v-if="slots.length > 0" class="section">
      <text class="section-title">精选运营位</text>
      <scroll-view scroll-x class="slot-scroll">
        <view v-for="slot in slots" :key="slot.id" class="slot-card" @tap="openSlot(slot)">
          <image v-if="slot.imageUrl" :src="slot.imageUrl" mode="aspectFill" class="slot-img" />
          <text class="slot-title">{{ slot.title }}</text>
        </view>
      </scroll-view>
    </view>

    <view class="section">
      <text class="section-title">推荐商品</text>
      <view v-if="loading" class="empty-tip">加载中...</view>
      <view v-else-if="spus.length === 0" class="empty-tip">暂无推荐商品</view>
      <view v-else class="goods-grid">
        <view v-for="item in spus" :key="item.id" class="goods-card" @tap="openDetail(item.id)">
          <image
            v-if="item.mainImageUrl"
            :src="item.mainImageUrl"
            mode="aspectFill"
            class="goods-img"
          />
          <view v-else class="goods-img placeholder">商品</view>
          <text class="goods-title">{{ item.title }}</text>
          <text class="goods-price">¥{{ formatCents(item.minPriceCents ?? 0) }}</text>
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

type OpsSlot = Awaited<ReturnType<typeof miniappApi.listOpsSlots>>['items'][number]
type SpuItem = Awaited<ReturnType<typeof miniappApi.listSpus>>['items'][number]

function discover() {
  uni.navigateTo({ url: '/pages/discover/index' })
}
const loading = ref(false)
const slots = ref<OpsSlot[]>([])
const spus = ref<SpuItem[]>([])

async function loadHome() {
  loading.value = true
  try {
    const [slotRes, spuRes] = await Promise.all([
      miniappApi.listOpsSlots().catch(() => ({ items: [] as OpsSlot[] })),
      miniappApi.listSpus({ page: 1, pageSize: 20 }),
    ])
    slots.value = slotRes.items.filter(slot => slot.slotType !== 'HOT_SEARCH')
    spus.value = spuRes.items ?? []
  } catch (err) {
    uni.showToast({
      title: err instanceof Error ? err.message : '加载失败',
      icon: 'none',
    })
  } finally {
    loading.value = false
  }
}

function openDetail(spuId: string) {
  uni.navigateTo({ url: `/pages/product/detail?id=${encodeURIComponent(spuId)}` })
}

function openSlot(slot: OpsSlot) {
  if (slot.spuId) {
    openDetail(slot.spuId)
  }
}

onLoad(() => {
  void loadHome()
})
</script>

<style scoped>
.page {
  padding: 24rpx;
}
.header {
  display: flex;
  align-items: center;
  gap: 16rpx;
  margin-bottom: 24rpx;
}
.brand {
  font-size: 34rpx;
  font-weight: 700;
  color: #0f766e;
}
.search-input {
  flex: 1;
  background: #ffffff;
  border-radius: 999rpx;
  padding: 12rpx 24rpx;
  font-size: 26rpx;
  border: 1px solid #e2e8f0;
}
.section {
  margin-bottom: 28rpx;
}
.section-title {
  display: block;
  font-size: 30rpx;
  font-weight: 600;
  margin-bottom: 16rpx;
}
.slot-scroll {
  white-space: nowrap;
}
.slot-card {
  display: inline-flex;
  flex-direction: column;
  width: 260rpx;
  margin-right: 16rpx;
  background: #ffffff;
  border-radius: 16rpx;
  overflow: hidden;
  border: 1px solid #e2e8f0;
}
.slot-img {
  width: 260rpx;
  height: 150rpx;
}
.slot-title {
  padding: 12rpx;
  font-size: 24rpx;
}
.goods-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 16rpx;
}
.goods-card {
  background: #ffffff;
  border-radius: 16rpx;
  overflow: hidden;
  border: 1px solid #e2e8f0;
  padding-bottom: 16rpx;
}
.goods-img {
  width: 100%;
  height: 280rpx;
  background: #e2e8f0;
}
.placeholder {
  display: flex;
  align-items: center;
  justify-content: center;
  color: #64748b;
}
.goods-title {
  display: block;
  padding: 12rpx 16rpx 6rpx;
  font-size: 26rpx;
  font-weight: 500;
}
.goods-price {
  display: block;
  padding: 0 16rpx;
  font-size: 28rpx;
  font-weight: 700;
  color: #dc2626;
}
.empty-tip {
  text-align: center;
  color: #64748b;
  padding: 40rpx 0;
}
</style>
