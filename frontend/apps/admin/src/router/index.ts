import {
  createMemoryHistory,
  createRouter,
  createWebHistory,
  type RouteRecordRaw,
  type RouterHistory,
} from 'vue-router'
import type { Pinia } from 'pinia'
import { ApiError } from '@ledgermall/api'
import { useAuthStore } from '@/stores/auth'
import { canAccessRequirement, type MallModuleRequirement } from './navigation'

declare module 'vue-router' {
  interface RouteMeta {
    title?: string
    public?: boolean
    requiredModule?: MallModuleRequirement
    requiredPermission?: string
    placeholderDescription?: string
  }
}

export function safeRedirect(value: unknown): string {
  return typeof value === 'string' &&
    value.startsWith('/') &&
    !/^\/[/\\]/.test(value) &&
    !value.includes('\\') &&
    !/^\/(?:login|403|403-module-disabled|unavailable)(?:[/?#]|$)/i.test(value)
    ? value
    : '/'
}

export const adminRoutes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/login/LoginView.vue'),
    meta: { title: '登录', public: true },
  },
  {
    path: '/403-module-disabled',
    name: 'module-disabled',
    component: () => import('@/views/errors/ModuleDisabledView.vue'),
    meta: { title: '模块未启用', public: true },
  },
  {
    path: '/403',
    name: 'forbidden',
    component: () => import('@/views/errors/ForbiddenView.vue'),
    meta: { title: '无权访问', public: true },
  },
  {
    path: '/',
    component: () => import('@/layout/AdminShell.vue'),
    children: [
      {
        path: '',
        name: 'overview',
        component: () => import('@/views/overview/OverviewView.vue'),
        meta: { title: '工作台总览', requiredModule: 'mall' },
      },
      {
        path: 'analytics',
        name: 'analytics-report',
        component: () => import('@/views/overview/AnalyticsReportView.vue'),
        meta: {
          title: '经营分析日报',
          requiredModule: 'mall',
          requiredPermission: 'mall:analytics:read',
        },
      },
      {
        path: 'pickup',
        name: 'pickup-stores',
        component: () => import('@/views/ops/PickupStoresView.vue'),
        meta: {
          title: '门店自提管理',
          requiredModule: 'mall',
          requiredPermission: 'mall:pickup:read',
        },
      },
      {
        path: 'pickup/verify',
        name: 'pickup-verify',
        component: () => import('@/views/ops/PickupVerifyView.vue'),
        meta: {
          title: '自营门店核销',
          requiredModule: 'mall',
          requiredPermission: 'mall:pickup:verify',
        },
      },
      {
        path: 'ops/reconcile',
        name: 'ops-reconcile',
        component: () => import('@/views/ops/ReconcileView.vue'),
        meta: {
          title: '账本对账巡检',
          requiredModule: 'mall',
          requiredPermission: 'mall:ops:read',
        },
      },
      {
        path: 'ops/health-outbox',
        name: 'ops-health-outbox',
        component: () => import('@/views/ops/HealthOutboxView.vue'),
        meta: {
          title: '系统健康与任务死信',
          requiredModule: 'mall',
          requiredPermission: 'mall:ops:read',
        },
      },
      {
        path: 'ops/payment-channels',
        name: 'ops-payment-channels',
        component: () => import('@/views/ops/PaymentChannelsView.vue'),
        meta: {
          title: '支付通道与 T+1 对账',
          requiredModule: 'mall',
          requiredPermission: 'mall:ops:read',
        },
      },
      {
        path: 'ops/notification-channels',
        name: 'ops-notification-channels',
        component: () => import('@/views/ops/NotificationChannelsView.vue'),
        meta: {
          title: '多渠道通知与模板',
          requiredModule: 'mall',
          requiredPermission: 'mall:notification:read',
        },
      },
      {
        path: 'ops/articles',
        name: 'ops-articles',
        component: () => import('@/views/ops/ArticlesView.vue'),
        meta: { title: '文章、公告与帮助', requiredModule: 'mall', requiredPermission: 'mall:ops-config:read' },
      },
      {
        path: 'ops/home-layout',
        name: 'ops-home-layout',
        component: () => import('@/views/ops/HomeLayoutView.vue'),
        meta: { title: '首页装修', requiredModule: 'mall', requiredPermission: 'mall:ops-config:read' },
      },
      {
        path: 'ops/slots-agreements',
        name: 'ops-slots-agreements',
        component: () => import('@/views/ops/OpsSlotsAgreementsView.vue'),
        meta: {
          title: '首页运营位与平台协议',
          requiredModule: 'mall',
          requiredPermission: 'mall:ops-config:read',
        },
      },
      {
        path: 'ops/risk-control',
        name: 'ops-risk-control',
        component: () => import('@/views/ops/RiskControlView.vue'),
        meta: {
          title: '风控与限流管理',
          requiredModule: 'mall',
          requiredPermission: 'mall:risk:read',
        },
      },
      {
        path: 'reviews',
        name: 'reviews',
        component: () => import('@/views/reviews/ReviewsView.vue'),
        meta: {
          title: '评价管理中心',
          requiredModule: 'mall',
          requiredPermission: 'mall:review:read',
        },
      },
      {
        path: 'members',
        name: 'members',
        component: () => import('@/views/members/MembersView.vue'),
        meta: {
          title: '会员管理',
          requiredModule: 'mall',
          requiredPermission: 'mall:member:read',
        },
      },
      {
        path: 'catalog/categories',
        name: 'catalog-categories',
        component: () => import('@/views/catalog/CategoriesView.vue'),
        meta: {
          title: '商品类目管理',
          requiredModule: 'mall',
          requiredPermission: 'mall:category:read',
        },
      },
      {
        path: 'catalog/products',
        name: 'catalog-products',
        component: () => import('@/views/catalog/ProductsView.vue'),
        meta: {
          title: '商品与库存中心',
          requiredModule: 'mall',
          requiredPermission: 'mall:product:read',
        },
      },
      {
        path: 'trade/orders',
        name: 'trade-orders',
        component: () => import('@/views/trade/OrdersView.vue'),
        meta: {
          title: '订单与多包裹发货台',
          requiredModule: 'mall',
          requiredPermission: 'mall:order:read',
        },
      },
      {
        path: 'trade/after-sales',
        name: 'trade-after-sales',
        component: () => import('@/views/trade/AfterSalesView.vue'),
        meta: {
          title: '售后审核与平台仲裁台',
          requiredModule: 'mall',
          requiredPermission: 'mall:after-sale:read',
        },
      },
      {
        path: 'trade/invoices',
        name: 'trade-invoices',
        component: () => import('@/views/trade/InvoicesView.vue'),
        meta: {
          title: '电子发票监管与开票台',
          requiredModule: 'mall',
          requiredPermission: 'mall:invoice:read',
        },
      },
      {
        path: 'marketing/coupons',
        name: 'marketing-coupons',
        component: () => import('@/views/marketing/CouponsView.vue'),
        meta: {
          title: '优惠券管理',
          requiredModule: 'mall',
          requiredPermission: 'mall:coupon:read',
        },
      },
      {
        path: 'marketing/seckill',
        name: 'marketing-seckill',
        component: () => import('@/views/marketing/SeckillView.vue'),
        meta: {
          title: '限时秒杀管理',
          requiredModule: 'mall',
          requiredPermission: 'mall:seckill:read',
        },
      },
      {
        path: 'marketing/group-buy',
        name: 'marketing-group-buy',
        component: () => import('@/views/marketing/GroupBuyView.vue'),
        meta: {
          title: '拼团活动与记录',
          requiredModule: 'mall',
          requiredPermission: 'mall:groupbuy:read',
        },
      },
      {
        path: 'marketing/distribution',
        name: 'marketing-distribution',
        component: () => import('@/views/marketing/DistributionView.vue'),
        meta: {
          title: '二级分销管理',
          requiredModule: 'mall',
          requiredPermission: 'mall:distribution:read',
        },
      },
      {
        path: 'fulfillment/shipping-templates',
        name: 'fulfillment-shipping-templates',
        component: () => import('@/views/fulfillment/ShippingTemplatesView.vue'),
        meta: {
          title: '运费模板管理',
          requiredModule: 'mall',
          requiredPermission: 'mall:shipping:read',
        },
      },
      {
        path: 'b2c/tiers',
        name: 'b2c-tiers',
        component: () => import('@/views/b2c/TiersView.vue'),
        meta: {
          title: '会员等级配置',
          requiredModule: 'mall-b2c',
          requiredPermission: 'mall:b2c-loyalty:read',
        },
      },
      {
        path: 'b2c/loyalty',
        name: 'b2c-loyalty',
        component: () => import('@/views/b2c/LoyaltyView.vue'),
        meta: {
          title: '会员积分查询与调账',
          requiredModule: 'mall-b2c',
          requiredPermission: 'mall:b2c-loyalty:read',
        },
      },
      {
        path: 'b2b2c/merchants',
        name: 'b2b2c-merchants',
        component: () => import('@/views/b2b2c/MerchantsView.vue'),
        meta: {
          title: '商户入驻审核与商户治理',
          requiredModule: 'mall-b2b2c',
          requiredPermission: 'mall:merchant:read',
        },
      },
      {
        path: 'b2b2c/commissions',
        name: 'b2b2c-commissions',
        component: () => import('@/views/b2b2c/CommissionsView.vue'),
        meta: {
          title: '商户类目多级抽佣管理',
          requiredModule: 'mall-b2b2c',
          requiredPermission: 'mall:merchant:read',
        },
      },
      {
        path: 'b2b2c/settlements',
        name: 'b2b2c-settlements',
        component: () => import('@/views/b2b2c/SettlementsView.vue'),
        meta: {
          title: '结算对账单与批量任务',
          requiredModule: 'mall-b2b2c',
          requiredPermission: 'mall:settlement:read',
        },
      },
      {
        path: 'b2b2c/withdrawals',
        name: 'b2b2c-withdrawals',
        component: () => import('@/views/b2b2c/WithdrawalsView.vue'),
        meta: {
          title: '两阶段提现审核与打款台',
          requiredModule: 'mall-b2b2c',
          requiredPermission: 'mall:settlement:read',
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

export function createAdminRouter(
  pinia: Pinia,
  options: { history?: RouterHistory } = {},
) {
  const router = createRouter({
    history: options.history ?? createWebHistory(import.meta.env.BASE_URL),
    routes: adminRoutes,
    scrollBehavior: () => ({ top: 0 }),
  })

  const auth = useAuthStore(pinia)
  const loginTarget = (redirect: string) => ({
    name: 'login' as const,
    query: { redirect: safeRedirect(redirect) },
  })

  auth.setUnauthorizedHandler(() => {
    if (router.currentRoute.value.name !== 'login') {
      void router.replace(loginTarget(router.currentRoute.value.fullPath))
    }
  })

  router.beforeEach(async (to) => {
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
      if (!auth.isAuthenticated) {
        return loginTarget(to.fullPath)
      }
      if (error instanceof ApiError && error.status === 401) {
        auth.clearSession()
        return loginTarget(to.fullPath)
      }
      return {
        name: 'forbidden',
        query: { reason: error instanceof Error ? error.message : '认证或模块加载失败' },
      }
    }

    if (!auth.isAuthenticated) {
      return loginTarget(to.fullPath)
    }

    const decision = canAccessRequirement(
      {
        requiredModule: to.meta.requiredModule,
        requiredPermission: to.meta.requiredPermission,
      },
      {
        modules: auth.modules,
        permissions: auth.permissions,
        isSuperAdmin: auth.isSuperAdmin,
      },
    )

    if (!decision.allowed) {
      if (decision.reason === 'module-disabled') {
        return {
          name: 'module-disabled',
          query: {
            module: to.meta.requiredModule,
            from: to.fullPath,
          },
        }
      }
      return {
        name: 'forbidden',
        query: {
          permission: to.meta.requiredPermission,
          from: to.fullPath,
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
