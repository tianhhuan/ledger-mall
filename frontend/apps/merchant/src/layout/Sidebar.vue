<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import {
  LayoutDashboard,
  MapPin,
  Package,
  Paintbrush,
  ReceiptText,
  ShieldCheck,
  ShoppingBag,
  Store,
  Tag,
  TrendingUp,
  Truck,
  Users,
  Wallet,
} from '@lucide/vue'
import { cn } from '@ledgermall/ui'
import {
  MERCHANT_NAVIGATION,
  filterMerchantNavigation,
  type MerchantNavItem,
} from '@/router/navigation'
import { useMerchantAuthStore } from '@/stores/auth'

defineProps<{ collapsed?: boolean }>()
const emit = defineEmits<{ navigate: [] }>()

const route = useRoute()
const auth = useMerchantAuthStore()

const navGroups = computed(() =>
  filterMerchantNavigation(MERCHANT_NAVIGATION, auth.role),
)

const iconMap: Record<MerchantNavItem['icon'], unknown> = {
  overview: LayoutDashboard,
  analytics: TrendingUp,
  pickup: MapPin,
  operators: Users,
  products: Package,
  shipping: Truck,
  coupons: Tag,
  groupBuy: ShoppingBag,
  orders: ShoppingBag,
  afterSales: ShieldCheck,
  settlements: ReceiptText,
  withdrawals: Wallet,
  opsConfig: Paintbrush,
}

function isActive(item: MerchantNavItem): boolean {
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
        <Store class="size-4" />
      </span>
      <div v-if="!collapsed" class="min-w-0 flex-1">
        <p class="truncate text-sm font-semibold tracking-tight text-foreground">
          {{ auth.merchant?.merchantName || 'Merchant Portal' }}
        </p>
        <p class="truncate text-[11px] text-muted-foreground">
          {{ auth.merchant?.merchantCode || 'B2B2C 商户工作台' }}
        </p>
      </div>
    </RouterLink>

    <nav aria-label="商户主导航" class="thin-scrollbar flex-1 space-y-5 overflow-y-auto px-2.5 py-4">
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
        </RouterLink>
      </div>
    </nav>
  </div>
</template>
