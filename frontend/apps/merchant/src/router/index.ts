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
import type { MerchantRole } from '@/api/merchantClient'
import { useMerchantAuthStore } from '@/stores/auth'
import { isRoleAllowed } from './navigation'

declare module 'vue-router' {
  interface RouteMeta {
    title?: string
    public?: boolean
    allowedRoles?: readonly MerchantRole[]
  }
}

export function safeRedirect(value: unknown): string {
  return typeof value === 'string' &&
    value.startsWith('/') &&
    !/^\/[/\\]/.test(value) &&
    !value.includes('\\') &&
    !/^\/(?:login|onboarding|service-unavailable|403-role-forbidden)(?:[/?#]|$)/i.test(value)
    ? value
    : '/'
}

export const merchantRoutes: RouteRecordRaw[] = [
  {
    path: '/service-unavailable',
    name: 'service-unavailable',
    component: () => import('@/views/errors/ServiceUnavailableView.vue'),
    meta: { title: '服务暂不可用', public: true },
  },
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/login/LoginView.vue'),
    meta: { title: '商户登录', public: true },
  },
  {
    path: '/onboarding',
    name: 'onboarding',
    component: () => import('@/views/onboarding/OnboardingView.vue'),
    meta: { title: '商户入驻申请', public: true },
  },
  {
    path: '/403-role-forbidden',
    name: 'role-forbidden',
    component: () => import('@/views/errors/RoleForbiddenView.vue'),
    meta: { title: '角色无权访问', public: true },
  },
  {
    path: '/',
    component: () => import('@/layout/MerchantShell.vue'),
    children: [
      {
        path: '',
        name: 'overview',
        component: () => import('@/views/overview/OverviewView.vue'),
        meta: {
          title: '商户工作台总览',
          allowedRoles: ['OWNER', 'OPERATOR', 'FINANCE'],
        },
      },
      {
        path: 'analytics',
        name: 'analytics-report',
        component: () => import('@/views/overview/AnalyticsReportView.vue'),
        meta: {
          title: '经营分析日报',
          allowedRoles: ['OWNER', 'OPERATOR', 'FINANCE'],
        },
      },
      {
        path: 'operators',
        name: 'operators',
        component: () => import('@/views/operators/OperatorsView.vue'),
        meta: {
          title: '操作员与安全管理',
          allowedRoles: ['OWNER'],
        },
      },
      {
        path: 'products',
        name: 'products',
        component: () => import('@/views/products/ProductsView.vue'),
        meta: {
          title: '商品与库存管理',
          allowedRoles: ['OWNER', 'OPERATOR'],
        },
      },
      {
        path: 'shipping-templates',
        name: 'shipping-templates',
        component: () => import('@/views/shipping/ShippingTemplatesView.vue'),
        meta: {
          title: '运费模板管理',
          allowedRoles: ['OWNER', 'OPERATOR'],
        },
      },
      {
        path: 'coupons',
        name: 'coupons',
        component: () => import('@/views/coupons/CouponsView.vue'),
        meta: {
          title: '店铺优惠券管理',
          allowedRoles: ['OWNER', 'OPERATOR'],
        },
      },
      {
        path: 'group-buy',
        name: 'group-buy',
        component: () => import('@/views/marketing/GroupBuyView.vue'),
        meta: {
          title: '店铺拼团管理',
          allowedRoles: ['OWNER', 'OPERATOR'],
        },
      },
      {
        path: 'orders',
        name: 'orders',
        component: () => import('@/views/orders/OrdersView.vue'),
        meta: {
          title: '订单与多包裹发货',
          allowedRoles: ['OWNER', 'OPERATOR'],
        },
      },
      {
        path: 'after-sales',
        name: 'after-sales',
        component: () => import('@/views/after-sales/AfterSalesView.vue'),
        meta: {
          title: '售后初审台',
          allowedRoles: ['OWNER', 'OPERATOR'],
        },
      },
      {
        path: 'invoices',
        name: 'invoices',
        component: () => import('@/views/invoices/InvoicesView.vue'),
        meta: {
          title: '电子发票管理',
          allowedRoles: ['OWNER', 'OPERATOR'],
        },
      },
      {
        path: 'shop-layout',
        name: 'shop-layout',
        component: () => import('@/views/operations/ShopLayoutView.vue'),
        meta: {
          title: '店铺首页装修',
          allowedRoles: ['OWNER', 'OPERATOR'],
        },
      },
      {
        path: 'reviews',
        name: 'reviews',
        component: () => import('@/views/reviews/ReviewsView.vue'),
        meta: {
          title: '评价管理',
          allowedRoles: ['OWNER', 'OPERATOR'],
        },
      },
      {
        path: 'pickup',
        name: 'pickup-stores',
        component: () => import('@/views/shipping/PickupStoresView.vue'),
        meta: {
          title: '门店自提管理',
          allowedRoles: ['OWNER', 'OPERATOR'],
        },
      },
      {
        path: 'pickup/verify',
        name: 'pickup-verify',
        component: () => import('@/views/pickup/VerifyView.vue'),
        meta: {
          title: '移动扫码核销',
          allowedRoles: ['OWNER', 'OPERATOR'],
        },
      },
      {
        path: 'settlements',
        name: 'settlements',
        component: () => import('@/views/settlements/SettlementsView.vue'),
        meta: {
          title: '结算对账单',
          allowedRoles: ['OWNER', 'FINANCE'],
        },
      },
      {
        path: 'payout-accounts',
        name: 'payout-accounts',
        component: () => import('@/views/withdrawals/PayoutAccountsView.vue'),
        meta: {
          title: '多渠道收款账户管理',
          allowedRoles: ['OWNER', 'FINANCE'],
        },
      },
      {
        path: 'withdrawals',
        name: 'withdrawals',
        component: () => import('@/views/withdrawals/WithdrawalsView.vue'),
        meta: {
          title: '提现与打款追踪',
          allowedRoles: ['OWNER', 'FINANCE'],
        },
      },
    ],
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    component: () => import('@/views/errors/NotFoundView.vue'),
    meta: { title: '页面不存在', public: true },
  },
]

export function createMerchantRouter(
  pinia: Pinia,
  options: { history?: RouterHistory } = {},
) {
  const router = createRouter({
    history: options.history ?? createWebHistory(import.meta.env.BASE_URL),
    routes: merchantRoutes,
    scrollBehavior: () => ({ top: 0 }),
  })

  const auth = useMerchantAuthStore(pinia)
  const loginTarget = (redirect: string, kicked = false) => ({
    name: 'login' as const,
    query: {
      redirect: safeRedirect(redirect),
      ...(kicked ? { kicked: '1' } : {}),
    },
  })

  auth.setUnauthorizedHandler(() => {
    toast.error('会话已失效或账号/商户已被冻结，请重新登录')
    if (router.currentRoute.value.name !== 'login') {
      void router.replace(loginTarget(router.currentRoute.value.fullPath, true))
    }
  })

  router.beforeEach(async (to) => {
    const enabled = await auth.ensureModuleProbe()
    if (!enabled) {
      if (to.name !== 'service-unavailable') {
        return {
          name: 'service-unavailable',
          query: { from: to.fullPath },
        }
      }
      return true
    }

    if (to.name === 'service-unavailable') {
      return auth.isAuthenticated ? '/' : '/login'
    }

    if (to.meta.public) {
      if (to.name === 'login' && auth.isAuthenticated) {
        return safeRedirect(to.query.redirect)
      }
      return true
    }

    if (!auth.isAuthenticated) {
      return loginTarget(to.fullPath)
    }

    try {
      await auth.bootstrap()
    } catch (error) {
      if (!auth.isAuthenticated || (error instanceof ApiError && error.status === 401)) {
        auth.clearSession()
        return loginTarget(to.fullPath, true)
      }
      return {
        name: 'role-forbidden',
        query: {
          from: to.fullPath,
          reason: error instanceof Error ? error.message : '加载商户会话信息失败',
        },
      }
    }

    if (!auth.isAuthenticated) {
      return loginTarget(to.fullPath)
    }

    const allowedRoles = to.meta.allowedRoles
    if (allowedRoles && !isRoleAllowed(auth.role, allowedRoles)) {
      return {
        name: 'role-forbidden',
        query: {
          from: to.fullPath,
          role: auth.role ?? 'UNKNOWN',
          required: allowedRoles.join(','),
        },
      }
    }

    return true
  })

  return router
}

export function createTestRouterHistory() {
  return createMemoryHistory()
}
