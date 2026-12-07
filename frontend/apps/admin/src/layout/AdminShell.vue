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
  cn,
  toast,
} from '@ledgermall/ui'
import { getAdminApi, useAuthStore } from '@/stores/auth'
import { useSettingsStore } from '@/stores/settings'
import Sidebar from './Sidebar.vue'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const adminApi = getAdminApi()
const { preferences } = useSettingsStore()

const mobileOpen = ref(false)
const loggingOut = ref(false)

const currentTitle = computed(() => route.meta.title ?? '工作台')
const profile = computed(() => auth.user?.profile)
const initials = computed(() =>
  Array.from(profile.value?.nickname || profile.value?.username || 'A')
    .slice(0, 1)
    .join('')
    .toUpperCase(),
)

const deploymentBadge = computed(() => {
  if (auth.deploymentPath === 'b2c') {
    return { text: 'Path A · B2C 自营模式', variant: 'info' as const }
  }
  if (auth.deploymentPath === 'b2b2c') {
    return { text: 'Path B · B2B2C 多商户模式', variant: 'default' as const }
  }
  return { text: '模式检测中', variant: 'neutral' as const }
})

async function handleLogout() {
  if (loggingOut.value) return
  loggingOut.value = true
  try {
    await auth.logout()
    toast.success('已安全退出登录')
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '注销会话时遇到异常')
  } finally {
    loggingOut.value = false
    await router.replace({ name: 'login' })
  }
}

watch(
  () => route.meta.title,
  (title) => {
    document.title = title ? `${title} · LedgerMall Admin` : 'LedgerMall Admin'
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
          <span class="hidden text-muted-foreground sm:inline">LedgerMall</span>
          <ChevronRight class="hidden size-3.5 text-muted-foreground sm:inline" aria-hidden="true" />
          <span class="truncate font-medium text-foreground">{{ currentTitle }}</span>
        </nav>

        <Badge :variant="deploymentBadge.variant" class="hidden sm:inline-flex" data-testid="deployment-badge">
          {{ deploymentBadge.text }}
        </Badge>

        <NotificationBellDrawer
          :enabled="auth.isAuthenticated"
          :fetch-unread-count="() => adminApi.getNotificationUnreadCount()"
          :list-notifications="(q) => adminApi.listNotifications(q)"
          :mark-read="(id) => adminApi.markNotificationRead(id)"
          :mark-all-read="(t) => adminApi.markAllNotificationsRead(t)"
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
            {{ profile?.nickname || profile?.username || 'Admin' }}
          </span>
          <Button
            type="button"
            variant="ghost"
            size="sm"
            class="h-7 px-2 text-xs text-muted-foreground hover:text-danger"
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
        <DialogTitle class="sr-only">管理端导航</DialogTitle>
        <DialogDescription class="sr-only">切换管理端功能模块页面</DialogDescription>
        <Sidebar @navigate="mobileOpen = false" />
      </DialogContent>
    </Dialog>
  </div>
</template>
