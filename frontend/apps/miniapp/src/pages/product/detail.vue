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
import { onLoad } from '@dcloudio/uni-app'
import { computed, ref } from 'vue'
import { ApiError, formatCents } from '@ledgermall/api'
import { miniappApi } from '../../api/uniClient'
import MemberLogin from '../../components/MemberLogin.vue'
import { useMemberPage } from '../../utils/memberPage'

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

const selectedSku = computed<SkuItem | null>(
  () =>
    detail.value?.skus.find((sku) => sku.id === selectedSkuId.value) ??
    null,
)

function available(sku: SkuItem) {
  return sku.status === 'ACTIVE' && sku.availableQty > 0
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
    selectedSkuId.value = res.skus.find(available)?.id ?? ''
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

onLoad((query) => {
  const id = typeof query?.id === 'string' ? query.id.trim() : ''
  productId.value = id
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
</style>
