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
        <text class="price">¥{{ formatCents(selectedSku?.salePriceCents ?? detail.spu.minPriceCents ?? 0) }}</text>
        <text class="title">{{ detail.spu.title }}</text>
        <text v-if="detail.spu.subtitle" class="subtitle">{{ detail.spu.subtitle }}</text>
      </view>

      <view class="card">
        <text class="label">选择规格</text>
        <view class="sku-list">
          <view
            v-for="sku in detail.skus"
            :key="sku.id"
            class="sku-chip"
            :class="{ active: selectedSkuId === sku.id }"
            @tap="selectedSkuId = sku.id"
          >
            <text>{{ sku.skuName }} (¥{{ formatCents(sku.salePriceCents) }})</text>
          </view>
        </view>
        <view class="qty-row">
          <text class="label">购买数量</text>
          <view class="stepper">
            <button size="mini" @tap="quantity = Math.max(1, quantity - 1)">-</button>
            <text class="qty-val">{{ quantity }}</text>
            <button size="mini" @tap="quantity += 1">+</button>
          </view>
        </view>
      </view>

      <view class="footer-bar">
        <button class="btn-secondary" @tap="addToCart">加入购物车</button>
        <button class="btn-primary" @tap="buyNow">立即购买</button>
      </view>
    </template>
  </view>
</template>

<script setup lang="ts">
import { onLoad } from '@dcloudio/uni-app'
import { computed, ref } from 'vue'
import { formatCents } from '@ledgermall/api'
import { miniappApi } from '@/api/uniClient'

type SpuDetail = Awaited<ReturnType<typeof miniappApi.getSpuDetail>>
type SkuItem = SpuDetail['skus'][number]

const loading = ref(false)
const detail = ref<SpuDetail | null>(null)
const selectedSkuId = ref<string>('')
const quantity = ref(1)

const selectedSku = computed<SkuItem | null>(
  () =>
    detail.value?.skus.find((sku) => sku.id === selectedSkuId.value) ??
    detail.value?.skus[0] ??
    null,
)

async function loadDetail(spuId: string) {
  loading.value = true
  try {
    const res = await miniappApi.getSpuDetail(spuId)
    detail.value = res
    if (res.skus.length > 0) {
      selectedSkuId.value = res.skus[0].id
    }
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
  if (!selectedSku.value) return
  try {
    await miniappApi.upsertCartItem(selectedSku.value.id, quantity.value, true)
    uni.showToast({ title: '已加入购物车', icon: 'success' })
  } catch (err) {
    uni.showToast({
      title: err instanceof Error ? err.message : '加购失败',
      icon: 'none',
    })
  }
}

function buyNow() {
  if (!selectedSku.value) return
  uni.navigateTo({
    url: `/pages/checkout/index?skuId=${selectedSku.value.id}&quantity=${quantity.value}`,
  })
}

onLoad((query) => {
  const id = typeof query?.id === 'string' ? query.id.trim() : ''
  if (id) {
    void loadDetail(id)
  }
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
</style>
