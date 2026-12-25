<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { RouterLink, RouterView, useRoute, useRouter } from 'vue-router'
import {
  ArrowLeft,
  Flame,
  Home,
  LayoutGrid,
  LogIn,
  LogOut,
  Moon,
  RefreshCw,
  ShoppingBag,
  ShoppingCart,
  Sun,
  User,
} from '@lucide/vue'
import { Badge, Button, NotificationBellDrawer, cn, toast } from '@ledgermall/ui'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { useCartStore } from '@/stores/cart'
import { useSettingsStore } from '@/stores/settings'

const route = useRoute()
const router = useRouter()
const auth = useMemberAuthStore()
const storefrontApi = getStorefrontApi()
const cart = useCartStore()
const { preferences } = useSettingsStore()

const loggingOut = ref(false)
const retryingProbe = ref(false)

const pathBadgeText = computed(() => {
  if (auth.deploymentPath === 'b2c') return '自营官方商城'
  if (auth.deploymentPath === 'b2b2c') return '多商户严选商城'
  return '状态检测中'
})

const desktopLinks = computed(() => {
  const base = [
    { to: '/', label: '商城首页', name: 'home' },
    { to: '/seckill', label: '限时秒杀', name: 'seckill' },
    { to: '/group-buys', label: '拼团专区', name: 'group-buys' },
    { to: '/coupons', label: '领券中心', name: 'coupons' },
    { to: '/favorites', label: '我的收藏', name: 'favorites' },
    { to: '/addresses', label: '收货地址', name: 'addresses' },
    { to: '/invoice-titles', label: '发票抬头', name: 'invoice-titles' },
    { to: '/orders', label: '我的订单', name: 'orders' },
    { to: '/distribution', label: '分销中心', name: 'distribution' },
  ]
  if (auth.b2cLoyaltyEnabled) {
    base.push({ to: '/loyalty', label: '会员积分', name: 'loyalty' })
  }
  return base
})

const showMobileBack = computed(() => route.name !== 'home')
const isCategoryTabActive = computed(() => route.path === '/' && route.query.tab === 'category')

function isActive(targetPath: string): boolean {
  if (targetPath === '/') return (route.path === '/' && route.query.tab !== 'category') || route.path.startsWith('/products/')
  return route.path === targetPath || route.path.startsWith(`${targetPath}/`)
}

function handleMobileBack() {
  if (typeof window !== 'undefined' && window.history.length > 1) {
    router.back()
  } else {
    void router.push('/')
  }
}

async function handleRetryProbe() {
  retryingProbe.value = true
  try {
    await auth.ensurePathProbe(true)
    if (!auth.probeError) {
      toast.success('商城部署模式探测成功')
    }
  } finally {
    retryingProbe.value = false
  }
}

async function handleLogout() {
  if (loggingOut.value) return
  loggingOut.value = true
  try {
    await auth.logout()
    cart.clearLocal()
    toast.success('已退出登录')
    if (route.meta.requiresAuth) {
      await router.replace({ name: 'home' })
    }
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '退出登录失败')
  } finally {
    loggingOut.value = false
  }
}

watch(
  () => route.meta.title,
  (title) => {
    document.title = title ? `${title} · LedgerMall` : 'LedgerMall 精选商城'
  },
  { immediate: true },
)

onMounted(() => {
  if (auth.isAuthenticated && !cart.cart) {
    void cart.fetchCart().catch(() => {})
  }
})
</script>

<template>
  <div class="flex min-h-dvh flex-col bg-background text-foreground">
    <!-- Desktop & Mobile Top Bar -->
    <header class="glass sticky top-0 z-30 border-b border-border">
      <div class="mx-auto flex h-16 max-w-7xl items-center justify-between gap-3 px-4 sm:px-6">
        <!-- Brand & Mobile Back -->
        <div class="flex items-center gap-2">
          <Button
            v-if="showMobileBack"
            type="button"
            variant="ghost"
            size="icon"
            class="md:hidden"
            aria-label="返回上一页"
            data-testid="mobile-header-back-btn"
            @click="handleMobileBack"
          >
            <ArrowLeft class="size-4.5" />
          </Button>
          <RouterLink to="/" class="flex items-center gap-2.5 text-foreground no-underline">
            <span class="grid size-9 place-items-center rounded-xl bg-primary text-primary-foreground shadow-sm">
              <ShoppingBag class="size-4.5" />
            </span>
            <span class="flex flex-col leading-tight">
              <span class="text-sm font-semibold tracking-tight">LedgerMall</span>
              <span class="text-[11px] text-muted-foreground">{{ pathBadgeText }}</span>
            </span>
          </RouterLink>
        </div>

        <!-- Desktop Navigation -->
        <nav class="hidden items-center gap-1 md:flex" aria-label="主导航">
          <RouterLink
            v-for="link in desktopLinks"
            :key="link.to"
            :to="link.to"
            :data-testid="`nav-${link.name}`"
            :class="cn(
              'rounded-lg px-3 py-1.5 text-sm font-medium transition-colors',
              isActive(link.to)
                ? 'bg-accent text-accent-foreground'
                : 'text-muted-foreground hover:bg-muted/70 hover:text-foreground',
            )"
          >
            {{ link.label }}
          </RouterLink>
        </nav>

        <!-- Right Controls -->
        <div class="flex items-center gap-2">
          <Button
            v-if="auth.probeError"
            type="button"
            variant="outline"
            size="sm"
            class="border-warning/40 text-warning"
            :disabled="retryingProbe"
            data-testid="retry-probe-btn"
            @click="handleRetryProbe"
          >
            <RefreshCw :class="cn('size-3.5', retryingProbe && 'animate-spin')" />
            <span class="hidden sm:inline">重试探测</span>
          </Button>

          <Button
            type="button"
            variant="ghost"
            size="icon"
            :aria-label="preferences.dark ? '切换浅色外观' : '切换深色外观'"
            @click="preferences.dark = !preferences.dark"
          >
            <Sun v-if="preferences.dark" class="size-4" />
            <Moon v-else class="size-4" />
          </Button>

          <NotificationBellDrawer
            :enabled="auth.isAuthenticated"
            :fetch-unread-count="() => storefrontApi.getNotificationUnreadCount()"
            :list-notifications="(q) => storefrontApi.listNotifications(q)"
            :mark-read="(id) => storefrontApi.markNotificationRead(id)"
            :mark-all-read="(t) => storefrontApi.markAllNotificationsRead(t)"
          />

          <RouterLink
            to="/cart"
            data-testid="header-cart-link"
            class="relative inline-flex h-9 items-center gap-1.5 rounded-lg border border-border bg-card px-2.5 text-xs font-medium text-foreground transition-colors hover:bg-muted/60"
          >
            <ShoppingCart class="size-4" />
            <span class="hidden sm:inline">购物车</span>
            <Badge
              v-if="cart.badgeCount > 0"
              variant="default"
              data-testid="cart-badge"
              class="min-w-5 justify-center px-1.5 py-0 text-[10px] tabular-nums"
            >
              {{ cart.badgeCount }}
            </Badge>
          </RouterLink>

          <template v-if="auth.isAuthenticated">
            <div class="hidden items-center gap-2 rounded-lg border border-border bg-card px-2.5 py-1 sm:flex">
              <User class="size-3.5 text-muted-foreground" />
              <span class="max-w-28 truncate text-xs font-medium" data-testid="member-nickname">
                {{ auth.member?.nickname || auth.member?.mobile || '尊享会员' }}
              </span>
            </div>
            <Button
              type="button"
              variant="ghost"
              size="sm"
              :disabled="loggingOut"
              data-testid="logout-btn"
              @click="handleLogout"
            >
              <LogOut class="size-4" />
              <span class="hidden sm:inline">退出</span>
            </Button>
          </template>
          <template v-else>
            <RouterLink to="/login">
              <Button type="button" variant="outline" size="sm" data-testid="header-login-btn">
                <LogIn class="size-3.5" />
                登录
              </Button>
            </RouterLink>
            <RouterLink to="/register" class="hidden sm:inline-flex">
              <Button type="button" variant="default" size="sm" data-testid="header-register-btn">
                注册
              </Button>
            </RouterLink>
          </template>
        </div>
      </div>
    </header>

    <!-- Main View -->
    <main class="mx-auto w-full max-w-7xl flex-1 px-4 pt-6 pb-24 sm:px-6 md:pb-10">
      <RouterView />
    </main>

    <!-- Mobile Fixed Bottom Tab Bar -->
    <nav
      v-if="!route.meta.hideMobileTabBar"
      class="glass pb-safe fixed inset-x-0 bottom-0 z-30 border-t border-border md:hidden"
      aria-label="移动端底部导航"
      data-testid="mobile-bottom-tabbar"
    >
      <div class="grid h-16 grid-cols-5 items-center px-1">
        <RouterLink
          to="/"
          data-testid="mobile-tab-home"
          :class="cn(
            'flex flex-col items-center justify-center gap-0.5 py-1 text-[11px] font-medium no-underline',
            isActive('/') ? 'text-primary' : 'text-muted-foreground',
          )"
        >
          <Home class="size-4.5" />
          <span>首页</span>
        </RouterLink>

        <RouterLink
          to="/?tab=category"
          data-testid="mobile-tab-category"
          :class="cn(
            'flex flex-col items-center justify-center gap-0.5 py-1 text-[11px] font-medium no-underline',
            isCategoryTabActive ? 'text-primary' : 'text-muted-foreground',
          )"
        >
          <LayoutGrid class="size-4.5" />
          <span>分类</span>
        </RouterLink>

        <RouterLink
          to="/seckill"
          data-testid="mobile-tab-seckill"
          :class="cn(
            'flex flex-col items-center justify-center gap-0.5 py-1 text-[11px] font-medium no-underline',
            isActive('/seckill') ? 'text-primary' : 'text-muted-foreground',
          )"
        >
          <Flame class="size-4.5" />
          <span>秒杀</span>
        </RouterLink>

        <RouterLink
          to="/cart"
          data-testid="mobile-tab-cart"
          :class="cn(
            'relative flex flex-col items-center justify-center gap-0.5 py-1 text-[11px] font-medium no-underline',
            isActive('/cart') ? 'text-primary' : 'text-muted-foreground',
          )"
        >
          <ShoppingCart class="size-4.5" />
          <span>购物车</span>
          <span
            v-if="cart.badgeCount > 0"
            data-testid="mobile-cart-badge"
            class="absolute top-0.5 right-2 grid min-w-4 place-items-center rounded-full bg-primary px-1 text-[10px] font-semibold text-primary-foreground tabular-nums"
          >
            {{ cart.badgeCount }}
          </span>
        </RouterLink>

        <RouterLink
          to="/mine"
          data-testid="mobile-tab-mine"
          :class="cn(
            'flex flex-col items-center justify-center gap-0.5 py-1 text-[11px] font-medium no-underline',
            isActive('/mine') ? 'text-primary' : 'text-muted-foreground',
          )"
        >
          <User class="size-4.5" />
          <span>我的</span>
        </RouterLink>
      </div>
    </nav>
  </div>
</template>
