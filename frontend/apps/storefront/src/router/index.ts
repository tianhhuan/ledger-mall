import {
  createMemoryHistory,
  createRouter,
  createWebHistory,
  type RouteRecordRaw,
  type RouterHistory,
} from 'vue-router'
import type { Pinia } from 'pinia'
import { ApiError } from '@ledgermall/api'
import { toast } from '@ledgermall/ui'
import { getStorefrontApi, useMemberAuthStore } from '@/stores/auth'
import { useCartStore } from '@/stores/cart'
import { bindPendingInviteCodeIfAny, captureInviteCodeFromQuery } from '@/utils/inviteCode'

declare module 'vue-router' {
  interface RouteMeta {
    title?: string
    requiresAuth?: boolean
    requiresB2cLoyalty?: boolean
    hideMobileTabBar?: boolean
  }
}

export function safeRedirect(value: unknown): string {
  return typeof value === 'string' &&
    value.startsWith('/') &&
    !/^\/[/\\]/.test(value) &&
    !value.includes('\\') &&
    !/^\/(?:login|register|feature-unavailable)(?:[/?#]|$)/i.test(value)
    ? value
    : '/'
}

export const storefrontRoutes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/auth/LoginView.vue'),
    meta: { title: '会员登录' },
  },
  {
    path: '/register',
    name: 'register',
    component: () => import('@/views/auth/RegisterView.vue'),
    meta: { title: '注册新会员' },
  },
  {
    path: '/',
    component: () => import('@/layout/StorefrontShell.vue'),
    children: [
      {
        path: '',
        name: 'home',
        component: () => import('@/views/catalog/HomeView.vue'),
        meta: { title: '精选商城' },
      },
      {
        path: 'products/:spuId',
        name: 'product-detail',
        component: () => import('@/views/catalog/ProductDetailView.vue'),
        meta: { title: '商品详情', hideMobileTabBar: true },
      },
      {
        path: 'shops/:merchantId',
        name: 'shop-detail',
        component: () => import('@/views/shop/ShopView.vue'),
        meta: { title: '店铺主页' },
      },
      {
        path: 'seckill/:activityId?',
        name: 'seckill',
        component: () => import('@/views/seckill/SeckillView.vue'),
        meta: { title: '限时秒杀' },
      },
      {
        path: 'group-buys',
        name: 'group-buys',
        component: () => import('@/views/groupbuy/GroupBuyView.vue'),
        meta: { title: '拼团专区' },
      },
      {
        path: 'group-buys/mine',
        name: 'group-buys-mine',
        component: () => import('@/views/groupbuy/MyGroupBuysView.vue'),
        meta: { title: '我的拼团', requiresAuth: true },
      },
      {
        path: 'group-buys/groups/:groupNo',
        name: 'group-buy-group',
        component: () => import('@/views/groupbuy/GroupBuyGroupView.vue'),
        meta: { title: '拼团详情', hideMobileTabBar: true },
      },
      {
        path: 'distribution',
        name: 'distribution',
        component: () => import('@/views/distribution/DistributionView.vue'),
        meta: { title: '分销推广', requiresAuth: true },
      },
      {
        path: 'articles/:id?',
        name: 'articles',
        component: () => import('@/views/catalog/ArticlesView.vue'),
        meta: { title: '商城资讯与帮助' },
      },
      {
        path: 'agreements/:code?',
        name: 'agreement',
        component: () => import('@/views/agreements/AgreementView.vue'),
        meta: { title: '平台协议' },
      },
      {
        path: 'favorites',
        name: 'favorites',
        component: () => import('@/views/favorites/FavoritesView.vue'),
        meta: { title: '我的收藏', requiresAuth: true },
      },
      {
        path: 'addresses',
        name: 'addresses',
        component: () => import('@/views/addresses/AddressesView.vue'),
        meta: { title: '收货地址簿', requiresAuth: true },
      },
      {
        path: 'invoice-titles',
        name: 'invoice-titles',
        component: () => import('@/views/invoices/InvoiceTitlesView.vue'),
        meta: { title: '发票抬头簿', requiresAuth: true },
      },
      {
        path: 'coupons',
        name: 'coupons',
        component: () => import('@/views/coupons/CouponsView.vue'),
        meta: { title: '领券中心', requiresAuth: true },
      },
      {
        path: 'cart',
        name: 'cart',
        component: () => import('@/views/cart/CartView.vue'),
        meta: { title: '购物车', requiresAuth: true },
      },
      {
        path: 'checkout',
        name: 'checkout',
        component: () => import('@/views/checkout/CheckoutView.vue'),
        meta: { title: '确认订单', requiresAuth: true, hideMobileTabBar: true },
      },
      {
        path: 'pay/:payOrderNo',
        name: 'pay',
        component: () => import('@/views/pay/PayView.vue'),
        meta: { title: '收银台', requiresAuth: true },
      },
      {
        path: 'orders',
        name: 'orders',
        component: () => import('@/views/orders/OrdersView.vue'),
        meta: { title: '我的订单', requiresAuth: true },
      },
      {
        path: 'orders/:orderNo',
        name: 'order-detail',
        component: () => import('@/views/orders/OrderDetailView.vue'),
        meta: { title: '订单详情', requiresAuth: true },
      },
      {
        path: 'loyalty',
        name: 'loyalty',
        // Strictly lazy-loaded so B2C loyalty code & B2cPaths never enter main bundle
        component: () => import('@/views/loyalty/LoyaltyView.vue'),
        meta: { title: '会员积分', requiresAuth: true, requiresB2cLoyalty: true },
      },
      {
        path: 'mine',
        name: 'mine',
        component: () => import('@/views/mine/MineView.vue'),
        meta: { title: '个人中心' },
      },
      {
        path: 'feature-unavailable',
        name: 'feature-unavailable',
        component: () => import('@/views/errors/FeatureUnavailableView.vue'),
        meta: { title: '功能暂未开放' },
      },
    ],
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    component: () => import('@/views/errors/NotFoundView.vue'),
    meta: { title: '页面不存在' },
  },
]

export function createStorefrontRouter(
  pinia: Pinia,
  options: { history?: RouterHistory } = {},
) {
  const router = createRouter({
    history: options.history ?? createWebHistory(import.meta.env.BASE_URL),
    routes: storefrontRoutes,
    scrollBehavior: () => ({ top: 0 }),
  })

  const auth = useMemberAuthStore(pinia)
  const cart = useCartStore(pinia)

  const loginTarget = (redirect: string, kicked = false) => ({
    name: 'login' as const,
    query: {
      redirect: safeRedirect(redirect),
      ...(kicked ? { kicked: '1' } : {}),
    },
  })

  auth.setUnauthorizedHandler(() => {
    cart.clearLocal()
    toast.error('登录状态已失效，请重新登录')
    const current = router.currentRoute.value
    if (current.name !== 'login') {
      void router.replace(loginTarget(current.fullPath, true))
    }
  })

  router.beforeEach(async (to) => {
    captureInviteCodeFromQuery(to.query)
    await auth.ensurePathProbe()

    // B2C loyalty route gate: intercept BEFORE auth or any B2C API call
    if (to.meta.requiresB2cLoyalty && !auth.b2cLoyaltyEnabled) {
      return {
        name: 'feature-unavailable',
        query: { from: to.fullPath },
      }
    }

    if ((to.name === 'login' || to.name === 'register') && auth.isAuthenticated) {
      return safeRedirect(to.query.redirect)
    }

    if (to.meta.requiresAuth && !auth.isAuthenticated) {
      return loginTarget(to.fullPath)
    }

    if (auth.isAuthenticated && !auth.bootstrapped) {
      try {
        await auth.bootstrap()
        void cart.fetchCart().catch(() => {})
        void bindPendingInviteCodeIfAny(getStorefrontApi())
      } catch (error) {
        if (!auth.isAuthenticated || (error instanceof ApiError && error.status === 401)) {
          auth.clearSession()
          cart.clearLocal()
          return loginTarget(to.fullPath, true)
        }
      }
    } else if (auth.isAuthenticated) {
      void bindPendingInviteCodeIfAny(getStorefrontApi())
    }

    if (to.meta.requiresAuth && !auth.isAuthenticated) {
      return loginTarget(to.fullPath)
    }

    return true
  })

  return router
}

export function createTestRouterHistory() {
  return createMemoryHistory()
}
