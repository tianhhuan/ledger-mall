<template>
  <view class="page">
    <view class="header">
      <text class="shop-name">{{ shopName }}</text>
    </view>

    <!-- Published shop layout (Phase G5), rendered in document order -->
    <view v-if="layoutBlocks.length > 0">
      <view v-for="block in layoutBlocks" :key="block.index" class="section">
        <template v-if="block.type === 'CAROUSEL'">
          <swiper class="shop-swiper" circular autoplay>
            <swiper-item v-for="(entry, i) in block.carousel" :key="i" @tap="openTarget(entry.url)">
              <image :src="entry.imageUrl" mode="aspectFill" class="shop-banner" />
              <text class="shop-banner-label">{{ entry.label }}</text>
            </swiper-item>
          </swiper>
        </template>

        <template v-else-if="block.type === 'NAV'">
          <view class="shop-nav">
            <view
              v-for="(entry, i) in block.nav"
              :key="i"
              class="shop-nav-item"
              :data-testid="`mini-shop-nav-${i}`"
              @tap="entry.categoryId ? selectCategory(entry.categoryId) : openTarget(entry.url)"
            >{{ entry.label }}</view>
          </view>
        </template>

        <template v-else-if="block.type === 'SEARCH'">
          <view class="shop-search" @tap="focusSearch">
            <text>🔍 {{ block.title }}</text>
          </view>
        </template>

        <template v-else-if="block.type === 'NOTICE'">
          <text class="section-title">{{ block.title }}</text>
          <view
            v-for="(entry, i) in block.notice"
            :key="i"
            class="shop-row"
            @tap="openTarget(entry.url)"
          >{{ entry.label }} ›</view>
        </template>

        <template v-else-if="block.type === 'PRODUCT'">
          <text class="section-title">{{ block.title }}</text>
          <view class="goods-grid">
            <view
              v-for="entry in block.products"
              :key="entry.spuId"
              class="goods-card"
              @tap="openTarget(`/pages/product/detail?id=${entry.spuId}`)"
            >
              <image v-if="entry.imageUrl" :src="entry.imageUrl" mode="aspectFill" class="goods-img" />
              <view v-else class="goods-img placeholder">商品</view>
              <text class="goods-title">{{ entry.title }}</text>
              <text class="goods-price">¥{{ formatCents(entry.minPriceCents) }}</text>
              <text class="goods-stock">库存 {{ entry.stock }}</text>
            </view>
          </view>
        </template>

        <template v-else-if="block.type === 'COUPON'">
          <text class="section-title">{{ block.title }}</text>
          <view class="shop-nav">
            <view
              v-for="entry in block.coupons"
              :key="entry.templateId"
              class="shop-coupon"
              @tap="openTarget('/pages/member/coupons')"
            >
              <text class="shop-coupon-name">{{ entry.name }}</text>
              <text class="shop-coupon-desc">满 {{ formatCents(entry.thresholdCents) }} 减 {{ formatCents(entry.discountCents) }}</text>
            </view>
          </view>
        </template>

        <template v-else-if="block.type === 'SECKILL'">
          <text class="section-title">{{ block.title }}</text>
          <view
            v-for="entry in block.seckill"
            :key="entry.activityId"
            class="shop-row"
            @tap="openTarget('/pages/seckill/index')"
          >{{ entry.title }}（{{ entry.items }} 款限量抢）›</view>
        </template>
      </view>
    </view>

    <!-- Fallback: undecorated shop keeps the plain shop product list -->
    <view class="section">
      <text class="section-title">{{ shopName }} 商品</text>
      <view v-if="loading" class="empty-tip">加载中...</view>
      <view v-else-if="spus.length === 0" class="empty-tip">本店暂无在售商品</view>
      <view v-else class="goods-grid">
        <view v-for="item in spus" :key="item.id" class="goods-card" @tap="openDetail(item.id)">
          <image v-if="item.mainImageUrl" :src="item.mainImageUrl" mode="aspectFill" class="goods-img" />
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

type ShopSpu = Awaited<ReturnType<typeof miniappApi.listShopSpus>>['items'][number]

interface NavEntry { label: string; url?: string; categoryId?: string }
interface CarouselEntry extends NavEntry { imageUrl: string }
interface ProductEntry { spuId: string; title: string; minPriceCents: number; stock: number; imageUrl?: string }
interface CouponEntry { templateId: string; name: string; thresholdCents: number; discountCents: number }
interface SeckillEntry { activityId: string; title: string; items: number }
interface ShopBlock {
  index: number
  type: string
  title: string
  nav?: NavEntry[]
  carousel?: CarouselEntry[]
  products?: ProductEntry[]
  coupons?: CouponEntry[]
  seckill?: SeckillEntry[]
  notice?: NavEntry[]
}

function openDetail(spuId: string) {
  uni.navigateTo({ url: `/pages/product/detail?id=${encodeURIComponent(spuId)}` })
}

function openTarget(url: string | undefined) {
  if (!url) return
  uni.navigateTo({ url })
}

function focusSearch() {
  uni.redirectTo({ url: `/pages/discover/index?merchantId=${merchantId}` })
}

let merchantId = ''
const shopName = ref('店铺')
const loading = ref(false)
const spus = ref<ShopSpu[]>([])
const layoutBlocks = ref<ShopBlock[]>([])

function targetUrl(item: { target?: string; targetId?: string; label?: string }, fallbackKeyword?: string): string | undefined {
  const target = item.target ?? 'SEARCH'
  const id = item.targetId
  switch (target) {
    case 'PRODUCT': return id ? `/pages/product/detail?id=${id}` : undefined
    case 'ARTICLE': return id ? `/pages/articles/index?id=${id}&kind=ARTICLE` : undefined
    case 'COUPON': return '/pages/member/coupons'
    case 'SECKILL': return '/pages/seckill/index'
    case 'CATEGORY': return undefined
    default: return `/pages/discover/index?merchantId=${merchantId}${fallbackKeyword ? `&keyword=${encodeURIComponent(fallbackKeyword)}` : ''}`
  }
}

function selectCategory(categoryId: string) {
  uni.redirectTo({ url: `/pages/shop/index?merchantId=${merchantId}&categoryId=${categoryId}` })
}

async function resolveLayoutBlocks(): Promise<ShopBlock[]> {
  let layout
  try {
    layout = await miniappApi.getShopHomeLayout(merchantId)
  } catch {
    return []
  }
  if (!layout || layout.version === 0 || !layout.document) return []
  const images = layout.images ?? {}
  const results: (ShopBlock | undefined)[] = []
  await Promise.all((layout.document.components ?? []).map(async (component, index) => {
    try {
      const items = component.items ?? []
      if (component.type === 'SEARCH') {
        results[index] = { index, type: 'SEARCH', title: component.title }
        return
      }
      if (component.type === 'NAV' || component.type === 'CAROUSEL') {
        const entries: CarouselEntry[] = []
        for (const item of items) {
          if (item.target === 'CATEGORY') {
            if (item.targetId) entries.push({ label: item.label, categoryId: item.targetId, imageUrl: item.assetId ? images[item.assetId] ?? '' : '' })
            continue
          }
          const url = targetUrl(item, item.label)
          const imageUrl = item.assetId ? images[item.assetId] : undefined
          if (component.type === 'CAROUSEL' && (!url || !imageUrl)) continue
          if (url || item.targetId) entries.push({ label: item.label, url, imageUrl: imageUrl ?? '' })
        }
        if (entries.length > 0) {
          results[index] = component.type === 'NAV'
            ? { index, type: 'NAV', title: component.title, nav: entries }
            : { index, type: 'CAROUSEL', title: component.title, carousel: entries }
        }
        return
      }
      if (component.type === 'NOTICE') {
        const notice: NavEntry[] = []
        for (const item of items) {
          const url = targetUrl(item, item.label)
          if (!url || !item.targetId) continue
          try {
            const article = await miniappApi.getArticle(item.targetId)
            notice.push({ label: article.title, url })
          } catch {
            // unpublished article -> skip
          }
        }
        if (notice.length > 0) results[index] = { index, type: 'NOTICE', title: component.title, notice }
        return
      }
      if (component.type === 'PRODUCT') {
        const products: ProductEntry[] = []
        for (const item of items) {
          if (!item.targetId) continue
          try {
            const detail = await miniappApi.getSpuDetail(item.targetId)
            if (String(detail.spu.merchantId) !== merchantId) continue
            const stock = (detail.skus ?? []).reduce((sum, sku) => sum + (sku.availableQty ?? 0), 0)
            if (stock <= 0) continue
            products.push({
              spuId: detail.spu.id,
              title: detail.spu.title,
              minPriceCents: detail.spu.minPriceCents,
              stock,
              imageUrl: detail.spu.mainImageUrl ?? undefined,
            })
          } catch {
            // off-shelf or foreign product -> skip
          }
        }
        if (products.length > 0) results[index] = { index, type: 'PRODUCT', title: component.title, products }
        return
      }
      if (component.type === 'COUPON') {
        const coupons: CouponEntry[] = []
        let templates: Awaited<ReturnType<typeof miniappApi.templates>>['items'] = []
        try {
          templates = (await miniappApi.templates(1)).items.filter((t) => String(t.merchantId) === merchantId)
        } catch {
          templates = []
        }
        for (const item of items) {
          if (!item.targetId) continue
          const template = templates.find((t) => t.id === item.targetId)
          if (!template || template.status !== 'ACTIVE' || template.issuedQty >= template.totalQuota) continue
          coupons.push({
            templateId: template.id,
            name: template.name,
            thresholdCents: template.thresholdCents,
            discountCents: template.discountValue,
          })
        }
        if (coupons.length > 0) results[index] = { index, type: 'COUPON', title: component.title, coupons }
        return
      }
      if (component.type === 'SECKILL') {
        const seckill: SeckillEntry[] = []
        for (const item of items) {
          if (!item.targetId) continue
          try {
            const detail = await miniappApi.getSeckillActivity(item.targetId)
            if (String(detail.activity.merchantId) !== merchantId) continue
            if (detail.items.length === 0) continue
            seckill.push({ activityId: detail.activity.id, title: detail.activity.title, items: detail.items.length })
          } catch {
            // finished or foreign activity -> skip
          }
        }
        if (seckill.length > 0) results[index] = { index, type: 'SECKILL', title: component.title, seckill }
        return
      }
    } catch (e) {
      // single component failure never breaks the shop page
    }
  }))
  return results.filter((block): block is ShopBlock => Boolean(block))
}

async function loadShop() {
  loading.value = true
  try {
    try {
      const shop = await miniappApi.getShop(merchantId)
      shopName.value = shop.merchantName ?? shopName.value
    } catch {
      // keep default name if shop detail is unavailable
    }
    layoutBlocks.value = await resolveLayoutBlocks()
    const spuRes = await miniappApi.listShopSpus(merchantId, { page: 1, pageSize: 20 })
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

onLoad((query) => {
  merchantId = typeof query?.merchantId === 'string' ? query.merchantId : ''
  void loadShop()
})
</script>

<style scoped>
.page {
  padding: 24rpx;
}
.header {
  margin-bottom: 24rpx;
}
.shop-name {
  font-size: 34rpx;
  font-weight: 700;
  color: #0f766e;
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
.shop-swiper {
  height: 300rpx;
  border-radius: 16rpx;
  overflow: hidden;
}
.shop-banner {
  width: 100%;
  height: 100%;
}
.shop-banner-label {
  position: absolute;
  left: 16rpx;
  bottom: 16rpx;
  background: rgba(255, 255, 255, 0.92);
  border-radius: 999rpx;
  padding: 6rpx 20rpx;
  font-size: 24rpx;
}
.shop-nav {
  display: flex;
  flex-wrap: wrap;
  gap: 16rpx;
}
.shop-nav-item {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 16rpx;
  padding: 16rpx 28rpx;
  font-size: 26rpx;
}
.shop-search {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 999rpx;
  padding: 16rpx 28rpx;
  font-size: 26rpx;
  color: #64748b;
}
.shop-row {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 12rpx;
  padding: 16rpx 20rpx;
  font-size: 26rpx;
  margin-bottom: 12rpx;
}
.shop-coupon {
  background: #fef2f2;
  border: 1px solid #fecaca;
  border-radius: 16rpx;
  padding: 16rpx 24rpx;
}
.shop-coupon-name {
  display: block;
  font-size: 26rpx;
  font-weight: 600;
}
.shop-coupon-desc {
  font-size: 22rpx;
  color: #64748b;
}
.goods-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 16rpx;
}
.goods-card {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 16rpx;
  overflow: hidden;
  padding-bottom: 12rpx;
}
.goods-img {
  width: 100%;
  height: 240rpx;
}
.goods-img.placeholder {
  display: flex;
  align-items: center;
  justify-content: center;
  background: #f1f5f9;
  color: #94a3b8;
}
.goods-title {
  display: block;
  padding: 8rpx 12rpx 0;
  font-size: 26rpx;
}
.goods-price {
  display: block;
  padding: 4rpx 12rpx 0;
  color: #dc2626;
  font-size: 28rpx;
  font-weight: 600;
}
.goods-stock {
  display: block;
  padding: 0 12rpx;
  font-size: 20rpx;
  color: #64748b;
}
.empty-tip {
  text-align: center;
  color: #64748b;
  padding: 32rpx 0;
}
</style>
