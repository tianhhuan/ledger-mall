<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { Boxes, CheckCircle2, Package, Pencil, Plus, RefreshCw, Send } from '@lucide/vue'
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
  AuditStatus,
  CategoryView,
  SaleStatus,
  SearchRebuildJobView,
  ShippingTemplateDetailView,
  SpuDetailView,
  SpuView,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'
import SpuCreateDialog from './SpuCreateDialog.vue'
import SpuEditDialog from './SpuEditDialog.vue'
import SpuAuditDialog from './SpuAuditDialog.vue'
import SpuDetailDrawer from './SpuDetailDrawer.vue'

const api = getAdminApi()
const auth = useAuthStore()

const loading = ref(true)
const errorMessage = ref('')
const spus = shallowRef<SpuView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20

const categories = shallowRef<CategoryView[]>([])
const shippingTemplates = shallowRef<ShippingTemplateDetailView[]>([])

const filters = reactive({
  saleStatus: '' as '' | SaleStatus,
  auditStatus: '' as '' | AuditStatus,
  categoryId: '',
  merchantId: '',
  keyword: '',
})

const canWrite = computed(() => auth.hasPermission('mall:product:write'))
const canAudit = computed(() => auth.hasPermission('mall:product:audit'))
const canSearchRead = computed(() => auth.hasPermission('mall:search:read'))
const canSearchWrite = computed(() => auth.hasPermission('mall:search:write'))
const categoryMap = computed(() => new Map(categories.value.map((c) => [c.id, c])))

const searchEngine = ref<string>('MYSQL')
const latestRebuildJob = ref<SearchRebuildJobView | null>(null)
const rebuilding = ref(false)

async function fetchSearchRebuildStatus() {
  if (!canSearchRead.value) return
  try {
    const res = await api.listSearchRebuildJobs({ page: 1, pageSize: 1 })
    searchEngine.value = res.engine
    latestRebuildJob.value = res.items[0] ?? null
  } catch {
    // ignore if module disabled
  }
}

async function triggerSearchRebuild() {
  if (rebuilding.value) return
  rebuilding.value = true
  try {
    const job = await api.triggerSearchRebuild({ idempotencyKey: `ui-${Date.now()}` })
    latestRebuildJob.value = job
    searchEngine.value = job.engine
    toast.success(`已触发全量索引重建 (${job.jobNo})`)
    setTimeout(() => void fetchSearchRebuildStatus(), 1500)
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '触发索引重建失败')
  } finally {
    rebuilding.value = false
  }
}

const createOpen = ref(false)
const editOpen = ref(false)
const editTarget = ref<SpuView | null>(null)
const auditOpen = ref(false)
const auditTarget = ref<SpuView | null>(null)
const auditInitialDecision = ref<'APPROVED' | 'REJECTED'>('APPROVED')

const detailOpen = ref(false)
const detailSpuId = ref<string | null>(null)
const externalDetail = shallowRef<SpuDetailView | null>(null)

async function fetchSupportOptions() {
  try {
    const [cats, sps] = await Promise.all([
      api.listCategories(),
      auth.hasPermission('mall:shipping:read')
        ? api.listShippingTemplates({ page: 1, pageSize: 100 })
        : Promise.resolve({ items: [], total: 0, page: 1, pageSize: 100 }),
    ])
    categories.value = cats
    shippingTemplates.value = sps.items
  } catch {
    // Non-fatal; individual errors surface in main fetch
  }
}

async function fetchSpus() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listSpus({
      page: page.value,
      pageSize,
      saleStatus: filters.saleStatus || undefined,
      auditStatus: filters.auditStatus || undefined,
      categoryId: filters.categoryId || undefined,
      merchantId: filters.merchantId.trim() || undefined,
      keyword: filters.keyword.trim() || undefined,
    })
    spus.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '加载商品列表失败'
  } finally {
    loading.value = false
  }
}

function applyFilters() {
  page.value = 1
  void fetchSpus()
}

function resetFilters() {
  filters.saleStatus = ''
  filters.auditStatus = ''
  filters.categoryId = ''
  filters.merchantId = ''
  filters.keyword = ''
  page.value = 1
  void fetchSpus()
}

function openEditModal(spu: SpuView) {
  editTarget.value = spu
  editOpen.value = true
}

function openAuditModal(spu: SpuView, decision: 'APPROVED' | 'REJECTED' = 'APPROVED') {
  auditTarget.value = spu
  auditInitialDecision.value = decision
  auditOpen.value = true
}

function openSpuDetail(spu: SpuView) {
  detailSpuId.value = spu.id
  detailOpen.value = true
}

async function handleSpuUpdated(spuId: string) {
  await fetchSpus()
  if (detailOpen.value && detailSpuId.value === spuId) {
    externalDetail.value = await api.getSpu(spuId)
  }
}

async function handleSpuAudited(res: SpuDetailView) {
  await fetchSpus()
  if (detailOpen.value && detailSpuId.value === res.spu.id) {
    externalDetail.value = res
  }
}

async function handlePublish(spu: SpuView) {
  try {
    const res = await api.publishSpu(spu.id)
    const msg =
      res.spu.auditStatus === 'APPROVED'
        ? `商品「${spu.title}」已自动通过并上架`
        : `商品「${spu.title}」已提交审核`
    toast.success(msg)
    await fetchSpus()
    if (detailOpen.value && detailSpuId.value === spu.id) {
      externalDetail.value = res
    }
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '提交发布失败')
  }
}

async function handleToggleSale(spu: SpuView) {
  const target = spu.saleStatus === 'ON_SALE' ? 'OFF_SALE' : 'ON_SALE'
  try {
    const res = await api.changeSpuSaleStatus(spu.id, { saleStatus: target })
    toast.success(`商品「${spu.title}」已${target === 'ON_SALE' ? '上架' : '下架'}`)
    await fetchSpus()
    if (detailOpen.value && detailSpuId.value === spu.id) {
      externalDetail.value = res
    }
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '切换上下架状态失败')
  }
}

async function handleForceOffShelf(spu: SpuView) {
  try {
    const res = await api.changeSpuSaleStatus(spu.id, { saleStatus: 'FORCE_OFF_SHELF' })
    toast.success(`商品「${spu.title}」已强制违规下架 (FORCE_OFF_SHELF)`)
    await fetchSpus()
    if (detailOpen.value && detailSpuId.value === spu.id) {
      externalDetail.value = res
    }
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '强制下架失败')
  }
}

onMounted(async () => {
  await fetchSupportOptions()
  await Promise.all([fetchSpus(), fetchSearchRebuildStatus()])
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">商品与库存中心</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          管理全平台 SPU/SKU、上下架与合规审核，并按 SKU 查看库存预占及变动流水。
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2.5">
        <Badge v-if="canSearchRead" variant="outline" class="font-mono text-xs">
          检索引擎: {{ searchEngine }}
        </Badge>
        <Button
          v-if="canSearchWrite"
          type="button"
          variant="outline"
          size="sm"
          :disabled="rebuilding"
          data-testid="search-rebuild-btn"
          @click="triggerSearchRebuild"
        >
          <RefreshCw :class="{ 'animate-spin': rebuilding }" />
          重建搜索索引
        </Button>
        <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchSpus">
          <RefreshCw :class="{ 'animate-spin': loading }" />
          刷新列表
        </Button>
        <Button
          v-if="canWrite"
          type="button"
          size="sm"
          data-testid="create-spu-btn"
          @click="createOpen = true"
        >
          <Plus class="size-4" />
          新建 SPU
        </Button>
      </div>
    </div>

    <Card>
      <CardContent class="grid gap-3 p-4 sm:grid-cols-2 lg:grid-cols-6">
        <Input v-model="filters.keyword" placeholder="搜索标题 / 编码" @keyup.enter="applyFilters" />
        <Select
          v-model="filters.saleStatus"
          :options="[
            { label: '全部销售状态', value: '' },
            { label: '草稿 (DRAFT)', value: 'DRAFT' },
            { label: '在售中 (ON_SALE)', value: 'ON_SALE' },
            { label: '已下架 (OFF_SALE)', value: 'OFF_SALE' },
            { label: '强制下架 (FORCE_OFF_SHELF)', value: 'FORCE_OFF_SHELF' },
          ]"
        />
        <Select
          v-model="filters.auditStatus"
          :options="[
            { label: '全部审核状态', value: '' },
            { label: '待审核 (PENDING)', value: 'PENDING' },
            { label: '已通过 (APPROVED)', value: 'APPROVED' },
            { label: '已驳回 (REJECTED)', value: 'REJECTED' },
            { label: '未提审 (NOT_SUBMITTED)', value: 'NOT_SUBMITTED' },
          ]"
        />
        <Select v-model="filters.categoryId">
          <option value="">全部类目</option>
          <option v-for="cat in categories" :key="cat.id" :value="cat.id">
            {{ cat.name }} ({{ cat.categoryCode }})
          </option>
        </Select>
        <Input v-model="filters.merchantId" placeholder="商户 ID (可选)" @keyup.enter="applyFilters" />
        <div class="flex items-center gap-2">
          <Button type="button" size="sm" class="flex-1" @click="applyFilters">筛选</Button>
          <Button type="button" variant="outline" size="sm" @click="resetFilters">重置</Button>
        </div>
      </CardContent>
    </Card>

    <ErrorState v-if="errorMessage && !loading" :message="errorMessage" @retry="fetchSpus" />

    <Card v-else>
      <CardHeader>
        <CardTitle>商品列表</CardTitle>
        <CardDescription>共 {{ total }} 个 SPU</CardDescription>
      </CardHeader>

      <CardContent class="p-0">
        <div v-if="loading" class="space-y-2 p-5">
          <Skeleton v-for="i in 4" :key="i" class="h-12 w-full" />
        </div>

        <div v-else-if="spus.length === 0" class="p-5">
          <EmptyState title="暂无符合条件的商品" description="点击「新建 SPU」或调整筛选条件查看商品。">
            <template #icon><Package class="size-5" /></template>
          </EmptyState>
        </div>

        <div v-else class="overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>SPU 编码 / 标题</TableHead>
                <TableHead>类目 / 类型</TableHead>
                <TableHead>商户 ID</TableHead>
                <TableHead class="text-right">价格区间</TableHead>
                <TableHead>销售状态</TableHead>
                <TableHead>审核状态</TableHead>
                <TableHead>更新时间</TableHead>
                <TableHead class="text-right">操作</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="item in spus" :key="item.id">
                <TableCell>
                  <p class="font-medium text-foreground">{{ item.title }}</p>
                  <p class="font-mono text-xs text-muted-foreground">{{ item.spuCode }}</p>
                </TableCell>
                <TableCell>
                  <p class="text-sm text-foreground">{{ categoryMap.get(item.categoryId)?.name ?? item.categoryId }}</p>
                  <Badge variant="outline" class="mt-0.5 text-[10px]">{{ item.itemType }}</Badge>
                </TableCell>
                <TableCell class="font-mono text-xs text-muted-foreground">
                  {{ item.merchantId === '0' ? '自营 (0)' : item.merchantId }}
                </TableCell>
                <TableCell class="text-right">
                  <MoneyText :cents="item.minPriceCents" />
                  <span v-if="item.maxPriceCents !== item.minPriceCents" class="text-xs text-muted-foreground">
                    ~ <MoneyText :cents="item.maxPriceCents" />
                  </span>
                </TableCell>
                <TableCell><StatusBadge :status="item.saleStatus" /></TableCell>
                <TableCell><StatusBadge :status="item.auditStatus" /></TableCell>
                <TableCell><UtcDateTime :value="item.updatedAt" /></TableCell>
                <TableCell class="text-right">
                  <div class="inline-flex flex-wrap items-center justify-end gap-1.5">
                    <Button
                      type="button"
                      variant="outline"
                      size="sm"
                      class="h-8 px-2.5 text-xs"
                      @click="openSpuDetail(item)"
                    >
                      <Boxes class="size-3.5" />
                      SKU 与库存
                    </Button>
                    <Button
                      v-if="canWrite && (item.saleStatus === 'DRAFT' || item.saleStatus === 'OFF_SALE')"
                      type="button"
                      variant="ghost"
                      size="sm"
                      class="h-8 px-2 text-xs"
                      @click="openEditModal(item)"
                    >
                      <Pencil class="size-3.5" />
                      编辑
                    </Button>
                    <IdempotentButton
                      v-if="canWrite && item.saleStatus !== 'FORCE_OFF_SHELF' && item.auditStatus !== 'APPROVED' && item.auditStatus !== 'PENDING'"
                      variant="secondary"
                      size="sm"
                      class="h-8 px-2.5 text-xs"
                      :action="() => handlePublish(item)"
                    >
                      <Send class="size-3.5" />
                      发布
                    </IdempotentButton>
                    <Button
                      v-if="canAudit && item.auditStatus === 'PENDING'"
                      type="button"
                      size="sm"
                      class="h-8 px-2.5 text-xs"
                      :data-testid="`audit-spu-${item.id}`"
                      @click="openAuditModal(item, 'APPROVED')"
                    >
                      <CheckCircle2 class="size-3.5" />
                      审核
                    </Button>
                    <IdempotentButton
                      v-if="canWrite && item.auditStatus === 'APPROVED' && item.saleStatus !== 'FORCE_OFF_SHELF'"
                      variant="outline"
                      size="sm"
                      class="h-8 px-2.5 text-xs"
                      :action="() => handleToggleSale(item)"
                    >
                      {{ item.saleStatus === 'ON_SALE' ? '下架' : '上架' }}
                    </IdempotentButton>
                    <IdempotentButton
                      v-if="canWrite && item.saleStatus !== 'FORCE_OFF_SHELF'"
                      variant="destructive"
                      size="sm"
                      class="h-8 px-2.5 text-xs"
                      :data-testid="`force-off-shelf-spu-${item.id}`"
                      :action="() => handleForceOffShelf(item)"
                    >
                      强制下架
                    </IdempotentButton>
                  </div>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </div>

        <Pagination v-model:page="page" :page-size="pageSize" :total="total" :disabled="loading" @change="fetchSpus" />
      </CardContent>
    </Card>

    <SpuCreateDialog
      v-model:open="createOpen"
      :categories="categories"
      :shipping-templates="shippingTemplates"
      @created="fetchSpus"
    />

    <SpuEditDialog
      v-model:open="editOpen"
      :target="editTarget"
      :categories="categories"
      :shipping-templates="shippingTemplates"
      @updated="handleSpuUpdated"
    />

    <SpuAuditDialog
      v-model:open="auditOpen"
      :target="auditTarget"
      :initial-decision="auditInitialDecision"
      @audited="handleSpuAudited"
    />

    <SpuDetailDrawer
      v-model:open="detailOpen"
      :spu-id="detailSpuId"
      :external-detail="externalDetail"
      @request-audit="openAuditModal($event, 'APPROVED')"
      @changed="fetchSpus"
    />
  </div>
</template>
