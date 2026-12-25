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
    <view class="section" style="display:flex;justify-content:space-around">
      <navigator url="/pages/group-buy/index" data-testid="mini-home-group-buy-link">拼团专区</navigator>
      <navigator url="/pages/group-buy/mine">我的拼团</navigator>
    </view>

    <!-- Published home layout (Phase G3/G4), rendered in document order -->
    <view v-if="layoutBlocks.length > 0">
      <view v-for="block in layoutBlocks" :key="block.index" class="section">
        <!-- CAROUSEL -->
        <template v-if="block.type === 'CAROUSEL'">
          <swiper class="layout-swiper" circular autoplay :data-testid="`mini-layout-carousel`">
            <swiper-item v-for="(entry, i) in block.carousel" :key="i" @tap="openTarget(entry.url)">
              <image :src="entry.imageUrl" mode="aspectFill" class="layout-banner" />
              <text class="layout-banner-label">{{ entry.label }}</text>
            </swiper-item>
          </swiper>
        </template>

        <!-- NAV -->
        <template v-else-if="block.type === 'NAV'">
          <text class="section-title">{{ block.title }}</text>
          <view class="layout-nav">
            <view
              v-for="(entry, i) in block.nav"
              :key="i"
              class="layout-nav-item"
              :data-testid="`mini-layout-nav-${i}`"
              @tap="openTarget(entry.url)"
            >{{ entry.label }}</view>
          </view>
        </template>

        <!-- SEARCH -->
        <template v-else-if="block.type === 'SEARCH'">
          <view class="layout-search" :data-testid="`mini-layout-search`" @tap="discover">
            <text>🔍 {{ block.title }}</text>
          </view>
        </template>

        <!-- NOTICE -->
        <template v-else-if="block.type === 'NOTICE'">
          <text class="section-title">{{ block.title }}</text>
          <view
            v-for="(entry, i) in block.notice"
            :key="i"
            class="layout-row"
            @tap="openTarget(entry.url)"
          >{{ entry.label }} ›</view>
        </template>

        <!-- PRODUCT (live price & stock) -->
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

        <!-- COUPON -->
        <template v-else-if="block.type === 'COUPON'">
          <text class="section-title">{{ block.title }}</text>
          <view class="layout-nav">
            <view
              v-for="entry in block.coupons"
              :key="entry.templateId"
              class="layout-coupon"
              @tap="openTarget('/pages/member/coupons')"
            >
              <text class="layout-coupon-name">{{ entry.name }}</text>
              <text class="layout-coupon-desc">满 {{ formatCents(entry.thresholdCents) }} 减 {{ formatCents(entry.discountCents) }}</text>
            </view>
          </view>
        </template>

        <!-- SECKILL -->
        <template v-else-if="block.type === 'SECKILL'">
          <text class="section-title">{{ block.title }}</text>
          <view
            v-for="entry in block.seckill"
            :key="entry.activityId"
            class="layout-row"
            data-testid="mini-layout-seckill"
            @tap="openTarget('/pages/seckill/index')"
          >{{ entry.title }}（{{ entry.items }} 款限量抢）›</view>
        </template>
      </view>
    </view>

    <!-- Legacy ops/slots fallback when no layout is published -->
    <view v-if="layoutBlocks.length === 0 && slots.length > 0" class="section">
      <text class="section-title">精选运营位</text>
      <scroll-view scroll-x class="slot-scroll">
        <view v-for="slot in slots" :key="slot.id" class="slot-card" @tap="openSlot(slot)">
          <image v-if="slot.imageUrl" :src="slot.imageUrl" mode="aspectFill" class="slot-img" />
          <text class="slot-title">{{ slot.title }}</text>
        </view>
      </scroll-view>
    </view>

    <view v-if="layoutBlocks.length === 0" class="section">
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

interface NavEntry { label: string; url: string }
interface CarouselEntry extends NavEntry { imageUrl: string }
interface ProductEntry { spuId: string; title: string; minPriceCents: number; stock: number; imageUrl?: string }
interface CouponEntry { templateId: string; name: string; thresholdCents: number; discountCents: number }
interface SeckillEntry { activityId: string; title: string; items: number }
interface LayoutBlock {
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

function discover() {
  uni.navigateTo({ url: '/pages/discover/index' })
}

function openDetail(spuId: string) {
  uni.navigateTo({ url: `/pages/product/detail?id=${encodeURIComponent(spuId)}` })
}

function openTarget(url: string | undefined) {
  if (!url) return
  uni.navigateTo({ url })
}

function targetUrl(item: { target?: string; targetId?: string; label?: string }, fallbackKeyword?: string): string | undefined {
  const target = item.target ?? 'SEARCH'
  const id = item.targetId
  switch (target) {
    case 'PRODUCT': return id ? `/pages/product/detail?id=${id}` : undefined
    case 'ARTICLE': return id ? `/pages/articles/index?id=${id}&kind=ARTICLE` : undefined
    case 'CATEGORY': return `/pages/discover/index${id ? `?categoryId=${id}` : ''}`
    case 'COUPON': return '/pages/member/coupons'
    case 'SECKILL': return '/pages/seckill/index'
    default: return `/pages/discover/index${fallbackKeyword ? `?keyword=${encodeURIComponent(fallbackKeyword)}` : ''}`
  }
}

const loading = ref(false)
const slots = ref<OpsSlot[]>([])
const spus = ref<SpuItem[]>([])
const layoutBlocks = ref<LayoutBlock[]>([])

async function resolveLayoutBlocks(): Promise<LayoutBlock[]> {
  let layout
  try {
    layout = await miniappApi.getHomeLayout()
  } catch {
    return []
  }
  if (!layout || layout.version === 0 || !layout.document) return []
  const images = layout.images ?? {}
  const document = layout.document
  const results: (LayoutBlock | undefined)[] = []
  await Promise.all((document.components ?? []).map(async (component, index) => {
    try {
      const items = component.items ?? []
      if (component.type === 'SEARCH') {
        results[index] = { index, type: 'SEARCH', title: component.title }
        return
      }
      if (component.type === 'NAV') {
        const nav: NavEntry[] = []
        for (const item of items) {
          const url = targetUrl(item, item.label)
          if (url) nav.push({ label: item.label, url })
        }
        if (nav.length > 0) results[index] = { index, type: 'NAV', title: component.title, nav }
        return
      }
      if (component.type === 'CAROUSEL') {
        const carousel: CarouselEntry[] = []
        for (const item of items) {
          const url = targetUrl(item, item.label)
          const imageUrl = item.assetId ? images[item.assetId] : undefined
          if (url && imageUrl) carousel.push({ label: item.label, url, imageUrl })
        }
        if (carousel.length > 0) results[index] = { index, type: 'CAROUSEL', title: component.title, carousel }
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
            // off-shelf product -> skip
          }
        }
        if (products.length > 0) results[index] = { index, type: 'PRODUCT', title: component.title, products }
        return
      }
      if (component.type === 'COUPON') {
        const coupons: CouponEntry[] = []
        let templates: Awaited<ReturnType<typeof miniappApi.templates>>['items'] = []
        try {
          templates = (await miniappApi.templates(1)).items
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
            if (detail.items.length === 0) continue
            seckill.push({ activityId: detail.activity.id, title: detail.activity.title, items: detail.items.length })
          } catch {
            // finished activity -> skip
          }
        }
        if (seckill.length > 0) results[index] = { index, type: 'SECKILL', title: component.title, seckill }
        return
      }
    } catch {
      // single component failure never breaks the home page
    }
  }))
  return results.filter((block): block is LayoutBlock => Boolean(block))
}

async function loadHome() {
  loading.value = true
  try {
    layoutBlocks.value = await resolveLayoutBlocks()
    if (layoutBlocks.value.length > 0) {
      slots.value = []
      spus.value = []
      return
    }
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

function openSlot(slot: OpsSlot) {
  if (slot.spuId) {
    openDetail(slot.spuId)
  }
}

onLoad((query) => {
  const keyword = typeof query?.keyword === 'string' ? query.keyword : ''
  const categoryId = typeof query?.categoryId === 'string' ? query.categoryId : ''
  void loadHome().then(() => {
    if (keyword || categoryId) {
      const params = [
        keyword ? `keyword=${encodeURIComponent(keyword)}` : '',
        categoryId ? `categoryId=${categoryId}` : '',
      ].filter(Boolean).join('&')
      uni.redirectTo({ url: `/pages/discover/index?${params}` })
    }
  })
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
.layout-swiper {
  height: 300rpx;
  border-radius: 16rpx;
  overflow: hidden;
}
.layout-banner {
  width: 100%;
  height: 100%;
}
.layout-banner-label {
  position: absolute;
  left: 16rpx;
  bottom: 16rpx;
  background: rgba(255, 255, 255, 0.92);
  border-radius: 999rpx;
  padding: 6rpx 20rpx;
  font-size: 24rpx;
}
.layout-nav {
  display: flex;
  flex-wrap: wrap;
  gap: 16rpx;
}
.layout-nav-item {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 16rpx;
  padding: 16rpx 28rpx;
  font-size: 26rpx;
}
.layout-search {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 999rpx;
  padding: 16rpx 28rpx;
  font-size: 26rpx;
  color: #64748b;
}
.layout-row {
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 12rpx;
  padding: 16rpx 20rpx;
  font-size: 26rpx;
  margin-bottom: 12rpx;
}
.layout-coupon {
  background: #fef2f2;
  border: 1px solid #fecaca;
  border-radius: 16rpx;
  padding: 16rpx 24rpx;
}
.layout-coupon-name {
  display: block;
  font-size: 26rpx;
  font-weight: 600;
}
.layout-coupon-desc {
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
.slot-scroll {
  white-space: nowrap;
}
.slot-card {
  display: inline-block;
  width: 280rpx;
  margin-right: 16rpx;
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 16rpx;
  overflow: hidden;
}
.slot-img {
  width: 100%;
  height: 160rpx;
}
.slot-title {
  display: block;
  padding: 8rpx 12rpx;
  font-size: 24rpx;
}
.empty-tip {
  text-align: center;
  color: #64748b;
  padding: 32rpx 0;
}
</style>
