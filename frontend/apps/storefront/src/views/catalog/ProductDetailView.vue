<script setup lang="ts">
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Check, ChevronRight, Copy, Heart, MessageSquareText, Minus, Package, Plus, Share2, ShieldCheck, ShoppingCart, Star, Store, Ticket } from '@lucide/vue'
import { ApiError, safeHttpUrl } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  Dialog,
  DialogContent,
  DialogHeader,
  DialogTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
  MoneyText,
  Pagination,
  Skeleton,
  SkuSpecMatrix,
  UtcDateTime,
  cn,
  extractSpecDimensions,
  toast,
} from '@ledgermall/ui'
import type {
  CouponTemplateView,
  ProductReviewView,
  ReviewSummaryView,
  StoreSkuView,
  StoreSpuDetailView,
} from '@/api/storefrontClient'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { useCartStore } from '@/stores/cart'
import { trackStorefrontEvent } from '@/utils/analytics'
import GroupBuyPanel from '@/views/groupbuy/GroupBuyPanel.vue'

const route = useRoute()
const router = useRouter()
const api = getStorefrontApi()
const auth = useMemberAuthStore()
const cart = useCartStore()

const spuId = computed(() => String(route.params.spuId ?? ''))
const loading = ref(true)
const errorMessage = ref('')
const detail = shallowRef<StoreSpuDetailView | null>(null)
const selectedSkuId = ref<string>('')
const quantity = ref(1)
const favorited = ref(false)
const favoriteBusy = ref(false)

const skuDrawerOpen = ref(false)
const skuDrawerIntent = ref<'cart' | 'buy'>('cart')
const serviceCouponDrawerOpen = ref(false)
const shareCardOpen = ref(false)
const myInviteCode = ref('')
const claimableCoupons = shallowRef<CouponTemplateView[]>([])
const claimingTemplateId = ref('')

const reviewsLoading = ref(false)
const reviewSummary = shallowRef<ReviewSummaryView | null>(null)
const reviews = shallowRef<ProductReviewView[]>([])
const reviewTotal = ref(0)
const reviewPage = ref(1)
const reviewRatingFilter = ref<number | undefined>(undefined)

const specDimensions = computed(() => extractSpecDimensions(detail.value?.skus ?? []))
const selectedSku = computed<StoreSkuView | null>(() => {
  const list = detail.value?.skus ?? []
  return list.find((s) => s.id === selectedSkuId.value) ?? null
})

function isSkuSelectable(sku: StoreSkuView): boolean {
  return sku.status === 'ACTIVE' && sku.availableQty > 0
}

function selectSku(sku: StoreSkuView) {
  if (!isSkuSelectable(sku)) return
  selectedSkuId.value = sku.id
  if (quantity.value > sku.availableQty) {
    quantity.value = Math.max(1, sku.availableQty)
  }
}

function decrementQty() {
  if (quantity.value > 1) {
    quantity.value -= 1
  }
}

function incrementQty() {
  const maxQty = selectedSku.value?.availableQty ?? 1
  if (quantity.value < maxQty) {
    quantity.value += 1
  }
}

function formatSpecPairs(spec: Record<string, unknown> | undefined): Array<[string, string]> {
  if (!spec || typeof spec !== 'object') return []
  return Object.entries(spec).map(([k, v]) => [k, String(v ?? '')])
}

async function fetchDetail() {
  if (!spuId.value) return
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.getSpuDetail(spuId.value)
    detail.value = res
    const querySkuId = typeof route.query.groupBuySkuId === 'string' ? route.query.groupBuySkuId : ''
    const preferredSku = querySkuId
      ? res.skus.find((sku) => sku.id === querySkuId && isSkuSelectable(sku))
      : null
    const firstAvailable = preferredSku ?? res.skus.find(isSkuSelectable) ?? res.skus[0] ?? null
    selectedSkuId.value = firstAvailable ? firstAvailable.id : ''
    quantity.value = 1
    trackStorefrontEvent(api, 'PRODUCT_VIEW', {
      spuId: res.spu.id,
      skuId: selectedSkuId.value || undefined,
    })
    if (auth.isAuthenticated) {
      try {
        const fav = await api.getFavoriteStatus(spuId.value)
        favorited.value = fav.favorited
      } catch {
        favorited.value = false
      }
      if (typeof api.getMyDistributionProfile === 'function') {
        void api
          .getMyDistributionProfile()
          .then((prof) => {
            myInviteCode.value = prof.inviteCode || ''
          })
          .catch(() => {})
      }
    } else {
      favorited.value = false
      myInviteCode.value = ''
    }
    if (typeof api.listCouponTemplates === 'function') {
      void api
        .listCouponTemplates({ page: 1, pageSize: 20 })
        .then((cRes) => {
          claimableCoupons.value = (cRes?.items ?? []).filter(
            (c) => c.merchantId === '0' || c.merchantId === res.spu.merchantId,
          )
        })
        .catch(() => {
          claimableCoupons.value = []
        })
    }
    reviewPage.value = 1
    reviewRatingFilter.value = undefined
    void fetchReviews()
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载商品详情失败'
  } finally {
    loading.value = false
  }
}

async function fetchReviews() {
  if (!spuId.value) return
  reviewsLoading.value = true
  try {
    const res = await api.listSpuReviews(spuId.value, {
      rating: reviewRatingFilter.value,
      page: reviewPage.value,
      pageSize: 10,
    })
    reviewSummary.value = res.summary
    reviews.value = res.items
    reviewTotal.value = res.total
  } catch {
    reviews.value = []
  } finally {
    reviewsLoading.value = false
  }
}

function setRatingFilter(rating: number | undefined) {
  reviewRatingFilter.value = rating
  reviewPage.value = 1
  void fetchReviews()
}

watch(reviewPage, () => {
  void fetchReviews()
})

async function handleToggleFavorite() {
  if (!detail.value) return
  if (!auth.isAuthenticated) {
    toast.info('请先登录后收藏商品')
    await router.push({
      name: 'login',
      query: { redirect: route.fullPath },
    })
    return
  }
  if (favoriteBusy.value) return
  favoriteBusy.value = true
  try {
    const res = favorited.value
      ? await api.removeFavorite(detail.value.spu.id)
      : await api.addFavorite(detail.value.spu.id)
    favorited.value = res.favorited
    toast.success(res.favorited ? '已加入我的收藏' : '已取消收藏')
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '操作收藏失败')
  } finally {
    favoriteBusy.value = false
  }
}

async function handleAddToCart(closeDrawer = false) {
  if (!auth.isAuthenticated) {
    toast.info('请先登录后再加入购物车')
    await router.push({
      name: 'login',
      query: { redirect: route.fullPath },
    })
    return false
  }

  const sku = selectedSku.value
  if (!sku || !isSkuSelectable(sku)) {
    toast.error('当前规格暂无可用库存')
    return false
  }

  const existingItem = cart.items.find((item) => item.skuId === sku.id)
  const targetQty = Math.min(sku.availableQty, (existingItem?.quantity ?? 0) + quantity.value)

  try {
    await cart.upsertItem(sku.id, targetQty, true)
    trackStorefrontEvent(api, 'ADD_TO_CART', {
      spuId: detail.value?.spu.id,
      skuId: sku.id,
    })
    toast.success(`已加入购物车（当前共 ${targetQty} 件）`)
    if (closeDrawer) {
      skuDrawerOpen.value = false
    }
    return true
  } catch (error) {
    if (error instanceof ApiError) {
      toast.error(`${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`)
      return false
    }
    toast.error(error instanceof Error ? error.message : '加入购物车失败')
    return false
  }
}

async function handleBuyNow() {
  const ok = await handleAddToCart(true)
  if (ok) {
    await router.push('/checkout')
  }
}

function openSkuDrawer(intent: 'cart' | 'buy') {
  skuDrawerIntent.value = intent
  skuDrawerOpen.value = true
}

const shareLinkUrl = computed(() => {
  const origin = typeof window !== 'undefined' && window.location?.origin ? window.location.origin : ''
  const base = `${origin}/products/${spuId.value}`
  return myInviteCode.value ? `${base}?inviteCode=${encodeURIComponent(myInviteCode.value)}` : base
})

function copyShareLink() {
  if (typeof navigator !== 'undefined' && navigator.clipboard) {
    void navigator.clipboard.writeText(shareLinkUrl.value)
  }
  toast.success(myInviteCode.value ? '已复制分销推广链接' : '已复制商品链接')
}

async function handleClaimCoupon(templateId: string) {
  if (!auth.isAuthenticated) {
    toast.info('请先登录后领券')
    await router.push({ name: 'login', query: { redirect: route.fullPath } })
    return
  }
  if (claimingTemplateId.value) return
  claimingTemplateId.value = templateId
  try {
    await api.claimCoupon(templateId)
    toast.success('领券成功')
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '领券失败')
  } finally {
    claimingTemplateId.value = ''
  }
}

watch(spuId, () => {
  void fetchDetail()
})

onMounted(() => {
  void fetchDetail()
})
</script>

<template>
  <div class="space-y-5">
    <div>
      <Button type="button" variant="ghost" size="sm" @click="router.push('/')">
        <ArrowLeft class="size-4" />
        返回商品列表
      </Button>
    </div>

    <div v-if="loading" class="grid gap-6 md:grid-cols-2">
      <Skeleton class="aspect-square w-full rounded-2xl" />
      <div class="space-y-4">
        <Skeleton class="h-8 w-3/4" />
        <Skeleton class="h-5 w-1/2" />
        <Skeleton class="h-24 w-full" />
        <Skeleton class="h-12 w-full" />
      </div>
    </div>

    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchDetail" />

    <div v-else-if="detail" class="grid gap-6 md:grid-cols-2">
      <!-- Image Box -->
      <Card class="overflow-hidden rounded-2xl border border-border shadow-panel">
        <div class="aspect-square w-full bg-muted/50">
          <img
            v-if="detail.spu.mainImageUrl"
            :src="detail.spu.mainImageUrl"
            :alt="detail.spu.title"
            class="h-full w-full object-cover"
          >
          <div v-else class="flex h-full w-full items-center justify-center bg-gradient-to-br from-muted to-secondary/70 text-muted-foreground">
            <Package class="size-16 opacity-40" />
          </div>
        </div>
      </Card>

      <!-- Info & SKU Picker -->
      <Card class="rounded-2xl border border-border shadow-panel">
        <CardContent class="flex h-full flex-col gap-5 p-6">
          <div class="space-y-2">
            <div class="flex flex-wrap items-center justify-between gap-2">
              <div class="flex flex-wrap items-center gap-2">
                <RouterLink
                  :to="`/shops/${detail.spu.merchantId}`"
                  data-testid="detail-shop-link"
                  class="inline-flex items-center gap-1.5 rounded-full border border-border bg-secondary/60 px-2.5 py-0.5 text-xs font-medium text-foreground no-underline transition-colors hover:border-primary hover:text-primary"
                >
                  <Store class="size-3" />
                  <span>{{ auth.deploymentPath === 'b2b2c' ? `进店逛逛 · 商户 #${detail.spu.merchantId}` : '平台自营旗舰店' }}</span>
                </RouterLink>
                <Badge variant="outline">
                  {{ detail.spu.itemType === 'VIRTUAL' ? '虚拟商品' : '实物商品' }}
                </Badge>
              </div>
              <div class="flex items-center gap-1.5">
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  data-testid="share-product-btn"
                  @click="shareCardOpen = true"
                >
                  <Share2 class="size-3.5" />
                  <span>分享</span>
                </Button>
                <Button
                  type="button"
                  size="sm"
                  :variant="favorited ? 'default' : 'outline'"
                  :disabled="favoriteBusy"
                  data-testid="toggle-favorite-btn"
                  @click="handleToggleFavorite"
                >
                  <Heart :class="cn('size-3.5', favorited && 'fill-current')" />
                  <span>{{ favorited ? '已收藏' : '收藏' }}</span>
                </Button>
              </div>
            </div>
            <h1 class="text-xl font-semibold tracking-tight text-foreground sm:text-2xl" data-testid="detail-spu-title">
              {{ detail.spu.title }}
            </h1>
            <p v-if="detail.spu.subtitle" class="text-sm text-muted-foreground">
              {{ detail.spu.subtitle }}
            </p>
            <div
              v-if="(detail.spu.guarantees ?? []).length > 0"
              data-testid="detail-guarantees"
              class="flex flex-wrap gap-1.5 pt-1"
            >
              <Badge
                v-for="g in detail.spu.guarantees ?? []"
                :key="g.id"
                variant="info"
                class="inline-flex items-center gap-1"
              >
                <ShieldCheck class="size-3" />
                <span>{{ g.name }}</span>
              </Badge>
            </div>
          </div>

          <!-- Selected SKU Price & Stock -->
          <div class="rounded-xl border border-border bg-muted/40 p-4">
            <div class="flex items-baseline gap-3">
              <MoneyText
                :cents="selectedSku ? selectedSku.salePriceCents : detail.spu.minPriceCents"
                data-testid="detail-sku-price"
                class="text-2xl font-bold text-primary"
              />
              <span
                v-if="selectedSku && selectedSku.marketPriceCents > selectedSku.salePriceCents"
                class="text-xs text-muted-foreground line-through"
              >
                <MoneyText :cents="selectedSku.marketPriceCents" tone="muted" />
              </span>
            </div>
            <div class="mt-2 flex flex-wrap items-center gap-4 text-xs text-muted-foreground tabular-nums">
              <span data-testid="detail-sku-stock">
                可用库存：{{ selectedSku ? selectedSku.availableQty : 0 }} 件
              </span>
              <span v-if="selectedSku">SKU 编码：{{ selectedSku.skuCode }}</span>
            </div>
          </div>

          <!-- Mobile Trigger Rows for SKU & Service/Coupon Drawers -->
          <div class="space-y-2 md:hidden">
            <button
              type="button"
              data-testid="mobile-open-sku-drawer"
              class="flex w-full items-center justify-between rounded-xl border border-border bg-card px-3.5 py-3 text-left text-xs transition-colors hover:border-primary/40"
              @click="openSkuDrawer('cart')"
            >
              <div class="min-w-0">
                <span class="font-medium text-muted-foreground">已选规格</span>
                <span class="ml-2 font-semibold text-foreground">
                  {{ selectedSku ? `${selectedSku.skuName} · ${quantity} 件` : '请选择规格' }}
                </span>
              </div>
              <ChevronRight class="size-4 shrink-0 text-muted-foreground" />
            </button>

            <button
              type="button"
              data-testid="mobile-open-service-coupon-drawer"
              class="flex w-full items-center justify-between rounded-xl border border-border bg-card px-3.5 py-3 text-left text-xs transition-colors hover:border-primary/40"
              @click="serviceCouponDrawerOpen = true"
            >
              <div class="flex min-w-0 items-center gap-2">
                <Ticket class="size-3.5 shrink-0 text-primary" />
                <span class="font-medium text-foreground">服务保障与优惠券</span>
                <Badge v-if="claimableCoupons.length > 0" variant="info" class="px-1.5 py-0 text-[10px]">
                  {{ claimableCoupons.length }} 张可领
                </Badge>
              </div>
              <ChevronRight class="size-4 shrink-0 text-muted-foreground" />
            </button>
          </div>

          <!-- Desktop SKU Options (Multi-spec reachability matrix when >=2 dims, compatible card grid otherwise) -->
          <div class="hidden space-y-2.5 md:block">
            <div class="text-xs font-medium text-foreground">选择规格</div>
            <SkuSpecMatrix
              v-if="specDimensions.length >= 2"
              v-model="selectedSkuId"
              :skus="detail.skus"
            />
            <div v-else class="grid grid-cols-1 gap-2 sm:grid-cols-2">
              <button
                v-for="sku in detail.skus"
                :key="sku.id"
                type="button"
                :disabled="!isSkuSelectable(sku)"
                :data-testid="`sku-option-${sku.id}`"
                :class="cn(
                  'flex flex-col items-start gap-1 rounded-xl border p-3 text-left transition-all',
                  selectedSkuId === sku.id
                    ? 'border-primary bg-accent/60 ring-1 ring-primary'
                    : 'border-border bg-card hover:border-primary/40',
                  !isSkuSelectable(sku) && 'cursor-not-allowed opacity-45',
                )"
                @click="selectSku(sku)"
              >
                <div class="flex w-full items-center justify-between gap-2">
                  <span class="text-xs font-semibold text-foreground">{{ sku.skuName }}</span>
                  <Check v-if="selectedSkuId === sku.id" class="size-3.5 text-primary" />
                </div>
                <div class="flex flex-wrap gap-1">
                  <Badge
                    v-for="[k, v] in formatSpecPairs(sku.spec)"
                    :key="k"
                    variant="neutral"
                    class="px-1.5 py-0 text-[10px]"
                  >
                    {{ k }}: {{ v }}
                  </Badge>
                </div>
                <div class="mt-1 flex w-full items-center justify-between text-xs tabular-nums">
                  <MoneyText :cents="sku.salePriceCents" class="text-xs font-medium" />
                  <span class="text-[11px] text-muted-foreground">
                    {{ isSkuSelectable(sku) ? `余 ${sku.availableQty} 件` : '缺货/停售' }}
                  </span>
                </div>
              </button>
            </div>
          </div>

          <!-- Desktop Quantity Stepper -->
          <div class="hidden items-center justify-between border-t border-border pt-4 md:flex">
            <span class="text-xs font-medium text-foreground">购买数量</span>
            <div class="inline-flex items-center rounded-lg border border-border bg-card">
              <Button
                type="button"
                variant="ghost"
                size="icon"
                class="h-8 w-8 rounded-r-none"
                :disabled="quantity <= 1"
                data-testid="qty-decrease"
                @click="decrementQty"
              >
                <Minus class="size-3.5" />
              </Button>
              <span class="w-10 text-center text-sm font-medium tabular-nums" data-testid="qty-value">
                {{ quantity }}
              </span>
              <Button
                type="button"
                variant="ghost"
                size="icon"
                class="h-8 w-8 rounded-l-none"
                :disabled="!selectedSku || quantity >= selectedSku.availableQty"
                data-testid="qty-increase"
                @click="incrementQty"
              >
                <Plus class="size-3.5" />
              </Button>
            </div>
          </div>

          <!-- Desktop Add to Cart -->
          <div class="mt-auto hidden flex-col gap-2.5 pt-2 sm:flex-row md:flex">
            <IdempotentButton
              class="h-11 flex-1"
              :disabled="!selectedSku || !isSkuSelectable(selectedSku)"
              data-testid="add-to-cart-btn"
              :action="() => handleAddToCart(false)"
            >
              <ShoppingCart class="size-4" />
              {{ auth.isAuthenticated ? '加入购物车' : '登录后加入购物车' }}
            </IdempotentButton>
            <Button
              v-if="auth.isAuthenticated"
              type="button"
              variant="outline"
              class="h-11 px-5"
              @click="router.push('/cart')"
            >
              查看购物车
            </Button>
          </div>
        </CardContent>
      </Card>
    </div>

    <GroupBuyPanel v-if="detail && selectedSkuId" :sku-id="selectedSkuId" />

    <!-- Product Reviews Section -->
    <Card v-if="detail" class="rounded-2xl border border-border shadow-panel" data-testid="detail-reviews-section">
      <CardHeader class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <CardTitle class="flex items-center gap-2 text-base">
            <MessageSquareText class="size-4 text-primary" />
            <span>商品评价 ({{ reviewSummary?.totalCount ?? 0 }})</span>
          </CardTitle>
          <CardDescription>
            支持同订单多规格 SKU 独立评价 · 好评率
            {{
              reviewSummary && reviewSummary.totalCount > 0
                ? `${Math.round((reviewSummary.positiveCount * 100) / reviewSummary.totalCount)}%`
                : '—'
            }}
            · 平均评分
            {{
              reviewSummary && reviewSummary.totalCount > 0
                ? (reviewSummary.avgRatingTimes100 / 100).toFixed(1)
                : '5.0'
            }}
          </CardDescription>
        </div>
        <div class="flex flex-wrap items-center gap-1.5">
          <Button
            type="button"
            size="sm"
            :variant="reviewRatingFilter === undefined ? 'default' : 'outline'"
            @click="setRatingFilter(undefined)"
          >
            全部 ({{ reviewSummary?.totalCount ?? 0 }})
          </Button>
          <Button
            v-for="star in [5, 4, 3, 2, 1]"
            :key="star"
            type="button"
            size="sm"
            :variant="reviewRatingFilter === star ? 'default' : 'outline'"
            @click="setRatingFilter(star)"
          >
            {{ star }} 星
          </Button>
        </div>
      </CardHeader>
      <CardContent class="space-y-4">
        <Skeleton v-if="reviewsLoading" class="h-24 w-full" />
        <EmptyState
          v-else-if="reviews.length === 0"
          title="暂无符合条件的商品评价"
          description="购买并确认收货后可发表商品图文评价，超时未评系统将自动给出默认五星评价。"
        />
        <div v-else class="space-y-3">
          <div
            v-for="rev in reviews"
            :key="rev.id"
            :data-testid="`review-item-${rev.id}`"
            class="space-y-2 rounded-xl border border-border bg-muted/20 p-4"
          >
            <div class="flex flex-wrap items-center justify-between gap-2 text-xs">
              <div class="flex flex-wrap items-center gap-2">
                <span class="font-semibold text-foreground">{{ rev.memberNickname }}</span>
                <Badge variant="outline" class="text-[10px]">{{ rev.skuName }}</Badge>
                <Badge v-if="rev.isAuto" variant="neutral" class="text-[10px]">默认好评</Badge>
              </div>
              <div class="flex items-center gap-2">
                <span class="inline-flex items-center gap-0.5 text-amber-500">
                  <Star v-for="n in rev.rating" :key="n" class="size-3.5 fill-current" />
                </span>
                <UtcDateTime :value="rev.createdAt" class="text-muted-foreground" />
              </div>
            </div>
            <p class="text-sm text-foreground">{{ rev.content || '买家未填写文字评价。' }}</p>
            <div v-if="(rev.images ?? []).length > 0" class="flex flex-wrap gap-2">
              <template v-for="(imgUrl, idx) in rev.images ?? []" :key="idx">
                <a
                  v-if="safeHttpUrl(imgUrl)"
                  :href="safeHttpUrl(imgUrl)"
                  target="_blank"
                  rel="noopener noreferrer"
                  class="block size-16 overflow-hidden rounded-lg border border-border bg-muted"
                >
                  <img :src="safeHttpUrl(imgUrl)" :alt="`评价图片 ${idx + 1}`" class="h-full w-full object-cover">
                </a>
              </template>
            </div>
            <div
              v-if="rev.merchantReply"
              class="rounded-lg border border-border bg-card px-3 py-2 text-xs text-muted-foreground"
            >
              <span class="font-semibold text-foreground">商家回复：</span>{{ rev.merchantReply }}
            </div>
          </div>
          <Pagination v-model:page="reviewPage" :total="reviewTotal" :page-size="10" />
        </div>
      </CardContent>
    </Card>
    <!-- Mobile Sticky Bottom Action Bar -->
    <div
      v-if="detail"
      class="glass pb-safe fixed inset-x-0 bottom-0 z-30 border-t border-border px-3 py-2 md:hidden"
      data-testid="mobile-product-action-bar"
    >
      <div class="flex items-center gap-2">
        <RouterLink
          :to="`/shops/${detail.spu.merchantId}`"
          data-testid="mobile-bar-shop"
          class="flex flex-col items-center justify-center px-2 py-1 text-[10px] text-muted-foreground no-underline hover:text-foreground"
        >
          <Store class="size-4" />
          <span>店铺</span>
        </RouterLink>
        <button
          type="button"
          data-testid="mobile-bar-favorite"
          class="flex flex-col items-center justify-center px-2 py-1 text-[10px] text-muted-foreground hover:text-foreground"
          @click="handleToggleFavorite"
        >
          <Heart :class="cn('size-4', favorited && 'fill-primary text-primary')" />
          <span>{{ favorited ? '已收藏' : '收藏' }}</span>
        </button>
        <RouterLink
          to="/cart"
          data-testid="mobile-bar-cart"
          class="relative flex flex-col items-center justify-center px-2 py-1 text-[10px] text-muted-foreground no-underline hover:text-foreground"
        >
          <ShoppingCart class="size-4" />
          <span>购物车</span>
          <span
            v-if="cart.badgeCount > 0"
            class="absolute -top-0.5 right-0 grid min-w-4 place-items-center rounded-full bg-primary px-1 text-[9px] font-semibold text-primary-foreground tabular-nums"
          >
            {{ cart.badgeCount }}
          </span>
        </RouterLink>

        <Button
          type="button"
          variant="outline"
          class="h-10 flex-1 text-xs font-semibold"
          data-testid="mobile-bar-add-cart"
          @click="openSkuDrawer('cart')"
        >
          加入购物车
        </Button>
        <Button
          type="button"
          class="h-10 flex-1 text-xs font-semibold"
          data-testid="mobile-bar-buy-now"
          @click="openSkuDrawer('buy')"
        >
          立即购买
        </Button>
      </div>
    </div>

    <!-- Mobile Bottom Slide-Up SKU Drawer -->
    <Dialog v-model:open="skuDrawerOpen">
      <DialogContent side="bottom" data-testid="mobile-sku-drawer">
        <div v-if="detail" class="flex max-h-[80dvh] flex-col">
          <DialogHeader class="border-b border-border px-5 py-4 text-left">
            <div class="flex items-center gap-3 pr-8">
              <div class="size-14 shrink-0 overflow-hidden rounded-xl border border-border bg-muted">
                <img
                  v-if="detail.spu.mainImageUrl"
                  :src="detail.spu.mainImageUrl"
                  :alt="detail.spu.title"
                  class="h-full w-full object-cover"
                >
                <div v-else class="flex h-full w-full items-center justify-center text-muted-foreground">
                  <Package class="size-6 opacity-50" />
                </div>
              </div>
              <div class="min-w-0 space-y-1">
                <DialogTitle class="truncate text-sm font-semibold">
                  {{ detail.spu.title }}
                </DialogTitle>
                <div class="flex items-baseline gap-2">
                  <MoneyText
                    :cents="selectedSku ? selectedSku.salePriceCents : detail.spu.minPriceCents"
                    class="text-lg font-bold text-primary"
                  />
                  <span class="text-xs text-muted-foreground tabular-nums">
                    库存 {{ selectedSku ? selectedSku.availableQty : 0 }} 件
                  </span>
                </div>
              </div>
            </div>
          </DialogHeader>

          <div class="flex-1 space-y-5 overflow-y-auto px-5 py-4">
            <div class="space-y-2.5">
              <div class="text-xs font-medium text-foreground">选择规格</div>
              <SkuSpecMatrix
                v-if="specDimensions.length >= 2"
                v-model="selectedSkuId"
                :skus="detail.skus"
              />
              <div v-else class="grid grid-cols-1 gap-2">
                <button
                  v-for="sku in detail.skus"
                  :key="sku.id"
                  type="button"
                  :disabled="!isSkuSelectable(sku)"
                  :data-testid="`mobile-sku-option-${sku.id}`"
                  :class="cn(
                    'flex items-center justify-between rounded-xl border p-3 text-left transition-all',
                    selectedSkuId === sku.id
                      ? 'border-primary bg-accent/60 ring-1 ring-primary'
                      : 'border-border bg-card',
                    !isSkuSelectable(sku) && 'cursor-not-allowed opacity-45',
                  )"
                  @click="selectSku(sku)"
                >
                  <span class="text-xs font-semibold text-foreground">{{ sku.skuName }}</span>
                  <MoneyText :cents="sku.salePriceCents" class="text-xs font-medium" />
                </button>
              </div>
            </div>

            <div class="flex items-center justify-between border-t border-border pt-4">
              <span class="text-xs font-medium text-foreground">购买数量</span>
              <div class="inline-flex items-center rounded-lg border border-border bg-card">
                <Button
                  type="button"
                  variant="ghost"
                  size="icon"
                  class="h-8 w-8 rounded-r-none"
                  :disabled="quantity <= 1"
                  @click="decrementQty"
                >
                  <Minus class="size-3.5" />
                </Button>
                <span class="w-10 text-center text-sm font-medium tabular-nums">
                  {{ quantity }}
                </span>
                <Button
                  type="button"
                  variant="ghost"
                  size="icon"
                  class="h-8 w-8 rounded-l-none"
                  :disabled="!selectedSku || quantity >= selectedSku.availableQty"
                  @click="incrementQty"
                >
                  <Plus class="size-3.5" />
                </Button>
              </div>
            </div>
          </div>

          <div class="flex items-center gap-2.5 border-t border-border px-5 py-3">
            <IdempotentButton
              variant="outline"
              class="h-11 flex-1"
              :disabled="!selectedSku || !isSkuSelectable(selectedSku)"
              data-testid="mobile-drawer-add-cart"
              :action="() => handleAddToCart(true)"
            >
              加入购物车
            </IdempotentButton>
            <IdempotentButton
              class="h-11 flex-1"
              :disabled="!selectedSku || !isSkuSelectable(selectedSku)"
              data-testid="mobile-drawer-buy-now"
              :action="handleBuyNow"
            >
              立即购买
            </IdempotentButton>
          </div>
        </div>
      </DialogContent>
    </Dialog>

    <!-- Mobile Bottom Slide-Up Service Guarantee & Coupon Drawer -->
    <Dialog v-model:open="serviceCouponDrawerOpen">
      <DialogContent side="bottom" data-testid="mobile-service-coupon-drawer">
        <div v-if="detail" class="flex max-h-[80dvh] flex-col">
          <DialogHeader class="border-b border-border px-5 py-4 text-left">
            <DialogTitle class="text-base font-semibold">服务保障与优惠券</DialogTitle>
          </DialogHeader>
          <div class="flex-1 space-y-5 overflow-y-auto px-5 py-4">
            <div class="space-y-2.5">
              <div class="text-xs font-semibold text-foreground">服务保障</div>
              <div v-if="(detail.spu.guarantees ?? []).length === 0" class="text-xs text-muted-foreground">
                平台正品保障 · 7 天无理由退换
              </div>
              <div v-else class="space-y-2">
                <div
                  v-for="g in detail.spu.guarantees ?? []"
                  :key="g.id"
                  class="flex items-start gap-2 rounded-xl border border-border bg-muted/30 p-3 text-xs"
                >
                  <ShieldCheck class="mt-0.5 size-4 shrink-0 text-primary" />
                  <div>
                    <div class="font-semibold text-foreground">{{ g.name }}</div>
                    <div v-if="g.description" class="mt-0.5 text-muted-foreground">{{ g.description }}</div>
                  </div>
                </div>
              </div>
            </div>

            <div class="space-y-2.5">
              <div class="text-xs font-semibold text-foreground">可领优惠券 ({{ claimableCoupons.length }})</div>
              <div v-if="claimableCoupons.length === 0" class="text-xs text-muted-foreground">
                暂无可领优惠券
              </div>
              <div v-else class="space-y-2">
                <div
                  v-for="c in claimableCoupons"
                  :key="c.id"
                  class="flex items-center justify-between gap-3 rounded-xl border border-primary/20 bg-primary/5 p-3"
                >
                  <div class="min-w-0">
                    <div class="truncate text-xs font-semibold text-foreground">{{ c.name }}</div>
                    <div class="text-[11px] text-muted-foreground">
                      满 <MoneyText :cents="c.thresholdCents" />
                      <template v-if="c.discountType === 'FIXED_AMOUNT'">
                        减 <MoneyText :cents="c.discountValue" class="text-primary" />
                      </template>
                      <template v-else>
                        享 {{ (c.discountValue / 1000).toFixed(1).replace(/\.0$/, '') }} 折
                      </template>
                    </div>
                  </div>
                  <Button
                    type="button"
                    size="sm"
                    :disabled="claimingTemplateId === c.id"
                    @click="handleClaimCoupon(c.id)"
                  >
                    领取
                  </Button>
                </div>
              </div>
            </div>
          </div>
        </div>
      </DialogContent>
    </Dialog>

    <!-- Share Product Card Dialog -->
    <Dialog v-model:open="shareCardOpen">
      <DialogContent side="center" data-testid="share-card-dialog">
        <DialogHeader>
          <DialogTitle class="flex items-center gap-2 text-base">
            <Share2 class="size-4 text-primary" />
            <span>分享商品卡片</span>
          </DialogTitle>
        </DialogHeader>
        <div v-if="detail" class="space-y-4">
          <div class="rounded-2xl border border-border bg-muted/30 p-4 space-y-2">
            <div class="text-sm font-semibold text-foreground">{{ detail.spu.title }}</div>
            <div class="flex items-baseline gap-2">
              <MoneyText
                :cents="selectedSku ? selectedSku.salePriceCents : detail.spu.minPriceCents"
                class="text-lg font-bold text-primary"
              />
              <Badge v-if="myInviteCode" variant="info" class="text-[10px]">
                含分销邀请码 {{ myInviteCode }}
              </Badge>
            </div>
            <div class="rounded-lg border border-border bg-card px-3 py-2 font-mono text-[11px] break-all text-muted-foreground" data-testid="share-link-url">
              {{ shareLinkUrl }}
            </div>
          </div>
          <Button type="button" class="w-full" data-testid="copy-share-link-btn" @click="copyShareLink">
            <Copy class="size-4" />
            复制分享链接
          </Button>
        </div>
      </DialogContent>
    </Dialog>
  </div>
</template>
