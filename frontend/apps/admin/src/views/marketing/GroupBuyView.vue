<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { Flame, Plus, RefreshCw } from '@lucide/vue'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
  Input,
  MoneyInput,
  MoneyText,
  Pagination,
  Select,
  Skeleton,
  StatusBadge,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type {
  GroupBuyActivityStatus,
  GroupBuyActivityView,
  GroupBuyGroupRecordView,
  GroupBuyGroupStatus,
  GroupBuyItemStatus,
  GroupBuyItemView,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const api = getAdminApi()
const canWrite = computed(() => auth.hasPermission('mall:groupbuy:write'))

const loading = ref(true)
const errorMessage = ref('')
const activities = shallowRef<GroupBuyActivityView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20
const statusFilter = ref('')

const statusOptions = [
  { label: '全部状态', value: '' },
  { label: '已上线 ACTIVE', value: 'ACTIVE' },
  { label: '草稿 DRAFT', value: 'DRAFT' },
  { label: '已暂停 PAUSED', value: 'PAUSED' },
  { label: '已结束 ENDED', value: 'ENDED' },
]

const createForm = reactive({
  title: '',
  merchantId: '',
  startAt: new Date(Date.now() - 60_000).toISOString().slice(0, 19) + 'Z',
  endAt: new Date(Date.now() + 86_400_000).toISOString().slice(0, 19) + 'Z',
  buyerEntryEnabled: false,
  status: 'ACTIVE' as GroupBuyActivityStatus,
})

const selectedActivity = shallowRef<GroupBuyActivityView | null>(null)
const configuredItems = shallowRef<GroupBuyItemView[]>([])
const itemForm = reactive({
  skuId: '',
  groupPriceCents: 9900,
  groupSize: '2',
  totalStock: '20',
  purchaseLimit: '2',
  groupValidMinutes: '30',
  sortOrder: '0',
  status: 'ACTIVE' as GroupBuyItemStatus,
})

const recordsLoading = ref(true)
const recordsError = ref('')
const records = shallowRef<GroupBuyGroupRecordView[]>([])
const recordsTotal = ref(0)
const recordsPage = ref(1)
const recordStatusFilter = ref('')
const recordActivityFilter = ref('')

const recordStatusOptions = [
  { label: '全部团状态', value: '' },
  { label: '待成团 PENDING', value: 'PENDING' },
  { label: '已成团 SUCCESS', value: 'SUCCESS' },
  { label: '失败 FAILED', value: 'FAILED' },
]

async function fetchActivities() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listGroupBuyActivities({
      status: (statusFilter.value || undefined) as GroupBuyActivityStatus | undefined,
      page: page.value,
      pageSize,
    })
    activities.value = res.items
    total.value = res.total
    if (!selectedActivity.value && res.items.length > 0) {
      selectedActivity.value = res.items[0]
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载拼团活动失败'
  } finally {
    loading.value = false
  }
}

async function fetchRecords() {
  recordsLoading.value = true
  recordsError.value = ''
  try {
    const res = await api.listGroupBuyGroups({
      status: (recordStatusFilter.value || undefined) as GroupBuyGroupStatus | undefined,
      activityId: recordActivityFilter.value.trim() || undefined,
      page: recordsPage.value,
      pageSize,
    })
    records.value = res.items
    recordsTotal.value = res.total
  } catch (error) {
    recordsError.value = error instanceof Error ? error.message : '加载拼团记录失败'
  } finally {
    recordsLoading.value = false
  }
}

async function handleCreateActivity() {
  if (!createForm.title.trim()) {
    toast.error('请填写活动标题')
    return
  }
  try {
    const created = await api.createGroupBuyActivity({
      title: createForm.title.trim(),
      merchantId: createForm.merchantId.trim() || null,
      startAt: createForm.startAt.trim(),
      endAt: createForm.endAt.trim(),
      buyerEntryEnabled: createForm.buyerEntryEnabled,
      status: createForm.status,
    })
    toast.success(`拼团活动创建成功 #${created.activity.id}`)
    createForm.title = ''
    selectedActivity.value = created.activity
    configuredItems.value = created.items
    await fetchActivities()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '创建拼团活动失败')
  }
}

async function handleToggleEntry(act: GroupBuyActivityView) {
  try {
    const updated = await api.updateGroupBuyActivity(act.id, {
      buyerEntryEnabled: !act.buyerEntryEnabled,
      version: act.version,
    })
    toast.success(updated.activity.buyerEntryEnabled ? '已开放买家拼团入口' : '已关闭买家拼团入口')
    if (selectedActivity.value?.id === act.id) {
      selectedActivity.value = updated.activity
      configuredItems.value = updated.items
    }
    await fetchActivities()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '更新入口开关失败')
  }
}

async function handleUpsertItem() {
  if (!selectedActivity.value) return
  if (!itemForm.skuId.trim()) {
    toast.error('请填写 SKU ID')
    return
  }
  try {
    const saved = await api.upsertGroupBuyItem(selectedActivity.value.id, {
      skuId: itemForm.skuId.trim(),
      groupPriceCents: itemForm.groupPriceCents,
      groupSize: Number(itemForm.groupSize),
      totalStock: Number(itemForm.totalStock),
      purchaseLimit: Number(itemForm.purchaseLimit),
      groupValidMinutes: Number(itemForm.groupValidMinutes),
      sortOrder: Number(itemForm.sortOrder),
      status: itemForm.status,
    })
    toast.success(`已配置拼团 SKU #${saved.skuId}`)
    configuredItems.value = [saved, ...configuredItems.value.filter((it) => it.skuId !== saved.skuId)]
    itemForm.skuId = ''
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '保存拼团 SKU 失败')
  }
}

function groupStatusLabel(status: GroupBuyGroupStatus): string {
  return status === 'PENDING' ? '待成团' : status === 'SUCCESS' ? '已成团' : '拼团失败'
}

function groupStatusVariant(status: GroupBuyGroupStatus): 'warning' | 'success' | 'danger' {
  return status === 'PENDING' ? 'warning' : status === 'SUCCESS' ? 'success' : 'danger'
}

function selectActivity(act: GroupBuyActivityView) {
  selectedActivity.value = act
  configuredItems.value = []
}

onMounted(() => {
  void fetchActivities()
  void fetchRecords()
})
</script>

<template>
  <div class="space-y-6" data-testid="admin-group-buy-view">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="flex items-center gap-2 text-xl font-semibold tracking-tight text-foreground">
          <Flame class="size-5 text-danger" />
          <span>拼团活动与记录</span>
        </h1>
        <p class="mt-0.5 text-xs text-muted-foreground">
          管理拼团活动时间、SKU 团价、成团人数、限购、有效期、库存与买家入口开关，并查看成团/失败记录。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <Select v-model="statusFilter" :options="statusOptions" class="w-36" @change="page = 1; fetchActivities()" />
        <Button type="button" variant="outline" size="sm" @click="fetchActivities(); fetchRecords()">
          <RefreshCw class="mr-1.5 size-3.5" /> 刷新
        </Button>
      </div>
    </div>

    <Card v-if="canWrite" class="rounded-2xl border border-border shadow-panel">
      <CardHeader>
        <CardTitle class="flex items-center gap-2 text-base">
          <Plus class="size-4 text-primary" />
          <span>新建拼团活动</span>
        </CardTitle>
        <CardDescription>买家入口默认关闭；创建后可再显式开启。</CardDescription>
      </CardHeader>
      <CardContent class="grid gap-3 sm:grid-cols-6">
        <div class="space-y-1 sm:col-span-2">
          <label class="text-xs font-medium">活动标题 *</label>
          <Input v-model="createForm.title" placeholder="例如：周末两人团" data-testid="group-buy-title-input" />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium">归属商户 ID</label>
          <Input v-model="createForm.merchantId" placeholder="留空或 0=平台全场" data-testid="group-buy-merchant-input" />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium">开始时间 (UTC)</label>
          <Input v-model="createForm.startAt" data-testid="group-buy-start-input" />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium">结束时间 (UTC)</label>
          <Input v-model="createForm.endAt" data-testid="group-buy-end-input" />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium">状态</label>
          <Select v-model="createForm.status" :options="statusOptions.slice(1)" data-testid="group-buy-status-select" />
        </div>
        <label class="flex items-center gap-2 text-xs sm:col-span-2">
          <input v-model="createForm.buyerEntryEnabled" type="checkbox" data-testid="group-buy-entry-checkbox" />
          创建时开放买家入口
        </label>
        <div class="flex items-end justify-end sm:col-span-4">
          <IdempotentButton data-testid="group-buy-create-btn" :action="handleCreateActivity">创建拼团活动</IdempotentButton>
        </div>
      </CardContent>
    </Card>

    <div v-if="loading" class="space-y-3"><Skeleton class="h-44 w-full rounded-2xl" /></div>
    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchActivities" />
    <EmptyState
      v-else-if="activities.length === 0"
      title="暂无拼团活动"
      description="请在上方创建拼团活动后配置团价 SKU。"
    />
    <Card v-else class="rounded-2xl border border-border shadow-panel">
      <CardHeader><CardTitle class="text-base">拼团活动列表 ({{ total }})</CardTitle></CardHeader>
      <CardContent class="p-0">
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>ID</TableHead>
              <TableHead>标题</TableHead>
              <TableHead>商户归属</TableHead>
              <TableHead>活动时段 (UTC)</TableHead>
              <TableHead>买家入口</TableHead>
              <TableHead>状态</TableHead>
              <TableHead class="text-right">操作</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="act in activities" :key="act.id" :data-testid="`group-buy-activity-${act.id}`">
              <TableCell class="font-mono text-xs">#{{ act.id }}</TableCell>
              <TableCell class="font-medium">{{ act.title }}</TableCell>
              <TableCell class="text-xs">
                <Badge variant="outline">{{ act.merchantId === '0' ? '平台全场 (0)' : `商户 #${act.merchantId}` }}</Badge>
              </TableCell>
              <TableCell class="text-xs text-muted-foreground">
                <UtcDateTime :value="act.startAt" /> ~ <UtcDateTime :value="act.endAt" />
              </TableCell>
              <TableCell>
                <Badge :variant="act.buyerEntryEnabled ? 'success' : 'neutral'">
                  {{ act.buyerEntryEnabled ? '已开启' : '默认关闭' }}
                </Badge>
              </TableCell>
              <TableCell><StatusBadge :status="act.status" /></TableCell>
              <TableCell class="text-right">
                <div class="inline-flex items-center gap-1.5">
                  <Button type="button" size="sm" variant="outline" @click="selectActivity(act)">配置 SKU</Button>
                  <Button
                    v-if="canWrite"
                    type="button"
                    size="sm"
                    variant="ghost"
                    :data-testid="`group-buy-entry-toggle-${act.id}`"
                    @click="handleToggleEntry(act)"
                  >
                    {{ act.buyerEntryEnabled ? '关闭入口' : '开放入口' }}
                  </Button>
                </div>
              </TableCell>
            </TableRow>
          </TableBody>
        </Table>
        <div class="p-4">
          <Pagination v-model:page="page" :total="total" :page-size="pageSize" @update:page="fetchActivities" />
        </div>
      </CardContent>
    </Card>

    <Card v-if="selectedActivity" class="rounded-2xl border border-primary/30 shadow-panel">
      <CardHeader>
        <CardTitle class="text-base">配置拼团 SKU — {{ selectedActivity.title }} (#{{ selectedActivity.id }})</CardTitle>
        <CardDescription>保存后同活动 SKU 幂等更新团价、成团人数、库存、限购与成团有效期。</CardDescription>
      </CardHeader>
      <CardContent class="space-y-4">
        <div v-if="canWrite" class="grid gap-3 sm:grid-cols-7">
          <div class="space-y-1">
            <label class="text-xs font-medium">SKU ID *</label>
            <Input v-model="itemForm.skuId" placeholder="SKU ID" data-testid="group-buy-item-sku-input" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium">拼团价（元）*</label>
            <MoneyInput v-model="itemForm.groupPriceCents" data-testid="group-buy-item-price-input" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium">成团人数</label>
            <Input v-model="itemForm.groupSize" type="number" min="2" data-testid="group-buy-item-size-input" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium">总库存</label>
            <Input v-model="itemForm.totalStock" type="number" min="1" data-testid="group-buy-item-stock-input" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium">每人限购</label>
            <Input v-model="itemForm.purchaseLimit" type="number" min="1" data-testid="group-buy-item-limit-input" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium">有效期(分钟)</label>
            <Input v-model="itemForm.groupValidMinutes" type="number" min="1" data-testid="group-buy-item-valid-input" />
          </div>
          <div class="flex items-end">
            <IdempotentButton class="w-full" data-testid="group-buy-item-save-btn" :action="handleUpsertItem">保存 SKU</IdempotentButton>
          </div>
        </div>
        <div v-if="configuredItems.length > 0" class="rounded-xl border border-border">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>SKU</TableHead>
                <TableHead>团价</TableHead>
                <TableHead>人数 / 限购</TableHead>
                <TableHead>总库存 / 剩余</TableHead>
                <TableHead>有效期</TableHead>
                <TableHead>状态</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="item in configuredItems" :key="item.id">
                <TableCell class="font-mono text-xs">#{{ item.skuId }}</TableCell>
                <TableCell><MoneyText :cents="item.groupPriceCents" class="font-semibold text-danger" /></TableCell>
                <TableCell class="text-xs tabular-nums">{{ item.groupSize }} 人 / 限购 {{ item.purchaseLimit }}</TableCell>
                <TableCell class="text-xs tabular-nums">{{ item.totalStock }} / {{ item.remainingStock }}</TableCell>
                <TableCell class="text-xs">{{ item.groupValidMinutes }} 分钟</TableCell>
                <TableCell><StatusBadge :status="item.status" /></TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </div>
      </CardContent>
    </Card>

    <Card class="rounded-2xl border border-border shadow-panel" data-testid="group-buy-records-card">
      <CardHeader class="flex flex-wrap items-center justify-between gap-2">
        <div>
          <CardTitle class="text-base">拼团实例记录 ({{ recordsTotal }})</CardTitle>
          <CardDescription>展示待成团、已成团与失败团的成员进度、到期时间与失败原因。</CardDescription>
        </div>
        <div class="flex flex-wrap items-center gap-2">
          <Input v-model="recordActivityFilter" placeholder="按活动 ID 筛选" class="h-9 w-32" @change="recordsPage = 1; fetchRecords()" />
          <Select v-model="recordStatusFilter" :options="recordStatusOptions" class="w-40" @change="recordsPage = 1; fetchRecords()" />
          <Button type="button" size="sm" variant="outline" @click="fetchRecords"><RefreshCw class="size-3.5" /></Button>
        </div>
      </CardHeader>
      <CardContent class="p-0">
        <div v-if="recordsLoading" class="p-4"><Skeleton class="h-32 w-full" /></div>
        <ErrorState v-else-if="recordsError" :message="recordsError" @retry="fetchRecords" />
        <EmptyState v-else-if="records.length === 0" title="暂无拼团记录" description="用户开团或参团后将在此展示。" />
        <template v-else>
          <Table data-testid="group-buy-records-table">
            <TableHeader>
              <TableRow>
                <TableHead>团号</TableHead>
                <TableHead>活动 / SKU</TableHead>
                <TableHead>商户</TableHead>
                <TableHead>成团进度</TableHead>
                <TableHead>团价</TableHead>
                <TableHead>到期时间</TableHead>
                <TableHead>状态</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="rec in records" :key="rec.id" :data-testid="`group-buy-record-${rec.groupNo}`">
                <TableCell class="font-mono text-xs">{{ rec.groupNo }}</TableCell>
                <TableCell class="text-xs">
                  <div class="font-medium text-foreground">{{ rec.activityTitle }}</div>
                  <div class="text-muted-foreground">{{ rec.spuTitle }} · {{ rec.skuName }}</div>
                </TableCell>
                <TableCell class="text-xs">#{{ rec.merchantId }}</TableCell>
                <TableCell class="text-xs tabular-nums">
                  参与 {{ rec.joinedMembers }}/{{ rec.requiredMembers }} · 实付 {{ rec.paidMembers }}
                </TableCell>
                <TableCell><MoneyText :cents="rec.groupPriceCents" class="text-xs font-semibold" /></TableCell>
                <TableCell class="text-xs text-muted-foreground"><UtcDateTime :value="rec.expiresAt" /></TableCell>
                <TableCell>
                  <div class="space-y-1">
                    <Badge :variant="groupStatusVariant(rec.status)">{{ groupStatusLabel(rec.status) }}</Badge>
                    <div v-if="rec.failureReason" class="text-[11px] text-danger">{{ rec.failureReason }}</div>
                  </div>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
          <div class="p-4">
            <Pagination v-model:page="recordsPage" :total="recordsTotal" :page-size="pageSize" @update:page="fetchRecords" />
          </div>
        </template>
      </CardContent>
    </Card>
  </div>
</template>
