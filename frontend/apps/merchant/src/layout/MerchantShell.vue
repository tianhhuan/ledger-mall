<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { RouterView, useRoute, useRouter } from 'vue-router'
import {
  ChevronRight,
  LogOut,
  Menu,
  Moon,
  PanelLeftClose,
  PanelLeftOpen,
  Sun,
} from '@lucide/vue'
import {
  Badge,
  Button,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogTitle,
  NotificationBellDrawer,
  StatusBadge,
  cn,
  toast,
} from '@ledgermall/ui'
import { getMerchantApi, useMerchantAuthStore } from '@/stores/auth'
import { useSettingsStore } from '@/stores/settings'
import Sidebar from './Sidebar.vue'

const route = useRoute()
const router = useRouter()
const auth = useMerchantAuthStore()
const merchantApi = getMerchantApi()
const { preferences } = useSettingsStore()

const mobileOpen = ref(false)
const loggingOut = ref(false)

const currentTitle = computed(() => route.meta.title ?? '商户工作台')
const operator = computed(() => auth.operator)
const initials = computed(() =>
  Array.from(operator.value?.displayName || operator.value?.username || 'M')
    .slice(0, 1)
    .join('')
    .toUpperCase(),
)

const roleLabel = computed(() => {
  switch (auth.role) {
    case 'OWNER':
      return { text: 'OWNER · 店主主账号', variant: 'default' as const }
    case 'OPERATOR':
      return { text: 'OPERATOR · 运营操作员', variant: 'info' as const }
    case 'FINANCE':
      return { text: 'FINANCE · 财务专员', variant: 'success' as const }
    default:
      return { text: '未识别角色', variant: 'neutral' as const }
  }
})

async function handleLogout() {
  if (loggingOut.value) return
  loggingOut.value = true
  try {
    await auth.logout()
    toast.success('已安全退出商户工作台')
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '退出登录时遇到异常')
  } finally {
    loggingOut.value = false
    await router.replace({ name: 'login' })
  }
}

watch(
  () => route.meta.title,
  (title) => {
    document.title = title ? `${title} · LedgerMall Merchant` : 'LedgerMall Merchant'
  },
  { immediate: true },
)

watch(
  () => route.path,
  () => {
    mobileOpen.value = false
  },
)
</script>

<template>
  <div class="flex min-h-dvh bg-background text-foreground">
    <aside
      :class="cn(
        'sticky top-0 hidden h-dvh shrink-0 border-r border-border transition-[width] duration-200 md:block',
        preferences.collapsed ? 'w-16' : 'w-60',
      )"
    >
      <Sidebar :collapsed="preferences.collapsed" />
    </aside>

    <div class="flex min-w-0 flex-1 flex-col">
      <header class="glass sticky top-0 z-30 flex h-16 items-center gap-3 border-b border-border px-4 sm:px-6">
        <Button
          type="button"
          variant="ghost"
          size="icon"
          class="md:hidden"
          aria-label="打开导航菜单"
          @click="mobileOpen = true"
        >
          <Menu />
        </Button>

        <Button
          type="button"
          variant="ghost"
          size="icon"
          class="hidden md:inline-flex"
          :aria-label="preferences.collapsed ? '展开侧边栏' : '收起侧边栏'"
          @click="preferences.collapsed = !preferences.collapsed"
        >
          <PanelLeftOpen v-if="preferences.collapsed" />
          <PanelLeftClose v-else />
        </Button>

        <span class="hidden h-5 w-px bg-border sm:block" aria-hidden="true" />

        <nav aria-label="面包屑" class="flex min-w-0 flex-1 items-center gap-1.5 text-sm">
          <span class="hidden text-muted-foreground sm:inline">
            {{ auth.merchant?.merchantName || '商户工作台' }}
          </span>
          <ChevronRight class="hidden size-3.5 text-muted-foreground sm:inline" aria-hidden="true" />
          <span class="truncate font-medium text-foreground">{{ currentTitle }}</span>
        </nav>

        <StatusBadge
          v-if="auth.merchant?.status"
          :status="auth.merchant.status"
          class="hidden lg:inline-flex"
        />

        <Badge :variant="roleLabel.variant" class="hidden sm:inline-flex" data-testid="merchant-role-badge">
          {{ roleLabel.text }}
        </Badge>

        <NotificationBellDrawer
          :enabled="auth.isAuthenticated"
          :fetch-unread-count="() => merchantApi.getNotificationUnreadCount()"
          :list-notifications="(q) => merchantApi.listNotifications(q)"
          :mark-read="(id) => merchantApi.markNotificationRead(id)"
          :mark-all-read="(t) => merchantApi.markAllNotificationsRead(t)"
        />

        <Button
          type="button"
          variant="ghost"
          size="icon"
          :aria-label="preferences.dark ? '切换到浅色模式' : '切换到深色模式'"
          @click="preferences.dark = !preferences.dark"
        >
          <Sun v-if="preferences.dark" />
          <Moon v-else />
        </Button>

        <div class="flex items-center gap-2 rounded-full border border-border bg-card/80 py-1 pr-2 pl-1.5">
          <span class="grid size-7 place-items-center rounded-full bg-accent text-xs font-semibold text-accent-foreground">
            {{ initials }}
          </span>
          <span class="hidden max-w-28 truncate text-xs font-medium sm:inline">
            {{ operator?.displayName || operator?.username || 'Merchant' }}
          </span>
          <Button
            type="button"
            variant="ghost"
            size="sm"
            class="h-7 px-2 text-xs text-muted-foreground hover:text-danger"
            data-testid="merchant-logout-btn"
            :disabled="loggingOut"
            @click="handleLogout"
          >
            <LogOut class="size-3.5" />
            <span class="hidden sm:inline">退出</span>
          </Button>
        </div>
      </header>

      <main id="main-content" class="mx-auto w-full max-w-7xl flex-1 p-4 sm:p-6 lg:p-8">
        <RouterView />
      </main>
    </div>

    <Dialog v-model:open="mobileOpen">
      <DialogContent side="left" :show-close="false" class="p-0">
        <DialogTitle class="sr-only">商户端导航</DialogTitle>
        <DialogDescription class="sr-only">切换商户端工作台功能页面</DialogDescription>
        <Sidebar @navigate="mobileOpen = false" />
      </DialogContent>
    </Dialog>
  </div>
</template>
