<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { Bell, CheckCheck, MailOpen, RefreshCw } from '@lucide/vue'
import {
  Badge,
  Button,
  Drawer,
  DrawerBody,
  DrawerContent,
  DrawerDescription,
  DrawerFooter,
  DrawerHeader,
  DrawerTitle,
  Pagination,
  Select,
  Skeleton,
  toast,
} from '@ledgermall/ui'
import EmptyState from './EmptyState.vue'
import ErrorState from './ErrorState.vue'
import UtcDateTime from './UtcDateTime.vue'

export interface NotificationItemData {
  id: string
  recipientRealm: 'mall' | 'merchant' | 'admin'
  recipientId: string
  eventType: string
  bizNo: string
  title: string
  content: string
  payload: Record<string, unknown> | null
  read: boolean
  readAt: string | null
  createdAt: string
}

export interface NotificationPageData {
  items: NotificationItemData[]
  total: number
  page: number
  pageSize: number
}

const EVENT_TYPE_LABELS: Record<string, string> = {
  ORDER_PAID: '订单支付',
  ORDER_SHIPPED: '订单发货',
  AFTER_SALE_DECIDED: '售后审核/仲裁',
  AFTER_SALE_ARBITRATED: '售后平台仲裁',
  AFTER_SALE_REFUNDED: '退款完成',
  MERCHANT_ONBOARDING_APPROVED: '入驻审核通过',
  MERCHANT_ONBOARDING_REJECTED: '入驻审核驳回',
  WITHDRAWAL_PAID: '提现打款成功',
  WITHDRAWAL_FAILED: '提现打款失败',
  LEDGER_RECONCILE_ALERT: '账本对账告警',
}

const props = withDefaults(
  defineProps<{
    enabled?: boolean
    pollIntervalMs?: number
    fetchUnreadCount: () => Promise<{ unreadCount: number }>
    listNotifications: (params: {
      page: number
      pageSize: number
      unreadOnly?: boolean
      eventType?: string
    }) => Promise<NotificationPageData>
    markRead: (notificationId: string) => Promise<NotificationItemData>
    markAllRead: (eventType?: string) => Promise<{ updatedCount: number }>
  }>(),
  {
    enabled: true,
    pollIntervalMs: 30_000,
  },
)

const drawerOpen = ref(false)
const unreadCount = ref(0)
const loading = ref(false)
const errorMessage = ref<string | null>(null)
const items = ref<NotificationItemData[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(10)
const unreadOnly = ref<'all' | 'unread' | 'read'>('all')
const eventTypeFilter = ref('')
const markingAll = ref(false)
const markingId = ref<string | null>(null)

let pollTimer: ReturnType<typeof setInterval> | null = null

const badgeLabel = computed(() => {
  if (unreadCount.value <= 0) return ''
  return unreadCount.value > 99 ? '99+' : String(unreadCount.value)
})

const eventTypeOptions = computed(() => [
  { label: '全部通知类型', value: '' },
  ...Object.entries(EVENT_TYPE_LABELS).map(([value, label]) => ({ value, label })),
])

const readStatusOptions = [
  { label: '全部状态', value: 'all' },
  { label: '仅未读', value: 'unread' },
  { label: '仅已读', value: 'read' },
]

function eventTypeLabel(type: string): string {
  return EVENT_TYPE_LABELS[type] ?? type
}

async function refreshUnreadCount() {
  if (!props.enabled) {
    unreadCount.value = 0
    return
  }
  try {
    const res = await props.fetchUnreadCount()
    unreadCount.value = Math.max(0, Number(res.unreadCount || 0))
  } catch {
    // Ignore transient polling failures in topbar badge
  }
}

async function loadMessages(targetPage = page.value) {
  if (!props.enabled) return
  loading.value = true
  errorMessage.value = null
  try {
    const unreadParam =
      unreadOnly.value === 'unread' ? true : unreadOnly.value === 'read' ? false : undefined
    const res = await props.listNotifications({
      page: targetPage,
      pageSize: pageSize.value,
      unreadOnly: unreadParam,
      eventType: eventTypeFilter.value || undefined,
    })
    items.value = res.items ?? []
    total.value = res.total ?? 0
    page.value = res.page ?? targetPage
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载站内信失败'
  } finally {
    loading.value = false
  }
}

async function handleMarkRead(item: NotificationItemData) {
  if (item.read || markingId.value) return
  markingId.value = item.id
  try {
    const updated = await props.markRead(item.id)
    const idx = items.value.findIndex((it) => it.id === item.id)
    if (idx >= 0) {
      items.value[idx] = updated
    }
    unreadCount.value = Math.max(0, unreadCount.value - 1)
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '标记已读失败')
  } finally {
    markingId.value = null
  }
}

async function handleMarkAllRead() {
  if (markingAll.value) return
  markingAll.value = true
  try {
    const res = await props.markAllRead(eventTypeFilter.value || undefined)
    toast.success(res.updatedCount > 0 ? `已将 ${res.updatedCount} 条通知标记为已读` : '当前没有未读通知')
    await Promise.all([refreshUnreadCount(), loadMessages(1)])
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '全部已读操作失败')
  } finally {
    markingAll.value = false
  }
}

function handleOpenDrawer() {
  drawerOpen.value = true
  void refreshUnreadCount()
  void loadMessages(1)
}

function handleFilterChange() {
  void loadMessages(1)
}

function stopPolling() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

function startPolling() {
  stopPolling()
  if (!props.enabled || props.pollIntervalMs <= 0) return
  pollTimer = setInterval(() => {
    void refreshUnreadCount()
  }, props.pollIntervalMs)
}

watch(
  () => props.enabled,
  (enabled) => {
    if (enabled) {
      void refreshUnreadCount()
      startPolling()
    } else {
      stopPolling()
      unreadCount.value = 0
      items.value = []
      drawerOpen.value = false
    }
  },
  { immediate: true },
)

onUnmounted(() => {
  stopPolling()
})
</script>

<template>
  <template v-if="enabled">
    <Button
      type="button"
      variant="ghost"
      size="icon"
      class="relative"
      aria-label="站内信通知"
      data-testid="notification-bell-button"
      @click="handleOpenDrawer"
    >
      <Bell class="h-4 w-4" />
      <span
        v-if="badgeLabel"
        data-testid="notification-unread-badge"
        class="absolute -right-0.5 -top-0.5 inline-flex min-w-[1.1rem] items-center justify-center rounded-full bg-danger px-1 text-[10px] font-semibold leading-4 text-white"
      >
        {{ badgeLabel }}
      </span>
    </Button>

    <Drawer v-model:open="drawerOpen">
      <DrawerContent size="lg">
        <DrawerHeader>
          <div class="flex items-center justify-between gap-2 pr-8">
            <div class="flex items-center gap-2">
              <DrawerTitle>站内信通知</DrawerTitle>
              <Badge v-if="unreadCount > 0" variant="danger">
                {{ unreadCount }} 未读
              </Badge>
            </div>
            <div class="flex items-center gap-1.5">
              <Button
                type="button"
                variant="outline"
                size="sm"
                :disabled="loading"
                @click="loadMessages(page)"
              >
                <RefreshCw class="h-3.5 w-3.5" />
                刷新
              </Button>
              <Button
                type="button"
                variant="secondary"
                size="sm"
                :disabled="markingAll || unreadCount === 0"
                @click="handleMarkAllRead"
              >
                <CheckCheck class="h-3.5 w-3.5" />
                全部已读
              </Button>
            </div>
          </div>
          <DrawerDescription>
            系统业务事件异步投递通知，支持按已读状态与事件类型筛选。
          </DrawerDescription>
        </DrawerHeader>

        <DrawerBody class="space-y-4">
          <div class="grid grid-cols-1 gap-2 sm:grid-cols-2">
            <Select
              v-model="unreadOnly"
              :options="readStatusOptions"
              aria-label="筛选已读状态"
              @update:model-value="handleFilterChange"
            />
            <Select
              v-model="eventTypeFilter"
              :options="eventTypeOptions"
              aria-label="筛选通知类型"
              @update:model-value="handleFilterChange"
            />
          </div>

          <div v-if="loading && items.length === 0" class="space-y-3">
            <Skeleton v-for="idx in 4" :key="idx" class="h-20 w-full rounded-lg" />
          </div>

          <ErrorState
            v-else-if="errorMessage"
            :description="errorMessage"
            @retry="loadMessages(page)"
          />

          <EmptyState
            v-else-if="items.length === 0"
            title="暂无站内信通知"
            description="当前筛选条件下没有可显示的通知消息。"
          />

          <div v-else class="space-y-2.5">
            <div
              v-for="item in items"
              :key="item.id"
              :class="[
                'rounded-lg border p-3 transition-colors',
                item.read
                  ? 'border-border bg-card/60 opacity-85'
                  : 'border-primary/40 bg-primary/5',
              ]"
            >
              <div class="flex items-start justify-between gap-2">
                <div class="flex min-w-0 items-center gap-2">
                  <span
                    v-if="!item.read"
                    class="h-2 w-2 shrink-0 rounded-full bg-danger"
                    title="未读"
                  />
                  <Badge :variant="item.read ? 'neutral' : 'info'" class="shrink-0">
                    {{ eventTypeLabel(item.eventType) }}
                  </Badge>
                  <span class="truncate text-sm font-medium">{{ item.title }}</span>
                </div>
                <Button
                  v-if="!item.read"
                  type="button"
                  variant="ghost"
                  size="sm"
                  class="h-7 shrink-0 px-2 text-xs"
                  :disabled="markingId === item.id"
                  @click="handleMarkRead(item)"
                >
                  <MailOpen class="h-3.5 w-3.5" />
                  标为已读
                </Button>
                <span v-else class="shrink-0 text-xs text-muted-foreground">已读</span>
              </div>

              <p class="mt-1.5 text-sm text-foreground/90">{{ item.content }}</p>

              <div class="mt-2 flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground">
                <span class="font-mono">单号：{{ item.bizNo }}</span>
                <UtcDateTime :value="item.createdAt" />
              </div>
            </div>
          </div>
        </DrawerBody>

        <DrawerFooter v-if="total > pageSize" class="border-t border-border pt-3">
          <Pagination
            :page="page"
            :page-size="pageSize"
            :total="total"
            @update:page="(nextPage: number) => loadMessages(nextPage)"
          />
        </DrawerFooter>
      </DrawerContent>
    </Drawer>
  </template>
</template>
