<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import {
  Boxes,
  CheckCircle2,
  Package,
  Pencil,
  Plus,
  RefreshCw,
  Send,
  ShieldAlert,
  Trash2,
} from '@lucide/vue'
import { ApiError, createIdempotencyKey } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  Drawer,
  DrawerBody,
  DrawerContent,
  DrawerDescription,
  DrawerHeader,
  DrawerTitle,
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
  Textarea,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type {
  AdminSkuView,
  AuditStatus,
  CategoryView,
  GuaranteeServiceView,
  InventoryLogView,
  InventoryView,
  ItemType,
  ProductReviewView,
  SaleStatus,
  ShippingTemplateDetailView,
  SpuDetailView,
  SpuView,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

interface SkuDraftRow {
  skuCode: string
  skuName: string
  specLabel: string
  salePriceCents: number | null
  marketPriceCents: number | null
  costPriceCents: number | null
  weightGrams: string
  warehouseCode: string
  initialStock: string
}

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
const canReadInventory = computed(() => auth.hasPermission('mall:inventory:read'))
const canWriteInventory = computed(() => auth.hasPermission('mall:inventory:write'))
const canReadGuarantees = computed(() => auth.hasPermission('mall:guarantee:read'))
const canReadReviews = computed(() => auth.hasPermission('mall:review:read'))
const canWriteReviews = computed(() => auth.hasPermission('mall:review:write'))

const guaranteeOptions = shallowRef<GuaranteeServiceView[]>([])
const selectedGuaranteeIds = ref<string[]>([])
const spuReviews = shallowRef<ProductReviewView[]>([])
const reviewReplyDrafts = reactive<Record<string, string>>({})

const categoryMap = computed(() => new Map(categories.value.map((c) => [c.id, c])))

// Create SPU Modal
const createOpen = ref(false)
const createError = ref('')
const createForm = reactive({
  merchantId: '',
  spuCode: '',
  categoryId: '',
  title: '',
  subtitle: '',
  itemType: 'PHYSICAL' as ItemType,
  shippingTemplateId: '',
  skus: [] as SkuDraftRow[],
})

// Edit SPU Modal
const editOpen = ref(false)
const editError = ref('')
const editTarget = ref<SpuView | null>(null)
const editForm = reactive({
  categoryId: '',
  title: '',
  subtitle: '',
  itemType: 'PHYSICAL' as ItemType,
  shippingTemplateId: '',
})

// Audit SPU Dialog
const auditOpen = ref(false)
const auditError = ref('')
const auditTarget = ref<SpuView | null>(null)
const auditForm = reactive({
  decision: 'APPROVED' as 'APPROVED' | 'REJECTED',
  auditRemark: '',
  autoOnSale: true,
})

// Detail & Inventory Drawer
const detailOpen = ref(false)
const detailLoading = ref(false)
const spuDetail = shallowRef<SpuDetailView | null>(null)

const addSkuOpen = ref(false)
const addSkuError = ref('')
const newSku = reactive<SkuDraftRow>({
  skuCode: '',
  skuName: '',
  specLabel: '默认',
  salePriceCents: 1990,
  marketPriceCents: 1990,
  costPriceCents: 0,
  weightGrams: '500',
  warehouseCode: 'WH-MAIN',
  initialStock: '10',
})

// Inventory inspection for selected SKU
const selectedSku = ref<AdminSkuView | null>(null)
const inventoryLoading = ref(false)
const inventoryView = shallowRef<InventoryView | null>(null)
const inventoryLogs = shallowRef<InventoryLogView[]>([])
const inventoryLogsTotal = ref(0)
const inventoryLogsPage = ref(1)
const adjustError = ref('')
const adjustForm = reactive({
  deltaQty: '10',
  idempotencyKey: createIdempotencyKey('inv'),
  remark: '',
})

function emptySkuDraft(): SkuDraftRow {
  return {
    skuCode: '',
    skuName: '',
    specLabel: '标准版',
    salePriceCents: 9900,
    marketPriceCents: 9900,
    costPriceCents: 0,
    weightGrams: '500',
    warehouseCode: 'WH-MAIN',
    initialStock: '50',
  }
}

async function fetchSupportOptions() {
  try {
    const [cats, sps] = await Promise.all([
      api.listCategories(),
      auth.hasPermission('mall:shipping:read')
        ? api.listShippingTemplates({ page: 1, pageSize: 100 })
        : Promise.resolve({ items: [], total: 0, page: 1, pageSize: 100 }),
    ])
    categories.value = cats
    if (createOpen.value && !createForm.categoryId && cats[0]) {
      createForm.categoryId = cats[0].id
    }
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

function openCreateModal() {
  createError.value = ''
  createForm.merchantId = ''
  createForm.spuCode = ''
  createForm.categoryId = categories.value[0]?.id ?? ''
  createForm.title = ''
  createForm.subtitle = ''
  createForm.itemType = 'PHYSICAL'
  createForm.shippingTemplateId = ''
  createForm.skus = [emptySkuDraft()]
  createOpen.value = true
}

function addDraftSku() {
  createForm.skus.push(emptySkuDraft())
}

function removeDraftSku(idx: number) {
  if (createForm.skus.length <= 1) return
  createForm.skus.splice(idx, 1)
}

async function handleCreateSpu() {
  createError.value = ''
  const spuCode = createForm.spuCode.trim()
  const title = createForm.title.trim()
  if (!spuCode || !title || !createForm.categoryId) {
    createError.value = '请填写 SPU 编码、商品标题并选择商品类目'
    return
  }
  const builtSkus = []
  for (const row of createForm.skus) {
    if (!row.skuCode.trim() || !row.skuName.trim() || row.salePriceCents === null) {
      createError.value = '请完整填写每个 SKU 的编码、名称和销售价格'
      return
    }
    const initialStock = Number.parseInt(String(row.initialStock ?? '0').trim() || '0', 10)
    const weightGrams = Number.parseInt(String(row.weightGrams ?? '0').trim() || '0', 10)
    if (!Number.isFinite(initialStock) || initialStock < 0) {
      createError.value = `SKU ${row.skuCode} 初始库存必须为非负整数`
      return
    }
    builtSkus.push({
      skuCode: row.skuCode.trim(),
      skuName: row.skuName.trim(),
      spec: { option: row.specLabel.trim() || '默认' },
      salePriceCents: row.salePriceCents,
      marketPriceCents: row.marketPriceCents ?? 0,
      costPriceCents: row.costPriceCents ?? 0,
      weightGrams: Number.isFinite(weightGrams) && weightGrams >= 0 ? weightGrams : 0,
      warehouseCode: row.warehouseCode.trim() || 'WH-MAIN',
      initialStock,
    })
  }

  try {
    await api.createSpu({
      merchantId: createForm.merchantId.trim() || null,
      spuCode,
      categoryId: createForm.categoryId,
      title,
      subtitle: createForm.subtitle.trim() || null,
      itemType: createForm.itemType,
      shippingTemplateId: createForm.shippingTemplateId || null,
      skus: builtSkus,
    })
    toast.success(`商品「${title}」创建成功`)
    createOpen.value = false
    await fetchSpus()
  } catch (error) {
    if (error instanceof ApiError) {
      createError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    createError.value = error instanceof Error ? error.message : '创建商品失败'
  }
}

function openEditModal(spu: SpuView) {
  editError.value = ''
  editTarget.value = spu
  editForm.categoryId = spu.categoryId
  editForm.title = spu.title
  editForm.subtitle = spu.subtitle ?? ''
  editForm.itemType = spu.itemType
  editForm.shippingTemplateId = spu.shippingTemplateId ?? ''
  editOpen.value = true
}

async function handleEditSpu() {
  if (!editTarget.value) return
  editError.value = ''
  if (!editForm.title.trim() || !editForm.categoryId) {
    editError.value = '请填写商品标题并选择类目'
    return
  }
  try {
    await api.updateSpu(editTarget.value.id, {
      categoryId: editForm.categoryId,
      title: editForm.title.trim(),
      subtitle: editForm.subtitle.trim() || null,
      itemType: editForm.itemType,
      shippingTemplateId: editForm.shippingTemplateId || null,
      version: editTarget.value.version,
    })
    toast.success('商品信息已更新')
    editOpen.value = false
    await fetchSpus()
    if (detailOpen.value && spuDetail.value?.spu.id === editTarget.value.id) {
      await loadSpuDetail(editTarget.value.id)
    }
  } catch (error) {
    editError.value = error instanceof Error ? error.message : '更新商品失败'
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
    if (detailOpen.value && spuDetail.value?.spu.id === spu.id) {
      spuDetail.value = res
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
    if (detailOpen.value && spuDetail.value?.spu.id === spu.id) {
      spuDetail.value = res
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
    if (detailOpen.value && spuDetail.value?.spu.id === spu.id) {
      spuDetail.value = res
    }
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '强制下架失败')
  }
}

function openAuditModal(spu: SpuView, decision: 'APPROVED' | 'REJECTED' = 'APPROVED') {
  auditError.value = ''
  auditTarget.value = spu
  auditForm.decision = decision
  auditForm.auditRemark = ''
  auditForm.autoOnSale = true
  auditOpen.value = true
}

async function handleAuditSubmit() {
  if (!auditTarget.value) return
  auditError.value = ''
  if (auditForm.decision === 'REJECTED' && !auditForm.auditRemark.trim()) {
    auditError.value = '驳回商品审核必须填写驳回原因'
    return
  }
  try {
    const res = await api.auditSpu(auditTarget.value.id, {
      decision: auditForm.decision,
      auditRemark: auditForm.auditRemark.trim() || null,
      autoOnSale: auditForm.autoOnSale,
    })
    toast.success(auditForm.decision === 'APPROVED' ? '商品审核通过' : '商品审核已驳回')
    auditOpen.value = false
    await fetchSpus()
    if (detailOpen.value && spuDetail.value?.spu.id === auditTarget.value.id) {
      spuDetail.value = res
    }
  } catch (error) {
    if (error instanceof ApiError) {
      auditError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    auditError.value = error instanceof Error ? error.message : '审核操作失败'
  }
}

async function loadGuaranteeOptions() {
  if (!canReadGuarantees.value) return
  try {
    guaranteeOptions.value = await api.listGuarantees({ status: 'ACTIVE' })
  } catch {
    guaranteeOptions.value = []
  }
}

async function loadSpuReviews(spuId: string) {
  if (!canReadReviews.value) {
    spuReviews.value = []
    return
  }
  try {
    const res = await api.listReviews({ spuId, page: 1, pageSize: 20 })
    spuReviews.value = res.items
  } catch {
    spuReviews.value = []
  }
}

async function handleBindGuarantees() {
  if (!spuDetail.value) return
  try {
    const updated = await api.bindSpuGuarantees(spuDetail.value.spu.id, selectedGuaranteeIds.value)
    spuDetail.value = updated
    toast.success('商品保障服务标签已更新')
    await fetchSpus()
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '绑定保障服务失败')
  }
}

async function handleReplyReview(reviewNo: string) {
  const reply = (reviewReplyDrafts[reviewNo] ?? '').trim()
  if (!reply) {
    toast.error('请输入回复内容')
    return
  }
  try {
    await api.replyReview(reviewNo, reply)
    toast.success('评价回复已提交')
    if (spuDetail.value) {
      await loadSpuReviews(spuDetail.value.spu.id)
    }
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '回复评价失败')
  }
}

async function handleToggleReviewStatus(review: ProductReviewView) {
  const nextStatus = review.status === 'PUBLISHED' ? 'HIDDEN' : 'PUBLISHED'
  try {
    await api.updateReviewStatus(review.reviewNo, nextStatus)
    toast.success(nextStatus === 'HIDDEN' ? '评价已隐藏' : '评价已恢复展示')
    if (spuDetail.value) {
      await loadSpuReviews(spuDetail.value.spu.id)
    }
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '更新评价状态失败')
  }
}

async function openSpuDetail(spu: SpuView) {
  detailOpen.value = true
  selectedSku.value = null
  inventoryView.value = null
  inventoryLogs.value = []
  spuReviews.value = []
  addSkuOpen.value = false
  await Promise.all([loadGuaranteeOptions(), loadSpuDetail(spu.id), loadSpuReviews(spu.id)])
}

async function loadSpuDetail(spuId: string) {
  detailLoading.value = true
  try {
    const detail = await api.getSpu(spuId)
    spuDetail.value = detail
    selectedGuaranteeIds.value = (detail.spu.guarantees ?? []).map((g) => g.id)
    if (detail.skus.length > 0 && canReadInventory.value) {
      const targetSku =
        (selectedSku.value && detail.skus.find((s) => s.id === selectedSku.value?.id)) ||
        detail.skus[0]!
      await selectSkuInventory(targetSku)
    }
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '加载商品详情失败')
  } finally {
    detailLoading.value = false
  }
}

async function selectSkuInventory(sku: AdminSkuView) {
  selectedSku.value = sku
  inventoryLogsPage.value = 1
  adjustError.value = ''
  adjustForm.idempotencyKey = createIdempotencyKey('inv')
  await loadInventoryState()
}

async function loadInventoryState() {
  if (!selectedSku.value || !canReadInventory.value) return
  inventoryLoading.value = true
  try {
    const [inv, logsPage] = await Promise.all([
      api.getInventory(selectedSku.value.id),
      api.listInventoryLogs(selectedSku.value.id, { page: inventoryLogsPage.value, pageSize: 10 }),
    ])
    inventoryView.value = inv
    inventoryLogs.value = logsPage.items
    inventoryLogsTotal.value = logsPage.total
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '加载库存流水失败')
  } finally {
    inventoryLoading.value = false
  }
}

async function handleAdjustInventory() {
  if (!selectedSku.value) return
  adjustError.value = ''
  const delta = Number.parseInt(String(adjustForm.deltaQty ?? '').trim(), 10)
  if (!Number.isSafeInteger(delta) || delta === 0) {
    adjustError.value = '变动数量必须为非零整数（正数入库，负数出库）'
    return
  }
  const key = adjustForm.idempotencyKey.trim() || createIdempotencyKey('inv')
  try {
    const res = await api.adjustInventory(selectedSku.value.id, {
      deltaQty: delta,
      idempotencyKey: key,
      remark: adjustForm.remark.trim() || null,
    })
    inventoryView.value = res.inventory
    toast.success(res.idempotentReplay ? '幂等重放：库存未重复变动' : '库存调整成功')
    adjustForm.idempotencyKey = createIdempotencyKey('inv')
    await Promise.all([loadInventoryState(), fetchSpus()])
    if (spuDetail.value) {
      spuDetail.value = await api.getSpu(spuDetail.value.spu.id)
    }
  } catch (error) {
    if (error instanceof ApiError) {
      adjustError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    adjustError.value = error instanceof Error ? error.message : '库存调整失败'
  }
}

async function handleAddSku() {
  if (!spuDetail.value) return
  addSkuError.value = ''
  if (!newSku.skuCode.trim() || !newSku.skuName.trim() || newSku.salePriceCents === null) {
    addSkuError.value = '请填写 SKU 编码、名称与售价'
    return
  }
  const initialStock = Number.parseInt(String(newSku.initialStock ?? '0').trim() || '0', 10)
  if (!Number.isFinite(initialStock) || initialStock < 0) {
    addSkuError.value = '初始库存必须为非负整数'
    return
  }
  try {
    await api.addSku(spuDetail.value.spu.id, {
      skuCode: newSku.skuCode.trim(),
      skuName: newSku.skuName.trim(),
      spec: { option: newSku.specLabel.trim() || '默认' },
      salePriceCents: newSku.salePriceCents,
      marketPriceCents: newSku.marketPriceCents ?? 0,
      costPriceCents: newSku.costPriceCents ?? 0,
      weightGrams: Number.parseInt(String(newSku.weightGrams ?? '0').trim() || '0', 10) || 0,
      warehouseCode: newSku.warehouseCode.trim() || 'WH-MAIN',
      initialStock,
    })
    toast.success(`SKU「${newSku.skuCode}」添加成功`)
    addSkuOpen.value = false
    Object.assign(newSku, emptySkuDraft())
    await loadSpuDetail(spuDetail.value.spu.id)
    await fetchSpus()
  } catch (error) {
    addSkuError.value = error instanceof Error ? error.message : '新增 SKU 失败'
  }
}

onMounted(async () => {
  await fetchSupportOptions()
  await fetchSpus()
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
        <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchSpus">
          <RefreshCw :class="{ 'animate-spin': loading }" />
          刷新列表
        </Button>
        <Button
          v-if="canWrite"
          type="button"
          size="sm"
          data-testid="create-spu-btn"
          @click="openCreateModal"
        >
          <Plus class="size-4" />
          新建 SPU
        </Button>
      </div>
    </div>

    <!-- Filters -->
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
          <EmptyState
            title="暂无符合条件的商品"
            description="点击「新建 SPU」或调整筛选条件查看商品。"
          >
            <template #icon>
              <Package class="size-5" />
            </template>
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
                <TableCell>
                  <StatusBadge :status="item.saleStatus" />
                </TableCell>
                <TableCell>
                  <StatusBadge :status="item.auditStatus" />
                </TableCell>
                <TableCell>
                  <UtcDateTime :value="item.updatedAt" />
                </TableCell>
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

        <Pagination
          v-model:page="page"
          :page-size="pageSize"
          :total="total"
          :disabled="loading"
          @change="fetchSpus"
        />
      </CardContent>
    </Card>

    <!-- Create SPU Modal -->
    <Dialog v-model:open="createOpen">
      <DialogContent class="max-w-3xl">
        <DialogHeader>
          <DialogTitle class="text-base font-semibold">新建 SPU 与初始 SKU</DialogTitle>
          <DialogDescription class="text-xs text-muted-foreground">
            填写商品基本信息并配置至少一个 SKU 规格与初始库存。
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4">
          <div class="grid gap-3 sm:grid-cols-2">
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">SPU 编码 <span class="text-danger">*</span></label>
              <Input v-model="createForm.spuCode" placeholder="SPU-2026-001" data-testid="spu-code-input" />
            </div>
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">商品类目 <span class="text-danger">*</span></label>
              <Select v-model="createForm.categoryId" data-testid="spu-category-select">
                <option value="" disabled>请选择类目</option>
                <option v-for="cat in categories" :key="cat.id" :value="cat.id">
                  {{ cat.name }} ({{ cat.categoryCode }})
                </option>
              </Select>
            </div>
            <div class="space-y-1.5 sm:col-span-2">
              <label class="text-xs font-medium text-foreground">商品标题 <span class="text-danger">*</span></label>
              <Input v-model="createForm.title" placeholder="例如 降噪蓝牙耳机 Pro" data-testid="spu-title-input" />
            </div>
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">副标题</label>
              <Input v-model="createForm.subtitle" placeholder="可选卖点描述" />
            </div>
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">商品类型</label>
              <Select
                v-model="createForm.itemType"
                :options="[
                  { label: '实物商品 (PHYSICAL)', value: 'PHYSICAL' },
                  { label: '虚拟商品 (VIRTUAL)', value: 'VIRTUAL' },
                ]"
              />
            </div>
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">运费模板 (可选)</label>
              <Select v-model="createForm.shippingTemplateId">
                <option value="">默认免运费 / 不指定</option>
                <option v-for="tpl in shippingTemplates" :key="tpl.template.id" :value="tpl.template.id">
                  {{ tpl.template.name }} ({{ tpl.template.templateCode }})
                </option>
              </Select>
            </div>
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">归属商户 ID (留空为自营)</label>
              <Input v-model="createForm.merchantId" placeholder="自营留空，多商户填商户ID" />
            </div>
          </div>

          <div class="space-y-2.5 border-t border-border pt-4">
            <div class="flex items-center justify-between">
              <span class="text-xs font-semibold text-foreground">SKU 规格列表</span>
              <Button type="button" variant="outline" size="sm" @click="addDraftSku">
                <Plus class="size-3.5" />
                添加 SKU
              </Button>
            </div>

            <div
              v-for="(sku, idx) in createForm.skus"
              :key="idx"
              class="space-y-3 rounded-xl border border-border bg-background/60 p-3.5"
            >
              <div class="flex items-center justify-between">
                <span class="text-xs font-medium text-muted-foreground">SKU #{{ idx + 1 }}</span>
                <Button
                  v-if="createForm.skus.length > 1"
                  type="button"
                  variant="ghost"
                  size="sm"
                  class="h-7 px-2 text-xs text-danger"
                  @click="removeDraftSku(idx)"
                >
                  <Trash2 class="size-3.5" />
                  移除
                </Button>
              </div>
              <div class="grid gap-3 sm:grid-cols-3">
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">SKU 编码 *</label>
                  <Input v-model="sku.skuCode" placeholder="SKU-001" data-testid="sku-code-input" />
                </div>
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">SKU 名称 *</label>
                  <Input v-model="sku.skuName" placeholder="曜石黑" data-testid="sku-name-input" />
                </div>
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">规格值</label>
                  <Input v-model="sku.specLabel" placeholder="标准版" />
                </div>
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">销售价 (元) *</label>
                  <MoneyInput v-model="sku.salePriceCents" data-testid="sku-price-input" />
                </div>
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">初始库存</label>
                  <Input v-model="sku.initialStock" type="number" min="0" data-testid="sku-stock-input" />
                </div>
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">仓库编码</label>
                  <Input v-model="sku.warehouseCode" placeholder="WH-MAIN" />
                </div>
              </div>
            </div>
          </div>

          <p
            v-if="createError"
            role="alert"
            class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ createError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="createOpen = false">取消</Button>
          <IdempotentButton data-testid="spu-create-submit" :action="handleCreateSpu">
            创建 SPU
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <!-- Edit SPU Modal -->
    <Dialog v-model:open="editOpen">
      <DialogContent>
        <DialogHeader>
          <DialogTitle class="text-base font-semibold">编辑 SPU 信息</DialogTitle>
          <DialogDescription class="text-xs text-muted-foreground">
            {{ editTarget?.spuCode }}（仅草稿或已下架商品支持编辑，修改核心字段将重置审核状态）
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-3">
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">商品类目 *</label>
            <Select v-model="editForm.categoryId">
              <option v-for="cat in categories" :key="cat.id" :value="cat.id">
                {{ cat.name }} ({{ cat.categoryCode }})
              </option>
            </Select>
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">商品标题 *</label>
            <Input v-model="editForm.title" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">副标题</label>
            <Input v-model="editForm.subtitle" />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">商品类型</label>
            <Select
              v-model="editForm.itemType"
              :options="[
                { label: '实物商品 (PHYSICAL)', value: 'PHYSICAL' },
                { label: '虚拟商品 (VIRTUAL)', value: 'VIRTUAL' },
              ]"
            />
          </div>
          <div class="space-y-1">
            <label class="text-xs font-medium text-foreground">运费模板</label>
            <Select v-model="editForm.shippingTemplateId">
              <option value="">不指定</option>
              <option v-for="tpl in shippingTemplates" :key="tpl.template.id" :value="tpl.template.id">
                {{ tpl.template.name }}
              </option>
            </Select>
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
          <IdempotentButton :action="handleEditSpu">保存修改</IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <!-- Audit SPU Modal -->
    <Dialog v-model:open="auditOpen">
      <DialogContent>
        <DialogHeader>
          <DialogTitle class="text-base font-semibold">商品合规审核</DialogTitle>
          <DialogDescription class="text-xs text-muted-foreground">
            SPU：{{ auditTarget?.title }} ({{ auditTarget?.spuCode }})
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-4">
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">审核结论</label>
            <Select
              v-model="auditForm.decision"
              data-testid="audit-decision-select"
              :options="[
                { label: '审核通过 (APPROVED)', value: 'APPROVED' },
                { label: '驳回 (REJECTED)', value: 'REJECTED' },
              ]"
            />
          </div>

          <label v-if="auditForm.decision === 'APPROVED'" class="flex items-center gap-2 text-sm text-foreground">
            <input v-model="auditForm.autoOnSale" type="checkbox" class="size-4 rounded border-input">
            审核通过后立即自动上架（ON_SALE）
          </label>

          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">
              审核备注 / 驳回原因
              <span v-if="auditForm.decision === 'REJECTED'" class="text-danger">*</span>
            </label>
            <Textarea
              v-model="auditForm.auditRemark"
              placeholder="请填写审核意见，驳回时必填"
              data-testid="audit-remark-input"
            />
          </div>

          <p
            v-if="auditError"
            role="alert"
            class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ auditError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="auditOpen = false">取消</Button>
          <IdempotentButton
            :variant="auditForm.decision === 'REJECTED' ? 'destructive' : 'default'"
            data-testid="audit-submit-btn"
            :action="handleAuditSubmit"
          >
            {{ auditForm.decision === 'APPROVED' ? '确认通过' : '确认驳回' }}
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <!-- SKU & Inventory Drawer -->
    <Drawer v-model:open="detailOpen">
      <DrawerContent size="xl">
        <DrawerHeader>
          <DrawerTitle class="text-base font-semibold">
            {{ spuDetail?.spu.title ?? '商品 SKU 与库存台账' }}
          </DrawerTitle>
          <DrawerDescription class="text-xs text-muted-foreground">
            SPU {{ spuDetail?.spu.spuCode }} · 点击任意 SKU 行管理库存与变动流水
          </DrawerDescription>
        </DrawerHeader>

        <DrawerBody class="space-y-6">
          <div v-if="detailLoading" class="space-y-3">
            <Skeleton class="h-24 w-full" />
            <Skeleton class="h-40 w-full" />
          </div>

          <template v-else-if="spuDetail">
            <div class="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-border bg-muted/40 p-3.5 text-xs">
              <div class="flex flex-wrap items-center gap-2">
                <StatusBadge :status="spuDetail.spu.saleStatus" />
                <StatusBadge :status="spuDetail.spu.auditStatus" />
                <span v-if="spuDetail.spu.auditRemark" class="text-muted-foreground">
                  审核备注：{{ spuDetail.spu.auditRemark }}
                </span>
              </div>
              <div class="flex items-center gap-2">
                <Button
                  v-if="canWrite"
                  type="button"
                  variant="outline"
                  size="sm"
                  @click="addSkuOpen = !addSkuOpen"
                >
                  <Plus class="size-3.5" />
                  新增 SKU
                </Button>
                <Button
                  v-if="canAudit && spuDetail.spu.auditStatus === 'PENDING'"
                  type="button"
                  size="sm"
                  @click="openAuditModal(spuDetail.spu, 'APPROVED')"
                >
                  <ShieldAlert class="size-3.5" />
                  去审核
                </Button>
              </div>
            </div>

            <!-- Add SKU sub-panel -->
            <div v-if="addSkuOpen" class="space-y-3 rounded-xl border border-border bg-card p-4">
              <p class="text-xs font-semibold text-foreground">新增 SKU 规格</p>
              <div class="grid gap-3 sm:grid-cols-3">
                <Input v-model="newSku.skuCode" placeholder="SKU 编码 *" />
                <Input v-model="newSku.skuName" placeholder="SKU 名称 *" />
                <Input v-model="newSku.specLabel" placeholder="规格值" />
                <MoneyInput v-model="newSku.salePriceCents" placeholder="售价" />
                <Input v-model="newSku.initialStock" type="number" min="0" placeholder="初始库存" />
                <Input v-model="newSku.warehouseCode" placeholder="WH-MAIN" />
              </div>
              <p v-if="addSkuError" class="text-xs text-danger">{{ addSkuError }}</p>
              <div class="flex justify-end gap-2">
                <Button type="button" variant="ghost" size="sm" @click="addSkuOpen = false">收起</Button>
                <IdempotentButton size="sm" :action="handleAddSku">保存 SKU</IdempotentButton>
              </div>
            </div>

            <!-- SKUs table -->
            <div class="overflow-x-auto rounded-xl border border-border">
              <Table>
                <TableHeader>
                  <TableRow>
                    <TableHead>SKU 编码 / 名称</TableHead>
                    <TableHead class="text-right">售价</TableHead>
                    <TableHead class="text-right">可用</TableHead>
                    <TableHead class="text-right">预占</TableHead>
                    <TableHead class="text-right">已售</TableHead>
                    <TableHead>仓库</TableHead>
                  </TableRow>
                </TableHeader>
                <TableBody>
                  <TableRow
                    v-for="sku in spuDetail.skus"
                    :key="sku.id"
                    class="cursor-pointer"
                    :class="selectedSku?.id === sku.id ? 'bg-accent/50' : ''"
                    @click="selectSkuInventory(sku)"
                  >
                    <TableCell>
                      <p class="font-medium text-foreground">{{ sku.skuName }}</p>
                      <p class="font-mono text-xs text-muted-foreground">{{ sku.skuCode }}</p>
                    </TableCell>
                    <TableCell class="text-right">
                      <MoneyText :cents="sku.salePriceCents" />
                    </TableCell>
                    <TableCell class="text-right font-medium tabular-nums">{{ sku.availableQty }}</TableCell>
                    <TableCell class="text-right tabular-nums text-muted-foreground">{{ sku.reservedQty }}</TableCell>
                    <TableCell class="text-right tabular-nums text-muted-foreground">{{ sku.soldQty }}</TableCell>
                    <TableCell class="font-mono text-xs text-muted-foreground">{{ sku.warehouseCode }}</TableCell>
                  </TableRow>
                </TableBody>
              </Table>
            </div>

            <!-- Selected SKU Inventory Panel -->
            <div v-if="selectedSku && canReadInventory" class="space-y-4 border-t border-border pt-4">
              <div class="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <h3 class="text-sm font-semibold text-foreground">
                    SKU 库存台账：{{ selectedSku.skuCode }}
                  </h3>
                  <p class="text-xs text-muted-foreground">
                    可用 {{ inventoryView?.availableQty ?? selectedSku.availableQty }} · 预占
                    {{ inventoryView?.reservedQty ?? selectedSku.reservedQty }} · 已售
                    {{ inventoryView?.soldQty ?? selectedSku.soldQty }}
                  </p>
                </div>
                <Button type="button" variant="outline" size="sm" :disabled="inventoryLoading" @click="loadInventoryState">
                  <RefreshCw :class="{ 'animate-spin': inventoryLoading }" />
                  刷新流水
                </Button>
              </div>

              <!-- Adjust Form -->
              <div
                v-if="canWriteInventory"
                class="space-y-3 rounded-xl border border-border bg-background/60 p-4"
              >
                <p class="text-xs font-semibold text-foreground">库存调整（支持正数增加 / 负数扣减）</p>
                <div class="grid gap-3 sm:grid-cols-3">
                  <div class="space-y-1">
                    <label class="text-[11px] font-medium text-muted-foreground">变动数量 *</label>
                    <Input
                      v-model="adjustForm.deltaQty"
                      type="number"
                      placeholder="例如 20 或 -5"
                      data-testid="inventory-delta-input"
                    />
                  </div>
                  <div class="space-y-1 sm:col-span-2">
                    <label class="text-[11px] font-medium text-muted-foreground">幂等键 (idempotencyKey)</label>
                    <div class="flex gap-1.5">
                      <Input v-model="adjustForm.idempotencyKey" class="font-mono text-xs" />
                      <Button
                        type="button"
                        variant="outline"
                        size="sm"
                        @click="adjustForm.idempotencyKey = createIdempotencyKey('inv')"
                      >
                        换新键
                      </Button>
                    </div>
                  </div>
                  <div class="space-y-1 sm:col-span-3">
                    <label class="text-[11px] font-medium text-muted-foreground">调整备注</label>
                    <Input v-model="adjustForm.remark" placeholder="盘点补录 / 调拨出库" data-testid="inventory-remark-input" />
                  </div>
                </div>
                <p
                  v-if="adjustError"
                  role="alert"
                  class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
                >
                  {{ adjustError }}
                </p>
                <div class="flex justify-end">
                  <IdempotentButton
                    size="sm"
                    data-testid="inventory-adjust-submit"
                    :action="handleAdjustInventory"
                  >
                    提交库存调整
                  </IdempotentButton>
                </div>
              </div>

              <!-- Inventory Logs -->
              <div class="overflow-x-auto rounded-xl border border-border">
                <Table>
                  <TableHeader>
                    <TableRow>
                      <TableHead>类型</TableHead>
                      <TableHead class="text-right">可用变动</TableHead>
                      <TableHead class="text-right">预占变动</TableHead>
                      <TableHead>幂等键</TableHead>
                      <TableHead>备注</TableHead>
                      <TableHead>时间</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    <TableRow v-if="inventoryLogs.length === 0">
                      <TableCell colspan="6" class="py-6 text-center text-xs text-muted-foreground">
                        暂无库存变动流水
                      </TableCell>
                    </TableRow>
                    <TableRow v-for="log in inventoryLogs" :key="log.id">
                      <TableCell>
                        <Badge variant="outline">{{ log.changeType }}</Badge>
                      </TableCell>
                      <TableCell
                        class="text-right font-medium tabular-nums"
                        :class="log.deltaAvailable >= 0 ? 'text-success' : 'text-danger'"
                      >
                        {{ log.deltaAvailable > 0 ? `+${log.deltaAvailable}` : log.deltaAvailable }}
                      </TableCell>
                      <TableCell class="text-right tabular-nums text-muted-foreground">
                        {{ log.deltaReserved > 0 ? `+${log.deltaReserved}` : log.deltaReserved }}
                      </TableCell>
                      <TableCell class="max-w-36 truncate font-mono text-[11px] text-muted-foreground">
                        {{ log.idempotencyKey }}
                      </TableCell>
                      <TableCell class="text-xs text-muted-foreground">{{ log.remark || '—' }}</TableCell>
                      <TableCell>
                        <UtcDateTime :value="log.createdAt" />
                      </TableCell>
                    </TableRow>
                  </TableBody>
                </Table>
                <Pagination
                  v-model:page="inventoryLogsPage"
                  :page-size="10"
                  :total="inventoryLogsTotal"
                  :disabled="inventoryLoading"
                  @change="loadInventoryState"
                />
              </div>
            </div>

            <!-- S2 Guarantee Badges Binding -->
            <div v-if="guaranteeOptions.length > 0 || (spuDetail.spu.guarantees?.length ?? 0) > 0" class="space-y-3 rounded-xl border border-border bg-card p-4">
              <div class="flex items-center justify-between gap-2">
                <p class="text-xs font-semibold text-foreground">保障服务标签</p>
                <Button
                  v-if="canWrite && guaranteeOptions.length > 0"
                  type="button"
                  size="sm"
                  data-testid="admin-bind-guarantees-btn"
                  @click="handleBindGuarantees"
                >
                  保存保障标签
                </Button>
              </div>
              <div v-if="canWrite && guaranteeOptions.length > 0" class="flex flex-wrap gap-3">
                <label
                  v-for="g in guaranteeOptions"
                  :key="g.id"
                  class="flex items-center gap-1.5 text-xs text-foreground cursor-pointer"
                >
                  <input
                    v-model="selectedGuaranteeIds"
                    type="checkbox"
                    :value="g.id"
                    class="size-3.5 rounded border-border"
                  />
                  <span>{{ g.name }}</span>
                </label>
              </div>
              <div v-else class="flex flex-wrap gap-1.5">
                <Badge v-for="g in spuDetail.spu.guarantees ?? []" :key="g.id" variant="info">
                  {{ g.name }}
                </Badge>
              </div>
            </div>

            <!-- S2 Product Reviews Moderation & Reply -->
            <div v-if="canReadReviews" class="space-y-3 rounded-xl border border-border bg-card p-4">
              <p class="text-xs font-semibold text-foreground">商品评价管理（{{ spuReviews.length }} 条）</p>
              <div v-if="spuReviews.length === 0" class="text-xs text-muted-foreground">暂无商品评价</div>
              <div v-else class="space-y-2.5">
                <div
                  v-for="rev in spuReviews"
                  :key="rev.reviewNo"
                  class="space-y-2 rounded-lg border border-border p-3 text-xs"
                >
                  <div class="flex flex-wrap items-center justify-between gap-2">
                    <div class="flex items-center gap-2">
                      <span class="font-medium text-foreground">{{ rev.memberNickname }}</span>
                      <Badge variant="outline">{{ rev.rating }} ★</Badge>
                      <Badge v-if="rev.isAuto" variant="neutral">系统默认</Badge>
                      <StatusBadge :status="rev.status" />
                    </div>
                    <Button
                      v-if="canWriteReviews"
                      type="button"
                      size="sm"
                      variant="ghost"
                      @click="handleToggleReviewStatus(rev)"
                    >
                      {{ rev.status === 'PUBLISHED' ? '隐藏评价' : '恢复展示' }}
                    </Button>
                  </div>
                  <p class="text-foreground">{{ rev.content || '（未填写文字内容）' }}</p>
                  <p v-if="rev.merchantReply" class="rounded bg-muted/50 px-2.5 py-1.5 text-muted-foreground">
                    回复：{{ rev.merchantReply }}
                  </p>
                  <div v-else-if="canWriteReviews" class="flex items-center gap-2">
                    <Input
                      v-model="reviewReplyDrafts[rev.reviewNo]"
                      placeholder="输入平台/商家回复"
                      class="h-8 text-xs"
                    />
                    <Button type="button" size="sm" @click="handleReplyReview(rev.reviewNo)">回复</Button>
                  </div>
                </div>
              </div>
            </div>
          </template>
        </DrawerBody>
      </DrawerContent>
    </Drawer>
  </div>
</template>
