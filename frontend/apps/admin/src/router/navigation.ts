import { hasModule } from '@ledgermall/api'
import type { SystemModule } from '@/api/adminClient'

export type MallModuleRequirement = 'mall' | 'mall-b2c' | 'mall-b2b2c'

export interface AdminNavItem {
  id: string
  title: string
  path: string
  routeName: string
  icon:
    | 'overview'
    | 'analytics'
    | 'pickup'
    | 'reconcile'
    | 'members'
    | 'categories'
    | 'products'
    | 'orders'
    | 'afterSales'
    | 'coupons'
    | 'shipping'
    | 'loyalty'
    | 'points'
    | 'merchants'
    | 'commissions'
    | 'settlements'
    | 'withdrawals'
    | 'seckill'
    | 'groupBuy'
    | 'distribution'
    | 'opsConfig'
  requiredModule?: MallModuleRequirement
  requiredPermission?: string
  badgeText?: string
}

export interface AdminNavGroup {
  id: string
  title: string
  requiredModule?: MallModuleRequirement
  items: AdminNavItem[]
}

export const ADMIN_NAVIGATION: AdminNavGroup[] = [
  {
    id: 'overview-ops',
    title: '总览与运维',
    requiredModule: 'mall',
    items: [
      {
        id: 'overview',
        title: '工作台总览',
        path: '/',
        routeName: 'overview',
        icon: 'overview',
        requiredModule: 'mall',
      },
      {
        id: 'analytics-report',
        title: '经营分析日报',
        path: '/analytics',
        routeName: 'analytics-report',
        icon: 'analytics',
        requiredModule: 'mall',
        requiredPermission: 'mall:analytics:read',
      },
      {
        id: 'pickup-stores',
        title: '门店自提管理',
        path: '/pickup',
        routeName: 'pickup-stores',
        icon: 'pickup',
        requiredModule: 'mall',
        requiredPermission: 'mall:pickup:read',
      },
      {
        id: 'pickup-verify',
        title: '自营门店核销',
        path: '/pickup/verify',
        routeName: 'pickup-verify',
        icon: 'pickup',
        requiredModule: 'mall',
        requiredPermission: 'mall:pickup:verify',
      },
      {
        id: 'ops-reconcile',
        title: '账本对账巡检',
        path: '/ops/reconcile',
        routeName: 'ops-reconcile',
        icon: 'reconcile',
        requiredModule: 'mall',
        requiredPermission: 'mall:ops:read',
      },
      {
        id: 'ops-health-outbox',
        title: '系统健康与任务死信',
        path: '/ops/health-outbox',
        routeName: 'ops-health-outbox',
        icon: 'reconcile',
        requiredModule: 'mall',
        requiredPermission: 'mall:ops:read',
      },
      {
        id: 'ops-payment-channels',
        title: '支付通道与T+1对账',
        path: '/ops/payment-channels',
        routeName: 'ops-payment-channels',
        icon: 'reconcile',
        requiredModule: 'mall',
        requiredPermission: 'mall:ops:read',
      },
      {
        id: 'ops-notification-channels',
        title: '多渠道通知与模板',
        path: '/ops/notification-channels',
        routeName: 'ops-notification-channels',
        icon: 'opsConfig',
        requiredModule: 'mall',
        requiredPermission: 'mall:notification:read',
      },
      {
        id: 'ops-articles',
        title: '文章、公告与帮助',
        path: '/ops/articles',
        routeName: 'ops-articles',
        icon: 'opsConfig',
        requiredModule: 'mall',
        requiredPermission: 'mall:ops-config:read',
      },
      {
        id: 'ops-home-layout',
        title: '首页装修',
        path: '/ops/home-layout',
        routeName: 'ops-home-layout',
        icon: 'opsConfig',
        requiredModule: 'mall',
        requiredPermission: 'mall:ops-config:read',
      },
      {
        id: 'ops-slots-agreements',
        title: '首页运营位与协议',
        path: '/ops/slots-agreements',
        routeName: 'ops-slots-agreements',
        icon: 'opsConfig',
        requiredModule: 'mall',
        requiredPermission: 'mall:ops-config:read',
      },
      {
        id: 'ops-risk-control',
        title: '风控与限流管理',
        path: '/ops/risk-control',
        routeName: 'ops-risk-control',
        icon: 'opsConfig',
        requiredModule: 'mall',
        requiredPermission: 'mall:risk:read',
      },
      {
        id: 'members',
        title: '会员管理',
        path: '/members',
        routeName: 'members',
        icon: 'members',
        requiredModule: 'mall',
        requiredPermission: 'mall:member:read',
      },
    ],
  },
  {
    id: 'catalog-trade',
    title: '商品与交易',
    requiredModule: 'mall',
    items: [
      {
        id: 'catalog-categories',
        title: '商品类目管理',
        path: '/catalog/categories',
        routeName: 'catalog-categories',
        icon: 'categories',
        requiredModule: 'mall',
        requiredPermission: 'mall:category:read',
      },
      {
        id: 'catalog-products',
        title: '商品与库存中心',
        path: '/catalog/products',
        routeName: 'catalog-products',
        icon: 'products',
        requiredModule: 'mall',
        requiredPermission: 'mall:product:read',
      },
      {
        id: 'trade-orders',
        title: '订单与发货台',
        path: '/trade/orders',
        routeName: 'trade-orders',
        icon: 'orders',
        requiredModule: 'mall',
        requiredPermission: 'mall:order:read',
      },
      {
        id: 'trade-after-sales',
        title: '售后审核与仲裁',
        path: '/trade/after-sales',
        routeName: 'trade-after-sales',
        icon: 'afterSales',
        requiredModule: 'mall',
        requiredPermission: 'mall:after-sale:read',
      },
      {
        id: 'trade-invoices',
        title: '电子发票管理',
        path: '/trade/invoices',
        routeName: 'trade-invoices',
        icon: 'orders',
        requiredModule: 'mall',
        requiredPermission: 'mall:invoice:read',
      },
      {
        id: 'reviews',
        title: '评价管理中心',
        path: '/reviews',
        routeName: 'reviews',
        icon: 'products',
        requiredModule: 'mall',
        requiredPermission: 'mall:review:read',
      },
      {
        id: 'marketing-coupons',
        title: '优惠券管理',
        path: '/marketing/coupons',
        routeName: 'marketing-coupons',
        icon: 'coupons',
        requiredModule: 'mall',
        requiredPermission: 'mall:coupon:read',
      },
      {
        id: 'marketing-seckill',
        title: '限时秒杀活动',
        path: '/marketing/seckill',
        routeName: 'marketing-seckill',
        icon: 'seckill',
        requiredModule: 'mall',
        requiredPermission: 'mall:seckill:read',
      },
      {
        id: 'marketing-group-buy',
        title: '拼团活动与记录',
        path: '/marketing/group-buy',
        routeName: 'marketing-group-buy',
        icon: 'groupBuy',
        requiredModule: 'mall',
        requiredPermission: 'mall:groupbuy:read',
      },
      {
        id: 'marketing-distribution',
        title: '二级分销管理',
        path: '/marketing/distribution',
        routeName: 'marketing-distribution',
        icon: 'distribution',
        requiredModule: 'mall',
        requiredPermission: 'mall:distribution:read',
      },
      {
        id: 'fulfillment-shipping',
        title: '运费模板管理',
        path: '/fulfillment/shipping-templates',
        routeName: 'fulfillment-shipping-templates',
        icon: 'shipping',
        requiredModule: 'mall',
        requiredPermission: 'mall:shipping:read',
      },
    ],
  },
  {
    id: 'b2c-loyalty',
    title: '自营会员积分',
    requiredModule: 'mall-b2c',
    items: [
      {
        id: 'b2c-tiers',
        title: '会员等级配置',
        path: '/b2c/tiers',
        routeName: 'b2c-tiers',
        icon: 'loyalty',
        requiredModule: 'mall-b2c',
        requiredPermission: 'mall:b2c-loyalty:read',
      },
      {
        id: 'b2c-loyalty',
        title: '会员积分查询与调账',
        path: '/b2c/loyalty',
        routeName: 'b2c-loyalty',
        icon: 'points',
        requiredModule: 'mall-b2c',
        requiredPermission: 'mall:b2c-loyalty:read',
      },
    ],
  },
  {
    id: 'b2b2c-governance',
    title: '多商户平台治理',
    requiredModule: 'mall-b2b2c',
    items: [
      {
        id: 'b2b2c-merchants',
        title: '商户入驻与治理',
        path: '/b2b2c/merchants',
        routeName: 'b2b2c-merchants',
        icon: 'merchants',
        requiredModule: 'mall-b2b2c',
        requiredPermission: 'mall:merchant:read',
      },
      {
        id: 'b2b2c-commissions',
        title: '多级抽佣管理',
        path: '/b2b2c/commissions',
        routeName: 'b2b2c-commissions',
        icon: 'commissions',
        requiredModule: 'mall-b2b2c',
        requiredPermission: 'mall:merchant:read',
      },
      {
        id: 'b2b2c-settlements',
        title: '结算对账与批量任务',
        path: '/b2b2c/settlements',
        routeName: 'b2b2c-settlements',
        icon: 'settlements',
        requiredModule: 'mall-b2b2c',
        requiredPermission: 'mall:settlement:read',
      },
      {
        id: 'b2b2c-withdrawals',
        title: '提现审核与打款台',
        path: '/b2b2c/withdrawals',
        routeName: 'b2b2c-withdrawals',
        icon: 'withdrawals',
        requiredModule: 'mall-b2b2c',
        requiredPermission: 'mall:settlement:read',
      },
    ],
  },
]

export interface AccessContext {
  modules: readonly SystemModule[]
  permissions: readonly string[]
  isSuperAdmin?: boolean
}

export function hasRequiredPermission(ctx: AccessContext, permission?: string): boolean {
  if (!permission) return true
  if (ctx.isSuperAdmin) return true
  return ctx.permissions.includes(permission)
}

export function canAccessRequirement(
  requirement: { requiredModule?: MallModuleRequirement; requiredPermission?: string },
  ctx: AccessContext,
): { allowed: true } | { allowed: false; reason: 'module-disabled' | 'forbidden' } {
  if (requirement.requiredModule && !hasModule(ctx.modules, requirement.requiredModule)) {
    return { allowed: false, reason: 'module-disabled' }
  }
  if (!hasRequiredPermission(ctx, requirement.requiredPermission)) {
    return { allowed: false, reason: 'forbidden' }
  }
  return { allowed: true }
}

export function filterNavigation(
  groups: readonly AdminNavGroup[],
  ctx: AccessContext,
): AdminNavGroup[] {
  const result: AdminNavGroup[] = []
  for (const group of groups) {
    if (group.requiredModule && !hasModule(ctx.modules, group.requiredModule)) {
      continue
    }
    const items = group.items.filter((item) => canAccessRequirement(item, ctx).allowed)
    if (items.length > 0) {
      result.push({ ...group, items })
    }
  }
  return result
}
