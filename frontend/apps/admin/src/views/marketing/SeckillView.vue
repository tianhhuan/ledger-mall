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
  SeckillActivityStatus,
  SeckillActivityView,
  SeckillItemStatus,
  SeckillItemView,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const api = getAdminApi()

const canWrite = computed(() => auth.hasPermission('mall:seckill:write'))
const loading = ref(true)
const errorMessage = ref('')
const activities = shallowRef<SeckillActivityView[]>([])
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
  status: 'ACTIVE' as SeckillActivityStatus,
})

const selectedActivity = shallowRef<SeckillActivityView | null>(null)
const configuredItems = shallowRef<SeckillItemView[]>([])

const itemForm = reactive({
  skuId: '',
  seckillPriceCents: 9900,
  totalStock: '20',
  onceLimit: '2',
  userTotalLimit: '5',
  sortOrder: '0',
  status: 'ACTIVE' as SeckillItemStatus,
})

async function fetchActivities() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listSeckillActivities({
      status: (statusFilter.value || undefined) as SeckillActivityStatus | undefined,
      page: page.value,
      pageSize,
    })
    activities.value = res.items
    total.value = res.total
    if (!selectedActivity.value && res.items.length > 0) {
      selectedActivity.value = res.items[0]
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载秒杀活动失败'
  } finally {
    loading.value = false
  }
}

async function handleCreateActivity() {
  if (!createForm.title.trim()) {
    toast.error('请填写活动标题')
    return
  }
  try {
    const created = await api.createSeckillActivity({
      title: createForm.title.trim(),
      merchantId: createForm.merchantId.trim() || null,
      startAt: createForm.startAt.trim(),
      endAt: createForm.endAt.trim(),
      status: createForm.status,
    })
    toast.success(`秒杀活动创建成功 #${created.activity.id}`)
    createForm.title = ''
    selectedActivity.value = created.activity
    configuredItems.value = created.items
    await fetchActivities()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '创建秒杀活动失败')
  }
}

async function handleToggleStatus(act: SeckillActivityView, nextStatus: SeckillActivityStatus) {
  try {
    const updated = await api.updateSeckillActivity(act.id, {
      status: nextStatus,
      version: act.version,
    })
    toast.success(`活动状态已切换为 ${nextStatus}`)
    if (selectedActivity.value?.id === act.id) {
      selectedActivity.value = updated.activity
      configuredItems.value = updated.items
    }
    await fetchActivities()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '更新状态失败')
  }
}

async function handleUpsertItem() {
  if (!selectedActivity.value) return
  if (!itemForm.skuId.trim()) {
    toast.error('请填写 SKU ID')
    return
  }
  try {
    const saved = await api.upsertSeckillItem(selectedActivity.value.id, {
      skuId: itemForm.skuId.trim(),
      seckillPriceCents: itemForm.seckillPriceCents,
      totalStock: Number(itemForm.totalStock),
      onceLimit: Number(itemForm.onceLimit),
      userTotalLimit: Number(itemForm.userTotalLimit),
      sortOrder: Number(itemForm.sortOrder),
      status: itemForm.status,
    })
    toast.success(`已配置秒杀 SKU #${saved.skuId}，库存与限购已预热至 Redis`)
    configuredItems.value = [
      saved,
      ...configuredItems.value.filter((it) => it.skuId !== saved.skuId),
    ]
    itemForm.skuId = ''
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '保存秒杀 SKU 失败')
  }
}

onMounted(() => {
  void fetchActivities()
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 class="flex items-center gap-2 text-xl font-semibold tracking-tight text-foreground">
          <Flame class="size-5 text-primary" />
          <span>限时秒杀活动管理</span>
        </h1>
        <p class="mt-0.5 text-xs text-muted-foreground">
          Redis Lua 原子限购防超卖（单笔限购 / 累计限购 / 实时库存），秒杀订单自动禁止叠加优惠券与积分且不参与分销。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <Select v-model="statusFilter" :options="statusOptions" class="w-36" @change="page = 1; fetchActivities()" />
        <Button type="button" variant="outline" size="sm" @click="fetchActivities">
          <RefreshCw class="mr-1.5 size-3.5" /> 刷新
        </Button>
      </div>
    </div>

    <!-- Create Activity Form -->
    <Card v-if="canWrite" class="rounded-2xl border border-border shadow-panel">
      <CardHeader>
        <CardTitle class="flex items-center gap-2 text-base">
          <Plus class="size-4 text-primary" />
          <span>新建秒杀活动</span>
        </CardTitle>
        <CardDescription>平台管理员可留空商户 ID 创建全场活动（merchantId=0），自营模式自动归属自营店铺。</CardDescription>
      </CardHeader>
      <CardContent class="grid gap-3 sm:grid-cols-5">
        <div class="space-y-1 sm:col-span-2">
          <label class="text-xs font-medium">活动标题 *</label>
          <Input v-model="createForm.title" placeholder="例如：整点限时秒杀" data-testid="seckill-title-input" />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium">归属商户 ID（选填）</label>
          <Input v-model="createForm.merchantId" placeholder="留空或 0=平台全场" data-testid="seckill-merchant-input" />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium">开始时间 (UTC)</label>
          <Input v-model="createForm.startAt" data-testid="seckill-start-input" />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium">结束时间 (UTC)</label>
          <Input v-model="createForm.endAt" data-testid="seckill-end-input" />
        </div>
        <div class="flex items-end justify-end sm:col-span-5">
          <IdempotentButton data-testid="seckill-create-btn" :action="handleCreateActivity">
            创建秒杀活动
          </IdempotentButton>
        </div>
      </CardContent>
    </Card>

    <div v-if="loading" class="space-y-3">
      <Skeleton class="h-44 w-full rounded-2xl" />
    </div>
    <ErrorState v-else-if="errorMessage" :message="errorMessage" @retry="fetchActivities" />
    <EmptyState
      v-else-if="activities.length === 0"
      title="暂无秒杀活动"
      description="请在上方创建秒杀活动后配置秒杀 SKU 库存与限购规则。"
    />
    <Card v-else class="rounded-2xl border border-border shadow-panel">
      <CardHeader>
        <CardTitle class="text-base">秒杀活动列表 ({{ total }})</CardTitle>
      </CardHeader>
      <CardContent class="p-0">
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>ID</TableHead>
              <TableHead>标题</TableHead>
              <TableHead>商户归属</TableHead>
              <TableHead>活动时段 (UTC)</TableHead>
              <TableHead>状态</TableHead>
              <TableHead class="text-right">操作</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="act in activities" :key="act.id">
              <TableCell class="font-mono text-xs">#{{ act.id }}</TableCell>
              <TableCell class="font-medium">{{ act.title }}</TableCell>
              <TableCell class="text-xs">
                <Badge variant="outline">{{ act.merchantId === '0' ? '平台全场 (0)' : `商户 #${act.merchantId}` }}</Badge>
              </TableCell>
              <TableCell class="text-xs text-muted-foreground">
                <UtcDateTime :value="act.startAt" /> ~ <UtcDateTime :value="act.endAt" />
              </TableCell>
              <TableCell><StatusBadge :status="act.status" /></TableCell>
              <TableCell class="text-right">
                <div class="inline-flex items-center gap-1.5">
                  <Button type="button" size="sm" variant="outline" @click="selectedActivity = act">
                    配置 SKU
                  </Button>
                  <Button
                    v-if="canWrite && act.status === 'ACTIVE'"
                    type="button"
                    size="sm"
                    variant="ghost"
                    @click="handleToggleStatus(act, 'PAUSED')"
                  >
                    暂停
                  </Button>
                  <Button
                    v-else-if="canWrite && act.status !== 'ENDED'"
                    type="button"
                    size="sm"
                    variant="ghost"
                    @click="handleToggleStatus(act, 'ACTIVE')"
                  >
                    启用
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

    <!-- SKU Configuration Drawer/Card -->
    <Card v-if="selectedActivity" class="rounded-2xl border border-primary/30 shadow-panel">
      <CardHeader>
        <CardTitle class="text-base">
          配置秒杀商品 SKU — {{ selectedActivity.title }} (#{{ selectedActivity.id }})
        </CardTitle>
        <CardDescription>保存后自动将库存写入 Redis Key 并启用 Lua 原子预占与退款回滚。</CardDescription>
      </CardHeader>
      <CardContent class="space-y-4">
        <div v-if="canWrite" class="grid gap-3 sm:grid-cols-6">
          <div class="space-y-1">
            <label class="text-xs font-medium">SKU ID *</label>
            <Input v-model="itemForm.skuId" placeholder="SKU ID" data-testid="seckill-item-sku-input" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium">秒杀价（元）*</label>
            <MoneyInput v-model="itemForm.seckillPriceCents" data-testid="seckill-item-price-input" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium">活动总库存</label>
            <Input v-model="itemForm.totalStock" type="number" min="1" data-testid="seckill-item-stock-input" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium">单笔限购</label>
            <Input v-model="itemForm.onceLimit" type="number" min="1" data-testid="seckill-item-once-input" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium">用户累计限购</label>
            <Input v-model="itemForm.userTotalLimit" type="number" min="1" data-testid="seckill-item-user-limit-input" />
          </div>
          <div class="flex items-end">
            <IdempotentButton class="w-full" data-testid="seckill-item-save-btn" :action="handleUpsertItem">
              保存并预热
            </IdempotentButton>
          </div>
        </div>

        <div v-if="configuredItems.length > 0" class="rounded-xl border border-border">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>SKU</TableHead>
                <TableHead>秒杀价</TableHead>
                <TableHead>总库存 / 剩余</TableHead>
                <TableHead>限购规则</TableHead>
                <TableHead>状态</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="item in configuredItems" :key="item.id">
                <TableCell class="font-mono text-xs">#{{ item.skuId }}</TableCell>
                <TableCell><MoneyText :cents="item.seckillPriceCents" class="font-semibold text-primary" /></TableCell>
                <TableCell class="text-xs tabular-nums">{{ item.totalStock }} / {{ item.remainingStock }}</TableCell>
                <TableCell class="text-xs tabular-nums">单笔≤{{ item.onceLimit }} · 累计≤{{ item.userTotalLimit }}</TableCell>
                <TableCell><StatusBadge :status="item.status" /></TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </div>
      </CardContent>
    </Card>
  </div>
</template>
