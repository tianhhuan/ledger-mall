<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { Info, Pencil, Plus, RefreshCw, Trash2 } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Badge,
  BpsInput,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  ConfirmDialog,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  EmptyState,
  ErrorState,
  IdempotentButton,
  Input,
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
import type { CategoryView } from '@/api/adminClient'
import {
  createB2b2cAdminApi,
  type CategoryCommissionView,
  type MerchantView,
} from '@/api/b2b2cApi'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const coreApi = getAdminApi()
const b2b2cApi = createB2b2cAdminApi()

const merchants = shallowRef<MerchantView[]>([])
const categories = shallowRef<CategoryView[]>([])
const selectedMerchantId = ref('')

const loading = ref(false)
const errorMessage = ref('')
const overrides = shallowRef<CategoryCommissionView[]>([])

const canWrite = computed(() => auth.hasPermission('mall:merchant:write'))
const selectedMerchant = computed(() =>
  merchants.value.find((m) => m.merchantId === selectedMerchantId.value) ?? null,
)
const categoryMap = computed(() => new Map(categories.value.map((c) => [c.id, c])))

const editOpen = ref(false)
const editError = ref('')
const form = reactive({
  categoryId: '',
  commissionBps: 1200 as number | null,
  status: 'ACTIVE' as 'ACTIVE' | 'DISABLED',
  remark: '',
})

const deleteOpen = ref(false)
const deleteTarget = ref<CategoryCommissionView | null>(null)

function formatBpsPercent(bps: number | null | undefined): string {
  if (bps === null || bps === undefined) return '—'
  const whole = Math.floor(bps / 100)
  const frac = String(bps % 100).padStart(2, '0')
  return `${whole}.${frac}%`
}

async function loadBaseOptions() {
  try {
    const [mPage, cats] = await Promise.all([
      b2b2cApi.listMerchants({ page: 1, pageSize: 100 }),
      auth.hasPermission('mall:category:read') ? coreApi.listCategories() : Promise.resolve([]),
    ])
    merchants.value = mPage.items
    categories.value = cats
    if (!selectedMerchantId.value && mPage.items[0]) {
      selectedMerchantId.value = mPage.items[0].merchantId
    }
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载商户与类目选项失败'
  }
}

async function fetchOverrides() {
  if (!selectedMerchantId.value) {
    overrides.value = []
    return
  }
  loading.value = true
  errorMessage.value = ''
  try {
    overrides.value = await b2b2cApi.listCategoryCommissions(selectedMerchantId.value)
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载类目抽佣覆写失败'
  } finally {
    loading.value = false
  }
}

function openAddModal() {
  editError.value = ''
  form.categoryId = categories.value[0]?.id ?? ''
  form.commissionBps = 1200
  form.status = 'ACTIVE'
  form.remark = ''
  editOpen.value = true
}

function openEditModal(row: CategoryCommissionView) {
  editError.value = ''
  form.categoryId = row.categoryId
  form.commissionBps = row.commissionBps
  form.status = row.status
  form.remark = row.remark ?? ''
  editOpen.value = true
}

async function handleSaveOverride() {
  if (!selectedMerchantId.value) return
  editError.value = ''
  if (!form.categoryId) {
    editError.value = '请选择商品类目'
    return
  }
  if (form.commissionBps === null || form.commissionBps < 0 || form.commissionBps > 5000) {
    editError.value = '抽佣基点需在 0 ~ 5000 之间'
    return
  }
  try {
    await b2b2cApi.upsertCategoryCommission(selectedMerchantId.value, form.categoryId, {
      commissionBps: form.commissionBps,
      status: form.status,
      remark: form.remark.trim() || undefined,
    })
    toast.success('类目抽佣覆写已保存')
    editOpen.value = false
    await fetchOverrides()
  } catch (error) {
    if (error instanceof ApiError) {
      editError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    editError.value = error instanceof Error ? error.message : '保存类目抽佣失败'
  }
}

function promptDelete(row: CategoryCommissionView) {
  deleteTarget.value = row
  deleteOpen.value = true
}

async function handleDelete() {
  if (!selectedMerchantId.value || !deleteTarget.value) return
  await b2b2cApi.deleteCategoryCommission(selectedMerchantId.value, deleteTarget.value.categoryId)
  toast.success('类目抽佣覆写已删除，将回退至商户默认费率')
  await fetchOverrides()
}

onMounted(async () => {
  await loadBaseOptions()
  if (selectedMerchantId.value) {
    await fetchOverrides()
  }
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">商户 × 类目多级抽佣管理</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          精细化配置指定商户在特定类目下的专属抽佣率（bps），支持实时覆写与删除回退。
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2.5">
        <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchOverrides">
          <RefreshCw :class="{ 'animate-spin': loading }" />
          刷新规则
        </Button>
        <Button
          v-if="canWrite && selectedMerchantId"
          type="button"
          size="sm"
          data-testid="add-commission-btn"
          @click="openAddModal"
        >
          <Plus class="size-4" />
          新增类目覆写
        </Button>
      </div>
    </div>

    <!-- Priority Notice Banner -->
    <div
      class="flex items-start gap-3 rounded-xl border border-info/30 bg-info/10 px-4 py-3 text-sm text-info"
      data-testid="commission-priority-banner"
    >
      <Info class="mt-0.5 size-4 shrink-0" />
      <div>
        <p class="font-medium">三级抽佣费率解析优先级</p>
        <p class="mt-0.5 text-xs opacity-90">
          类目覆写（ACTIVE） &gt; 商户默认费率（当前选中商户默认：
          {{ selectedMerchant?.defaultCommissionBps ?? '—' }} bps） &gt; 500 bps 平台兜底
        </p>
      </div>
    </div>

    <!-- Merchant Selector -->
    <Card>
      <CardContent class="flex flex-wrap items-center justify-between gap-4 p-4">
        <div class="flex flex-wrap items-center gap-3">
          <label class="text-xs font-medium text-foreground">目标商户</label>
          <Select
            v-model="selectedMerchantId"
            class="w-72"
            data-testid="commission-merchant-select"
            @change="fetchOverrides"
          >
            <option value="" disabled>请选择商户</option>
            <option v-for="m in merchants" :key="m.merchantId" :value="m.merchantId">
              {{ m.merchantId }} · {{ m.merchantName }} ({{ m.merchantCode }})
            </option>
          </Select>
        </div>

        <div v-if="selectedMerchant" class="flex items-center gap-2 text-xs text-muted-foreground">
          <span>商户默认抽佣：</span>
          <Badge variant="outline" class="font-mono">
            {{ selectedMerchant.defaultCommissionBps ?? 500 }} bps
            ({{ formatBpsPercent(selectedMerchant.defaultCommissionBps ?? 500) }})
          </Badge>
        </div>
      </CardContent>
    </Card>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="fetchOverrides" />

    <Card v-else>
      <CardHeader>
        <CardTitle>类目抽佣覆写列表</CardTitle>
        <CardDescription>共 {{ overrides.length }} 条类目差异化抽佣规则</CardDescription>
      </CardHeader>

      <CardContent class="p-0">
        <div v-if="loading" class="space-y-2 p-5">
          <Skeleton v-for="i in 3" :key="i" class="h-12 w-full" />
        </div>

        <div v-else-if="overrides.length === 0" class="p-5">
          <EmptyState
            title="暂无类目覆写规则"
            description="该商户当前所有类目均按其默认抽佣费率执行；点击右上角可配置专属类目费率。"
          />
        </div>

        <div v-else class="overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>类目</TableHead>
                <TableHead>抽佣基点 / 比例</TableHead>
                <TableHead>状态</TableHead>
                <TableHead>备注</TableHead>
                <TableHead>更新时间</TableHead>
                <TableHead v-if="canWrite" class="text-right">操作</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="row in overrides" :key="row.id" :data-testid="`commission-row-${row.categoryId}`">
                <TableCell>
                  <p class="font-medium text-foreground">
                    {{ categoryMap.get(row.categoryId)?.name ?? `类目 #${row.categoryId}` }}
                  </p>
                  <p class="font-mono text-xs text-muted-foreground">
                    ID {{ row.categoryId }}
                    <span v-if="categoryMap.get(row.categoryId)">
                      · {{ categoryMap.get(row.categoryId)?.categoryCode }}
                    </span>
                  </p>
                </TableCell>
                <TableCell class="tabular-nums">
                  <span class="font-semibold text-foreground">{{ row.commissionBps }} bps</span>
                  <span class="ml-1.5 text-xs text-muted-foreground">({{ formatBpsPercent(row.commissionBps) }})</span>
                </TableCell>
                <TableCell>
                  <StatusBadge :status="row.status" />
                </TableCell>
                <TableCell class="text-xs text-muted-foreground">{{ row.remark || '—' }}</TableCell>
                <TableCell>
                  <UtcDateTime :value="row.updatedAt" />
                </TableCell>
                <TableCell v-if="canWrite" class="text-right">
                  <div class="inline-flex items-center gap-1.5">
                    <Button type="button" variant="ghost" size="sm" class="h-8 px-2 text-xs" @click="openEditModal(row)">
                      <Pencil class="size-3.5" />
                      修改
                    </Button>
                    <Button
                      type="button"
                      variant="ghost"
                      size="sm"
                      class="h-8 px-2 text-xs text-danger"
                      @click="promptDelete(row)"
                    >
                      <Trash2 class="size-3.5" />
                      删除
                    </Button>
                  </div>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </div>
      </CardContent>
    </Card>

    <!-- Upsert Modal -->
    <Dialog v-model:open="editOpen">
      <DialogContent>
        <DialogHeader>
          <DialogTitle class="text-base font-semibold">配置类目专属抽佣</DialogTitle>
          <DialogDescription class="text-xs text-muted-foreground">
            商户：{{ selectedMerchant?.merchantName }} (ID {{ selectedMerchantId }})
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4">
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">目标类目 *</label>
            <Select v-model="form.categoryId" data-testid="commission-category-select">
              <option value="" disabled>请选择类目</option>
              <option v-for="cat in categories" :key="cat.id" :value="cat.id">
                {{ cat.name }} ({{ cat.categoryCode }} · L{{ cat.level }})
              </option>
            </Select>
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">抽佣费率 (bps, 0 ~ 5000) *</label>
            <BpsInput v-model="form.commissionBps" :min="0" :max="5000" data-testid="commission-bps-input" />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">状态</label>
            <Select
              v-model="form.status"
              :options="[
                { label: '启用中 (ACTIVE)', value: 'ACTIVE' },
                { label: '已停用 (DISABLED)', value: 'DISABLED' },
              ]"
            />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">备注</label>
            <Input v-model="form.remark" placeholder="例如 3C 数码类目特约费率" />
          </div>

          <p
            v-if="editError"
            role="alert"
            class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ editError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="editOpen = false">取消</Button>
          <IdempotentButton data-testid="commission-save-submit" :action="handleSaveOverride">
            保存覆写
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <ConfirmDialog
      v-model:open="deleteOpen"
      title="删除类目抽佣覆写？"
      description="删除后该商户在此类目下的订单将回退至商户默认抽佣费率。"
      tone="danger"
      confirm-text="确认删除"
      :on-confirm="handleDelete"
    />
  </div>
</template>
