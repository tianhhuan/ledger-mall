<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import {
  Award,
  Coins,
  Flame,
  FolderTree,
  LayoutDashboard,
  LayoutGrid,
  Landmark,
  MapPin,
  Package,
  Percent,
  ReceiptText,
  Scale,
  Share2,
  ShieldCheck,
  ShoppingBag,
  Store,
  Tag,
  TrendingUp,
  Truck,
  Users,
  Wallet,
} from '@lucide/vue'
import { Badge, cn } from '@ledgermall/ui'
import { ADMIN_NAVIGATION, filterNavigation, type AdminNavItem } from '@/router/navigation'
import { useAuthStore } from '@/stores/auth'

defineProps<{ collapsed?: boolean }>()
const emit = defineEmits<{ navigate: [] }>()

const route = useRoute()
const auth = useAuthStore()

const navGroups = computed(() =>
  filterNavigation(ADMIN_NAVIGATION, {
    modules: auth.modules,
    permissions: auth.permissions,
    isSuperAdmin: auth.isSuperAdmin,
  }),
)

const modeLabel = computed(() => {
  if (auth.deploymentPath === 'b2c') return 'B2C 自营'
  if (auth.deploymentPath === 'b2b2c') return 'B2B2C 多商户'
  return '检测中'
})

const iconMap: Record<AdminNavItem['icon'], unknown> = {
  overview: LayoutDashboard,
  analytics: TrendingUp,
  pickup: MapPin,
  reconcile: Scale,
  members: Users,
  categories: FolderTree,
  products: Package,
  orders: ShoppingBag,
  afterSales: ShieldCheck,
  coupons: Tag,
  shipping: Truck,
  loyalty: Award,
  points: Coins,
  merchants: Store,
  commissions: Percent,
  settlements: ReceiptText,
  withdrawals: Wallet,
  seckill: Flame,
  groupBuy: Flame,
  distribution: Share2,
  opsConfig: LayoutGrid,
}

function isActive(item: AdminNavItem): boolean {
  if (item.path === '/') {
    return route.path === '/'
  }
  return route.path === item.path || route.path.startsWith(`${item.path}/`)
}
</script>

<template>
  <div class="flex h-full min-h-0 flex-col bg-sidebar">
    <RouterLink
      to="/"
      class="flex h-16 shrink-0 items-center gap-2.5 border-b border-border px-4"
      :class="{ 'justify-center px-0': collapsed }"
      @click="emit('navigate')"
    >
      <span class="grid size-8 shrink-0 place-items-center rounded-lg bg-primary text-primary-foreground shadow-sm">
        <Landmark class="size-4" />
      </span>
      <div v-if="!collapsed" class="min-w-0 flex-1">
        <p class="truncate text-sm font-semibold tracking-tight text-foreground">LedgerMall</p>
        <p class="truncate text-[11px] text-muted-foreground">{{ modeLabel }}</p>
      </div>
    </RouterLink>

    <nav aria-label="主导航" class="thin-scrollbar flex-1 space-y-5 overflow-y-auto px-2.5 py-4">
      <div v-for="group in navGroups" :key="group.id" class="space-y-1">
        <p
          v-if="!collapsed"
          class="px-2.5 pb-1 text-[11px] font-semibold tracking-wider text-muted-foreground/80 uppercase"
        >
          {{ group.title }}
        </p>
        <RouterLink
          v-for="item in group.items"
          :key="item.id"
          :to="item.path"
          :title="collapsed ? item.title : undefined"
          :data-nav-id="item.id"
          :class="cn(
            'group flex items-center gap-2.5 rounded-lg px-2.5 py-2 text-sm font-medium transition-colors',
            collapsed && 'justify-center px-0',
            isActive(item)
              ? 'bg-accent text-accent-foreground'
              : 'text-muted-foreground hover:bg-muted hover:text-foreground',
          )"
          @click="emit('navigate')"
        >
          <component :is="iconMap[item.icon]" class="size-4 shrink-0" />
          <span v-if="!collapsed" class="min-w-0 flex-1 truncate">{{ item.title }}</span>
          <Badge v-if="!collapsed && item.badgeText" variant="neutral" class="px-1.5 py-0 text-[10px]">
            {{ item.badgeText }}
          </Badge>
        </RouterLink>
      </div>
    </nav>
  </div>
</template>
