import type { MerchantRole } from '@/api/merchantClient'

export interface MerchantNavItem {
  id: string
  title: string
  path: string
  routeName: string
  icon:
    | 'overview'
    | 'analytics'
    | 'pickup'
    | 'operators'
    | 'products'
    | 'shipping'
    | 'coupons'
    | 'groupBuy'
    | 'orders'
    | 'afterSales'
    | 'settlements'
    | 'withdrawals'
    | 'opsConfig'
  allowedRoles: readonly MerchantRole[]
}

export interface MerchantNavGroup {
  id: string
  title: string
  items: MerchantNavItem[]
}

export const MERCHANT_NAVIGATION: MerchantNavGroup[] = [
  {
    id: 'workspace',
    title: '工作台',
    items: [
      {
        id: 'overview',
        title: '商户总览',
        path: '/',
        routeName: 'overview',
        icon: 'overview',
        allowedRoles: ['OWNER', 'OPERATOR', 'FINANCE'],
      },
      {
        id: 'analytics-report',
        title: '经营分析日报',
        path: '/analytics',
        routeName: 'analytics-report',
        icon: 'analytics',
        allowedRoles: ['OWNER', 'OPERATOR', 'FINANCE'],
      },
      {
        id: 'operators',
        title: '操作员与安全',
        path: '/operators',
        routeName: 'operators',
        icon: 'operators',
        allowedRoles: ['OWNER'],
      },
    ],
  },
  {
    id: 'operations',
    title: '经营与履约',
    items: [
      {
        id: 'products',
        title: '商品与库存',
        path: '/products',
        routeName: 'products',
        icon: 'products',
        allowedRoles: ['OWNER', 'OPERATOR'],
      },
      {
        id: 'shipping-templates',
        title: '运费模板管理',
        path: '/shipping-templates',
        routeName: 'shipping-templates',
        icon: 'shipping',
        allowedRoles: ['OWNER', 'OPERATOR'],
      },
      {
        id: 'coupons',
        title: '店铺优惠券',
        path: '/coupons',
        routeName: 'coupons',
        icon: 'coupons',
        allowedRoles: ['OWNER', 'OPERATOR'],
      },
      {
        id: 'group-buy',
        title: '店铺拼团管理',
        path: '/group-buy',
        routeName: 'group-buy',
        icon: 'groupBuy',
        allowedRoles: ['OWNER', 'OPERATOR'],
      },
      {
        id: 'pickup-stores',
        title: '门店自提管理',
        path: '/pickup',
        routeName: 'pickup-stores',
        icon: 'pickup',
        allowedRoles: ['OWNER', 'OPERATOR'],
      },
      {
        id: 'pickup-verify',
        title: '移动扫码核销',
        path: '/pickup/verify',
        routeName: 'pickup-verify',
        icon: 'pickup',
        allowedRoles: ['OWNER', 'OPERATOR'],
      },
      {
        id: 'orders',
        title: '订单与多包裹发货',
        path: '/orders',
        routeName: 'orders',
        icon: 'orders',
        allowedRoles: ['OWNER', 'OPERATOR'],
      },
      {
        id: 'after-sales',
        title: '售后初审台',
        path: '/after-sales',
        routeName: 'after-sales',
        icon: 'afterSales',
        allowedRoles: ['OWNER', 'OPERATOR'],
      },
      {
        id: 'invoices',
        title: '电子发票管理',
        path: '/invoices',
        routeName: 'invoices',
        icon: 'orders',
        allowedRoles: ['OWNER', 'OPERATOR'],
      },
      {
        id: 'shop-layout',
        title: '店铺首页装修',
        path: '/shop-layout',
        routeName: 'shop-layout',
        icon: 'opsConfig',
        allowedRoles: ['OWNER', 'OPERATOR'],
      },
      {
        id: 'reviews',
        title: '评价管理',
        path: '/reviews',
        routeName: 'reviews',
        icon: 'products',
        allowedRoles: ['OWNER', 'OPERATOR'],
      },
    ],
  },
  {
    id: 'finance',
    title: '结算与资金',
    items: [
      {
        id: 'settlements',
        title: '结算对账单',
        path: '/settlements',
        routeName: 'settlements',
        icon: 'settlements',
        allowedRoles: ['OWNER', 'FINANCE'],
      },
      {
        id: 'payout-accounts',
        title: '多渠道收款账户',
        path: '/payout-accounts',
        routeName: 'payout-accounts',
        icon: 'withdrawals',
        allowedRoles: ['OWNER', 'FINANCE'],
      },
      {
        id: 'withdrawals',
        title: '提现与打款追踪',
        path: '/withdrawals',
        routeName: 'withdrawals',
        icon: 'withdrawals',
        allowedRoles: ['OWNER', 'FINANCE'],
      },
    ],
  },
]

export function isRoleAllowed(
  role: MerchantRole | null | undefined,
  allowedRoles?: readonly MerchantRole[],
): boolean {
  if (!allowedRoles || allowedRoles.length === 0) return true
  if (!role) return false
  return allowedRoles.includes(role)
}

export function filterMerchantNavigation(
  groups: readonly MerchantNavGroup[],
  role: MerchantRole | null | undefined,
): MerchantNavGroup[] {
  return groups
    .map((group) => ({
      ...group,
      items: group.items.filter((item) => isRoleAllowed(role, item.allowedRoles)),
    }))
    .filter((group) => group.items.length > 0)
}
