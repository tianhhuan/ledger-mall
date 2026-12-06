<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import {
  AlertTriangle,
  Boxes,
  Edit,
  Eye,
  Package,
  Plus,
  RefreshCw,
  Send,
  Trash2,
} from '@lucide/vue'
import { ApiError, createIdempotencyKey } from '@ledgermall/api'
import {
  Badge,
  Button,
  Card,
  CardContent,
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
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type {
  AdminSkuView,
  AuditStatus,
  CategoryTreeNode,
  GuaranteeServiceView,
  InventoryLogView,
  InventoryView,
  ItemType,
  ProductReviewView,
  SaleStatus,
  ShippingTemplateDetailView,
  ShopCategoryTreeNode,
  SpuDetailView,
  SpuView,
} from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'

interface SkuDraftRow {
  skuCode: string
  skuName: string
  specLabel: string
  salePriceCents: number | null
  marketPriceCents: number | null
  initialStock: string
}

interface FlatCategoryOption {
  id: string
  name: string
  label: string
}

const api = getMerchantApi()

const loading = ref(true)
const errorMessage = ref('')
const spus = shallowRef<SpuView[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = 20

const categoryOptions = shallowRef<FlatCategoryOption[]>([])
const shippingTemplates = shallowRef<ShippingTemplateDetailView[]>([])
const guaranteeOptions = shallowRef<GuaranteeServiceView[]>([])
const shopCategoryTree = shallowRef<ShopCategoryTreeNode[]>([])
const selectedGuaranteeIds = ref<string[]>([])
const selectedShopCategoryIds = ref<string[]>([])
const spuReviews = shallowRef<ProductReviewView[]>([])
const reviewReplyDrafts = reactive<Record<string, string>>({})

const shopCatDialogOpen = ref(false)
const shopCatForm = reactive({
  parentId: '',
  name: '',
  sortOrder: '0',
})
const shopCatError = ref('')

const filters = reactive({
  auditStatus: '' as '' | AuditStatus,
  saleStatus: '' as '' | SaleStatus,
  categoryId: '',
  keyword: '',
})

const categoryNameMap = computed(
  () => new Map(categoryOptions.value.map((item) => [item.id, item.name])),
)

const createOpen = ref(false)
const createError = ref('')
const createForm = reactive({
  spuCode: '',
  categoryId: '',
  title: '',
  subtitle: '',
  itemType: 'PHYSICAL' as ItemType,
  shippingTemplateId: '',
  skus: [] as SkuDraftRow[],
})

const editOpen = ref(false)
const editError = ref('')
const editingSpu = shallowRef<SpuView | null>(null)
const editForm = reactive({
  categoryId: '',
  title: '',
  subtitle: '',
  itemType: 'PHYSICAL' as ItemType,
  shippingTemplateId: '',
  version: 0,
})

const detailOpen = ref(false)
const detailLoading = ref(false)
const detailSpu = shallowRef<SpuView | null>(null)
const detailSkus = shallowRef<AdminSkuView[]>([])
const detailStoreHint = ref('')

const addSkuOpen = ref(false)
const addSkuError = ref('')
const addSkuForm = reactive({
  skuCode: '',
  skuName: '',
  specLabel: '',
  salePriceCents: 1990 as number | null,
  marketPriceCents: 2490 as number | null,
  initialStock: '20',
})

const activeInventorySku = shallowRef<AdminSkuView | null>(null)
const inventoryLoading = ref(false)
const inventoryView = shallowRef<InventoryView | null>(null)
const inventoryLogs = shallowRef<InventoryLogView[]>([])
const adjustDelta = ref('10')
const adjustRemark = ref('')
const adjustError = ref('')

function flattenCategories(nodes: readonly CategoryTreeNode[], depth = 0): FlatCategoryOption[] {
  const out: FlatCategoryOption[] = []
  for (const node of nodes) {
    const prefix = depth > 0 ? `${'— '.repeat(depth)}` : ''
    out.push({
      id: node.id,
      name: node.name,
      label: `${prefix}${node.name} (${node.categoryCode})`,
    })
    if (Array.isArray(node.children) && node.children.length > 0) {
      out.push(...flattenCategories(node.children, depth + 1))
    }
  }
  return out
}

async function fetchCategories() {
  try {
    const tree = await api.listCategories()
    categoryOptions.value = flattenCategories(tree)
  } catch {
    categoryOptions.value = []
  }
}

async function fetchShippingTemplates() {
  try {
    const res = await api.listShippingTemplates({ page: 1, pageSize: 100 })
    shippingTemplates.value = res.items
  } catch {
    shippingTemplates.value = []
  }
}

const shippingTemplateOptions = computed(() => {
  const opts = [{ label: '留空则免运费/默认', value: '' }]
  for (const item of shippingTemplates.value) {
    opts.push({
      label: `${item.template.name} (${item.template.templateCode})`,
      value: item.template.id,
    })
  }
  return opts
})

function emptySkuRow(): SkuDraftRow {
  return {
    skuCode: '',
    skuName: '',
    specLabel: '默认',
    salePriceCents: 1990,
    marketPriceCents: 2490,
    initialStock: '50',
  }
}

async function fetchSpus() {
  loading.value = true
  errorMessage.value = ''
  try {
    const res = await api.listSpus({
      page: page.value,
      pageSize,
      auditStatus: filters.auditStatus || undefined,
      saleStatus: filters.saleStatus || undefined,
      categoryId: filters.categoryId || undefined,
      keyword: filters.keyword.trim() || undefined,
    })
    spus.value = res.items
    total.value = res.total
  } catch (error) {
    errorMessage.value = error instanceof ApiError ? error.message : '加载商品列表失败'
  } finally {
    loading.value = false
  }
}

function applyFilters() {
  page.value = 1
  void fetchSpus()
}

function resetFilters() {
  filters.auditStatus = ''
  filters.saleStatus = ''
  filters.categoryId = ''
  filters.keyword = ''
  applyFilters()
}

function openCreateModal() {
  createError.value = ''
  createForm.spuCode = ''
  createForm.categoryId = categoryOptions.value[0]?.id ?? ''
  createForm.title = ''
  createForm.subtitle = ''
  createForm.itemType = 'PHYSICAL'
  createForm.shippingTemplateId = ''
  createForm.skus = [emptySkuRow()]
  createOpen.value = true
  if (shippingTemplates.value.length === 0) {
    void fetchShippingTemplates()
  }
}

function addSkuRow() {
  createForm.skus.push(emptySkuRow())
}

function removeSkuRow(idx: number) {
  if (createForm.skus.length > 1) {
    createForm.skus.splice(idx, 1)
  }
}

async function handleCreateSpu() {
  createError.value = ''
  if (!createForm.spuCode.trim() || !createForm.title.trim() || !createForm.categoryId.trim()) {
    createError.value = '请填写 SPU 编码、商品标题与类目'
    return
  }

  const parsedSkus = []
  for (const row of createForm.skus) {
    const initialStock = Number(row.initialStock)
    if (
      !row.skuCode.trim() ||
      !row.skuName.trim() ||
      row.salePriceCents == null ||
      row.salePriceCents <= 0 ||
      !Number.isInteger(initialStock) ||
      initialStock < 0
    ) {
      createError.value = '请完整填写每个 SKU 的编码、名称、售价（>0 分）及非负整数库存'
      return
    }
    parsedSkus.push({
      skuCode: row.skuCode.trim(),
      skuName: row.skuName.trim(),
      spec: row.specLabel.trim() ? { label: row.specLabel.trim() } : { label: row.skuName.trim() },
      salePriceCents: row.salePriceCents,
      marketPriceCents: row.marketPriceCents ?? row.salePriceCents,
      costPriceCents: 0,
      weightGrams: 500,
      warehouseCode: 'DEFAULT',
      initialStock,
    })
  }

  try {
    const detail: SpuDetailView = await api.createSpu({
      spuCode: createForm.spuCode.trim(),
      categoryId: createForm.categoryId.trim(),
      title: createForm.title.trim(),
      subtitle: createForm.subtitle.trim() || null,
      itemType: createForm.itemType,
      shippingTemplateId: createForm.shippingTemplateId.trim() || null,
      skus: parsedSkus,
    })
    toast.success(`商品 ${detail.spu.title} 创建成功，请点击「提交审核」发起平台审核`)
    createOpen.value = false
    page.value = 1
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
  editingSpu.value = spu
  editForm.categoryId = spu.categoryId
  editForm.title = spu.title
  editForm.subtitle = spu.subtitle ?? ''
  editForm.itemType = spu.itemType
  editForm.shippingTemplateId = spu.shippingTemplateId ?? ''
  editForm.version = spu.version
  editError.value = ''
  editOpen.value = true
  if (shippingTemplates.value.length === 0) {
    void fetchShippingTemplates()
  }
}

async function handleUpdateSpu() {
  if (!editingSpu.value) return
  editError.value = ''
  if (!editForm.title.trim() || !editForm.categoryId.trim()) {
    editError.value = '商品标题与类目不能为空'
    return
  }
  try {
    const updated = await api.updateSpu(editingSpu.value.id, {
      categoryId: editForm.categoryId.trim(),
      title: editForm.title.trim(),
      subtitle: editForm.subtitle.trim() || null,
      itemType: editForm.itemType,
      shippingTemplateId: editForm.shippingTemplateId.trim() || null,
      attributes: editingSpu.value.attributes ?? null,
      version: editForm.version,
    })
    toast.success(
      editingSpu.value.saleStatus === 'FORCE_OFF_SHELF'
        ? `商品 ${updated.spu.title} 已整改保存并重置为未提审（OFF_SALE），可重新提审`
        : `商品 ${updated.spu.title} 更新成功`,
    )
    editOpen.value = false
    await fetchSpus()
    if (detailSpu.value?.id === updated.spu.id) {
      detailSpu.value = updated.spu
      detailSkus.value = updated.skus
    }
  } catch (error) {
    if (error instanceof ApiError) {
      editError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    editError.value = error instanceof Error ? error.message : '更新商品失败'
  }
}

async function handlePublishSpu(spu: SpuView) {
  try {
    const updated = await api.publishSpu(spu.id)
    toast.success(`商品 ${updated.spu.title} 已提交平台审核（${updated.spu.auditStatus}）`)
    await fetchSpus()
    if (detailSpu.value?.id === updated.spu.id) {
      detailSpu.value = updated.spu
      detailSkus.value = updated.skus
    }
  } catch (error) {
    toast.error(error instanceof ApiError ? error.message : '提审商品失败')
  }
}

async function handleToggleSaleStatus(spu: SpuView) {
  const target: 'ON_SALE' | 'OFF_SALE' = spu.saleStatus === 'ON_SALE' ? 'OFF_SALE' : 'ON_SALE'
  try {
    const updated = await api.changeSpuSaleStatus(spu.id, { saleStatus: target })
    toast.success(
      target === 'ON_SALE'
        ? `商品 ${updated.spu.title} 已上架销售`
        : `商品 ${updated.spu.title} 已下架`,
    )
    await fetchSpus()
    if (detailSpu.value?.id === updated.spu.id) {
      detailSpu.value = updated.spu
      detailSkus.value = updated.skus
    }
  } catch (error) {
    toast.error(error instanceof ApiError ? error.message : '切换上下架状态失败')
  }
}

async function fetchGuaranteesAndShopCategories() {
  try {
    const [guarantees, shopCats] = await Promise.all([
      api.listStoreGuarantees().catch(() => []),
      api.listShopCategories().catch(() => []),
    ])
    guaranteeOptions.value = guarantees
    shopCategoryTree.value = shopCats
  } catch {
    // Non-fatal
  }
}

async function handleCreateShopCategory() {
  shopCatError.value = ''
  const name = shopCatForm.name.trim()
  if (!name) {
    shopCatError.value = '请输入分类名称'
    return
  }
  const sortOrder = Number.parseInt(shopCatForm.sortOrder || '0', 10) || 0
  try {
    await api.createShopCategory({
      parentId: shopCatForm.parentId || null,
      name,
      sortOrder,
    })
    toast.success('店铺自定义分类创建成功')
    shopCatForm.name = ''
    shopCatForm.parentId = ''
    shopCategoryTree.value = await api.listShopCategories()
  } catch (error) {
    shopCatError.value = error instanceof ApiError ? error.message : '创建分类失败'
  }
}

async function handleBindGuarantees() {
  if (!detailSpu.value) return
  try {
    const updated = await api.bindSpuGuarantees(detailSpu.value.id, selectedGuaranteeIds.value)
    detailSpu.value = updated.spu
    detailSkus.value = updated.skus
    toast.success('保障服务标签已保存')
    await fetchSpus()
  } catch (error) {
    toast.error(error instanceof ApiError ? error.message : '绑定保障标签失败')
  }
}

async function handleBindShopCategories() {
  if (!detailSpu.value) return
  try {
    shopCategoryTree.value = await api.bindSpuShopCategories(detailSpu.value.id, selectedShopCategoryIds.value)
    toast.success('店铺自定义分类绑定已保存')
  } catch (error) {
    toast.error(error instanceof ApiError ? error.message : '绑定店铺分类失败')
  }
}

async function loadSpuReviews(spuId: string) {
  try {
    const res = await api.listReviews({ spuId, page: 1, pageSize: 20 })
    spuReviews.value = res.items
  } catch {
    spuReviews.value = []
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
    if (detailSpu.value) {
      await loadSpuReviews(detailSpu.value.id)
    }
  } catch (error) {
    toast.error(error instanceof ApiError ? error.message : '回复评价失败')
  }
}

async function refreshDetail(spuId: string) {
  detailLoading.value = true
  detailStoreHint.value = ''
  try {
    const detail = await api.getSpu(spuId)
    detailSpu.value = detail.spu
    detailSkus.value = detail.skus
    selectedGuaranteeIds.value = (detail.spu.guarantees ?? []).map((g) => g.id)
  } catch (error) {
    detailStoreHint.value = error instanceof ApiError ? error.message : '获取 SPU 详情失败'
  } finally {
    detailLoading.value = false
  }
}

async function openDetail(spu: SpuView) {
  detailSpu.value = spu
  detailSkus.value = []
  addSkuOpen.value = false
  activeInventorySku.value = null
  inventoryView.value = null
  inventoryLogs.value = []
  selectedShopCategoryIds.value = []
  spuReviews.value = []
  detailOpen.value = true
  await Promise.all([refreshDetail(spu.id), fetchGuaranteesAndShopCategories(), loadSpuReviews(spu.id)])
}

async function handleAddSku() {
  if (!detailSpu.value) return
  addSkuError.value = ''
  const initialStock = Number(addSkuForm.initialStock)
  if (
    !addSkuForm.skuCode.trim() ||
    !addSkuForm.skuName.trim() ||
    addSkuForm.salePriceCents == null ||
    addSkuForm.salePriceCents <= 0 ||
    !Number.isInteger(initialStock) ||
    initialStock < 0
  ) {
    addSkuError.value = '请填写 SKU 编码、名称、正整数售价与非负初始库存'
    return
  }
  try {
    await api.addSku(detailSpu.value.id, {
      skuCode: addSkuForm.skuCode.trim(),
      skuName: addSkuForm.skuName.trim(),
      spec: addSkuForm.specLabel.trim()
        ? { label: addSkuForm.specLabel.trim() }
        : { label: addSkuForm.skuName.trim() },
      salePriceCents: addSkuForm.salePriceCents,
      marketPriceCents: addSkuForm.marketPriceCents ?? addSkuForm.salePriceCents,
      costPriceCents: 0,
      weightGrams: 500,
      warehouseCode: 'DEFAULT',
      initialStock,
    })
    toast.success(`SKU ${addSkuForm.skuName.trim()} 追加成功`)
    addSkuOpen.value = false
    addSkuForm.skuCode = ''
    addSkuForm.skuName = ''
    addSkuForm.specLabel = ''
    await refreshDetail(detailSpu.value.id)
    await fetchSpus()
  } catch (error) {
    addSkuError.value = error instanceof ApiError ? error.message : '追加 SKU 失败'
  }
}

async function openSkuInventory(sku: AdminSkuView) {
  activeInventorySku.value = sku
  inventoryLoading.value = true
  adjustError.value = ''
  adjustDelta.value = '10'
  adjustRemark.value = ''
  try {
    const [inv, logsPage] = await Promise.all([
      api.getInventory(sku.id),
      api.listInventoryLogs(sku.id, { page: 1, pageSize: 10 }),
    ])
    inventoryView.value = inv
    inventoryLogs.value = logsPage.items
  } catch (error) {
    adjustError.value = error instanceof ApiError ? error.message : '读取库存与流水失败'
  } finally {
    inventoryLoading.value = false
  }
}

async function handleAdjustInventory() {
  if (!activeInventorySku.value || !detailSpu.value) return
  adjustError.value = ''
  const delta = Number(adjustDelta.value)
  if (!Number.isInteger(delta) || delta === 0) {
    adjustError.value = '增减数量必须为非零整数'
    return
  }
  try {
    const res = await api.adjustInventory(activeInventorySku.value.id, {
      deltaQty: delta,
      idempotencyKey: createIdempotencyKey(),
      remark: adjustRemark.value.trim() || null,
    })
    inventoryView.value = res.inventory
    toast.success(`库存已更新为可用 ${res.inventory.availableQty}`)
    adjustRemark.value = ''
    const logsPage = await api.listInventoryLogs(activeInventorySku.value.id, { page: 1, pageSize: 10 })
    inventoryLogs.value = logsPage.items
    await refreshDetail(detailSpu.value.id)
  } catch (error) {
    adjustError.value = error instanceof ApiError ? error.message : '调整库存失败'
  }
}

function canPublish(spu: SpuView): boolean {
  return (
    spu.saleStatus !== 'FORCE_OFF_SHELF' &&
    spu.auditStatus !== 'APPROVED' &&
    spu.auditStatus !== 'PENDING'
  )
}

function canToggleSaleStatus(spu: SpuView): boolean {
  return spu.auditStatus === 'APPROVED' && spu.saleStatus !== 'FORCE_OFF_SHELF'
}

onMounted(async () => {
  await Promise.all([
    fetchCategories(),
    fetchShippingTemplates(),
    fetchGuaranteesAndShopCategories(),
    fetchSpus(),
  ])
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">商品与库存管理</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          维护本店 SPU/SKU、库存增减、运费模板绑定与提审上架；商户 ID 由登录令牌自动绑定。
        </p>
      </div>

      <div class="flex items-center gap-2">
        <Button
          type="button"
          variant="outline"
          size="sm"
          data-testid="open-shop-categories-btn"
          @click="shopCatDialogOpen = true"
        >
          店铺自定义分类
        </Button>
        <Button type="button" variant="outline" size="sm" :disabled="loading" @click="fetchSpus">
          <RefreshCw :class="{ 'animate-spin': loading }" />
          刷新
        </Button>
        <Button type="button" data-testid="open-create-spu-btn" @click="openCreateModal">
          <Plus />
          新建商品
        </Button>
      </div>
    </div>

    <!-- Filters -->
    <Card>
      <CardContent class="grid gap-3 p-4 sm:grid-cols-2 lg:grid-cols-5">
        <Select
          v-model="filters.auditStatus"
          data-testid="filter-audit-status"
          :options="[
            { label: '全部审核状态', value: '' },
            { label: '草稿 (DRAFT)', value: 'DRAFT' },
            { label: '未提审 (NOT_SUBMITTED)', value: 'NOT_SUBMITTED' },
            { label: '待审核 (PENDING)', value: 'PENDING' },
            { label: '已通过 (APPROVED)', value: 'APPROVED' },
            { label: '已驳回 (REJECTED)', value: 'REJECTED' },
          ]"
        />
        <Select
          v-model="filters.saleStatus"
          data-testid="filter-sale-status"
          :options="[
            { label: '全部上下架状态', value: '' },
            { label: '在售中 (ON_SALE)', value: 'ON_SALE' },
            { label: '已下架 (OFF_SALE)', value: 'OFF_SALE' },
            { label: '平台强制下架 (FORCE_OFF_SHELF)', value: 'FORCE_OFF_SHELF' },
          ]"
        />
        <Select
          v-model="filters.categoryId"
          :options="[
            { label: '全部类目', value: '' },
            ...categoryOptions.map((c) => ({ label: c.label, value: c.id })),
          ]"
        />
        <Input v-model="filters.keyword" placeholder="搜索商品标题或 SPU 编码" @keyup.enter="applyFilters" />
        <div class="flex gap-2">
          <Button type="button" class="flex-1" @click="applyFilters">筛选</Button>
          <Button type="button" variant="outline" @click="resetFilters">重置</Button>
        </div>
      </CardContent>
    </Card>

    <!-- List -->
    <Card>
      <CardContent class="p-0">
        <div v-if="loading" class="space-y-3 p-6">
          <Skeleton class="h-10 w-full" />
          <Skeleton class="h-10 w-full" />
          <Skeleton class="h-10 w-full" />
        </div>
        <div v-else-if="errorMessage" class="p-6">
          <ErrorState :message="errorMessage" @retry="fetchSpus" />
        </div>
        <div v-else-if="spus.length === 0" class="p-6">
          <EmptyState title="暂无本店商品" description="点击右上角「新建商品」创建 SPU 并提交平台审核" :icon="Package" />
        </div>
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>SPU 编码 / 标题</TableHead>
              <TableHead>类目</TableHead>
              <TableHead>价格区间</TableHead>
              <TableHead>审核状态</TableHead>
              <TableHead>上架状态</TableHead>
              <TableHead>更新时间</TableHead>
              <TableHead class="text-right">操作</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow v-for="spu in spus" :key="spu.id" :data-testid="`spu-row-${spu.spuCode}`">
              <TableCell>
                <div class="font-medium text-foreground">{{ spu.title }}</div>
                <div class="font-mono text-xs text-muted-foreground">{{ spu.spuCode }} · #{{ spu.id }}</div>
              </TableCell>
              <TableCell class="text-xs">
                {{ categoryNameMap.get(spu.categoryId) || `#${spu.categoryId}` }}
              </TableCell>
              <TableCell class="text-xs">
                <MoneyText :cents="spu.minPriceCents" />
                <template v-if="spu.maxPriceCents !== spu.minPriceCents">
                  ~ <MoneyText :cents="spu.maxPriceCents" />
                </template>
              </TableCell>
              <TableCell>
                <StatusBadge :status="spu.auditStatus" :data-testid="`spu-audit-${spu.spuCode}`" />
              </TableCell>
              <TableCell>
                <StatusBadge :status="spu.saleStatus" :data-testid="`spu-sale-${spu.spuCode}`" />
              </TableCell>
              <TableCell class="text-xs">
                <UtcDateTime :value="spu.updatedAt" />
              </TableCell>
              <TableCell class="text-right">
                <div class="inline-flex flex-wrap items-center justify-end gap-1.5">
                  <Button
                    v-if="spu.saleStatus === 'FORCE_OFF_SHELF'"
                    type="button"
                    size="sm"
                    variant="outline"
                    :data-testid="`rectify-spu-${spu.spuCode}`"
                    @click="openEditModal(spu)"
                  >
                    <Edit class="size-3.5" />
                    整改编辑
                  </Button>
                  <Button
                    v-else
                    type="button"
                    size="sm"
                    variant="ghost"
                    :data-testid="`edit-spu-${spu.spuCode}`"
                    @click="openEditModal(spu)"
                  >
                    <Edit class="size-3.5" />
                    编辑
                  </Button>

                  <IdempotentButton
                    v-if="canToggleSaleStatus(spu)"
                    size="sm"
                    variant="outline"
                    :data-testid="`toggle-sale-spu-${spu.spuCode}`"
                    :action="() => handleToggleSaleStatus(spu)"
                  >
                    {{ spu.saleStatus === 'ON_SALE' ? '下架' : '上架' }}
                  </IdempotentButton>

                  <IdempotentButton
                    v-if="canPublish(spu)"
                    size="sm"
                    :data-testid="`publish-spu-${spu.spuCode}`"
                    :action="() => handlePublishSpu(spu)"
                  >
                    <Send class="size-3.5" />
                    提交审核
                  </IdempotentButton>
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    :data-testid="`detail-spu-${spu.spuCode}`"
                    @click="openDetail(spu)"
                  >
                    <Eye class="size-3.5" />
                    详情与库存
                  </Button>
                </div>
              </TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </CardContent>
    </Card>

    <Pagination
      v-if="total > pageSize"
      v-model:page="page"
      :total="total"
      :page-size="pageSize"
      @update:page="fetchSpus"
    />

    <!-- Create SPU + SKU Modal -->
    <Dialog v-model:open="createOpen">
      <DialogContent class="max-w-2xl max-h-[85vh] overflow-y-auto">
        <DialogHeader>
          <DialogTitle>新建商品 (SPU &amp; SKU)</DialogTitle>
          <DialogDescription>创建商品草稿并初始化 SKU 库存，随后可提交审核。</DialogDescription>
        </DialogHeader>
        <div class="space-y-4">
          <div class="grid gap-3 sm:grid-cols-2">
            <div class="space-y-1.5">
              <label for="spu-code" class="text-xs font-medium text-foreground">SPU 编码 *</label>
              <Input id="spu-code" v-model="createForm.spuCode" data-testid="create-spu-code" />
            </div>
            <div class="space-y-1.5">
              <label for="spu-category" class="text-xs font-medium text-foreground">所属类目 *</label>
              <Select
                v-if="categoryOptions.length > 0"
                id="spu-category"
                v-model="createForm.categoryId"
                data-testid="create-spu-category"
                :options="categoryOptions.map((c) => ({ label: c.label, value: c.id }))"
              />
              <Input
                v-else
                id="spu-category"
                v-model="createForm.categoryId"
                data-testid="create-spu-category"
                placeholder="输入类目 ID"
              />
            </div>
            <div class="space-y-1.5 sm:col-span-2">
              <label for="spu-title" class="text-xs font-medium text-foreground">商品标题 *</label>
              <Input
                id="spu-title"
                v-model="createForm.title"
                data-testid="create-spu-title"
                placeholder="如 阿尔法严选智能台灯"
              />
            </div>
            <div class="space-y-1.5">
              <label for="spu-item-type" class="text-xs font-medium text-foreground">商品类型</label>
              <Select
                id="spu-item-type"
                v-model="createForm.itemType"
                :options="[
                  { label: '实物商品 (PHYSICAL)', value: 'PHYSICAL' },
                  { label: '虚拟商品 (VIRTUAL)', value: 'VIRTUAL' },
                ]"
              />
            </div>
            <div class="space-y-1.5">
              <label for="spu-ship-tpl" class="text-xs font-medium text-foreground">运费模板（可选）</label>
              <Select
                v-if="shippingTemplates.length > 0"
                id="spu-ship-tpl"
                v-model="createForm.shippingTemplateId"
                :options="shippingTemplateOptions"
              />
              <Input
                v-else
                id="spu-ship-tpl"
                v-model="createForm.shippingTemplateId"
                placeholder="留空则免运费/默认"
              />
            </div>
          </div>

          <div class="space-y-2 border-t border-border pt-3">
            <div class="flex items-center justify-between">
              <h3 class="text-sm font-semibold text-foreground">SKU 规格与初始库存</h3>
              <Button type="button" variant="outline" size="sm" @click="addSkuRow">
                <Plus class="size-3.5" />
                添加 SKU
              </Button>
            </div>

            <div
              v-for="(row, idx) in createForm.skus"
              :key="idx"
              class="space-y-3 rounded-xl border border-border bg-muted/20 p-3"
            >
              <div class="flex items-center justify-between">
                <span class="text-xs font-medium text-muted-foreground">SKU #{{ idx + 1 }}</span>
                <Button
                  v-if="createForm.skus.length > 1"
                  type="button"
                  variant="ghost"
                  size="sm"
                  class="h-6 px-2 text-xs text-danger"
                  @click="removeSkuRow(idx)"
                >
                  <Trash2 class="size-3" />
                  移除
                </Button>
              </div>
              <div class="grid gap-3 sm:grid-cols-3">
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">SKU 编码 *</label>
                  <Input v-model="row.skuCode" :data-testid="`sku-code-${idx}`" />
                </div>
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">SKU 名称 *</label>
                  <Input v-model="row.skuName" :data-testid="`sku-name-${idx}`" />
                </div>
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">初始库存 *</label>
                  <Input v-model="row.initialStock" inputmode="numeric" :data-testid="`sku-stock-${idx}`" />
                </div>
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">售价 *</label>
                  <MoneyInput v-model="row.salePriceCents" :min-cents="1" :data-testid="`sku-price-${idx}`" />
                </div>
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">划线价</label>
                  <MoneyInput v-model="row.marketPriceCents" />
                </div>
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">规格标签</label>
                  <Input v-model="row.specLabel" />
                </div>
              </div>
            </div>
          </div>

          <p
            v-if="createError"
            role="alert"
            data-testid="create-spu-error"
            class="rounded-md bg-danger/10 px-3 py-2 text-xs text-danger"
          >
            {{ createError }}
          </p>
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="createOpen = false">取消</Button>
          <IdempotentButton data-testid="create-spu-submit" :action="handleCreateSpu">
            保存并创建商品
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <!-- Edit / Rectify SPU Modal -->
    <Dialog v-model:open="editOpen">
      <DialogContent class="max-w-lg">
        <DialogHeader>
          <DialogTitle>
            {{ editingSpu?.saleStatus === 'FORCE_OFF_SHELF' ? '违规商品整改编辑' : '编辑商品信息' }}
          </DialogTitle>
          <DialogDescription>
            SPU：{{ editingSpu?.spuCode }} (v{{ editForm.version }})。保存修改后将重置为 OFF_SALE + 未提审，需重新提审发布。
          </DialogDescription>
        </DialogHeader>

        <div class="space-y-3">
          <div
            v-if="editingSpu?.saleStatus === 'FORCE_OFF_SHELF'"
            class="flex items-start gap-2 rounded-lg border border-danger/30 bg-danger/10 p-3 text-xs text-danger"
          >
            <AlertTriangle class="mt-0.5 size-4 shrink-0" />
            <div>
              <p class="font-semibold">该商品已被平台强制下架</p>
              <p class="mt-0.5">平台备注：{{ editingSpu.auditRemark || '请按合规规范整改标题与属性后重提审核' }}</p>
            </div>
          </div>

          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">商品标题 *</label>
            <Input v-model="editForm.title" data-testid="edit-spu-title" />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">副标题</label>
            <Input v-model="editForm.subtitle" data-testid="edit-spu-subtitle" />
          </div>
          <div class="grid gap-3 sm:grid-cols-2">
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">类目 *</label>
              <Select
                v-if="categoryOptions.length > 0"
                v-model="editForm.categoryId"
                :options="categoryOptions.map((c) => ({ label: c.label, value: c.id }))"
              />
              <Input v-else v-model="editForm.categoryId" />
            </div>
            <div class="space-y-1.5">
              <label class="text-xs font-medium text-foreground">运费模板</label>
              <Select
                v-if="shippingTemplates.length > 0"
                v-model="editForm.shippingTemplateId"
                :options="shippingTemplateOptions"
              />
              <Input v-else v-model="editForm.shippingTemplateId" />
            </div>
          </div>
          <p v-if="editError" class="rounded-md bg-danger/10 px-3 py-2 text-xs text-danger">
            {{ editError }}
          </p>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="editOpen = false">取消</Button>
          <IdempotentButton data-testid="edit-spu-submit" :action="handleUpdateSpu">
            保存修改
          </IdempotentButton>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <!-- Detail & Inventory Drawer -->
    <Drawer v-model:open="detailOpen">
      <DrawerContent>
        <DrawerHeader>
          <DrawerTitle>{{ detailSpu?.title || '商品详情' }}</DrawerTitle>
          <DrawerDescription>
            SPU：{{ detailSpu?.spuCode }} · ID #{{ detailSpu?.id }}
          </DrawerDescription>
        </DrawerHeader>
        <DrawerBody class="space-y-4">
          <div
            v-if="detailSpu?.saleStatus === 'FORCE_OFF_SHELF'"
            data-testid="force-off-shelf-banner"
            class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-danger/30 bg-danger/10 p-3 text-xs text-danger"
          >
            <div>
              <p class="font-semibold">已被平台强制下架 (FORCE_OFF_SHELF)</p>
              <p class="mt-0.5">原因：{{ detailSpu.auditRemark || '平台风控处置' }}</p>
            </div>
            <Button
              size="sm"
              variant="outline"
              data-testid="drawer-rectify-spu-btn"
              @click="() => { if (detailSpu) openEditModal(detailSpu) }"
            >
              去整改编辑
            </Button>
          </div>

          <div v-if="detailSpu" class="grid grid-cols-2 gap-3 rounded-xl border border-border p-4 text-xs">
            <div>
              <p class="text-muted-foreground">审核状态</p>
              <div class="mt-1"><StatusBadge :status="detailSpu.auditStatus" /></div>
            </div>
            <div>
              <p class="text-muted-foreground">上架状态</p>
              <div class="mt-1"><StatusBadge :status="detailSpu.saleStatus" /></div>
            </div>
            <div>
              <p class="text-muted-foreground">价格区间</p>
              <p class="mt-1 font-medium">
                <MoneyText :cents="detailSpu.minPriceCents" /> ~ <MoneyText :cents="detailSpu.maxPriceCents" />
              </p>
            </div>
            <div>
              <p class="text-muted-foreground">审核备注</p>
              <p class="mt-1 text-foreground">{{ detailSpu.auditRemark || '—' }}</p>
            </div>
          </div>

          <div class="space-y-2">
            <div class="flex items-center justify-between">
              <h3 class="text-sm font-semibold text-foreground">SKU 与实时库存</h3>
              <Button
                v-if="detailSpu"
                type="button"
                size="sm"
                variant="outline"
                data-testid="toggle-add-sku-btn"
                @click="addSkuOpen = !addSkuOpen"
              >
                <Plus class="size-3.5" />
                {{ addSkuOpen ? '收起' : '追加 SKU' }}
              </Button>
            </div>

            <div v-if="addSkuOpen" class="space-y-3 rounded-xl border border-border bg-muted/20 p-3 text-xs">
              <div class="grid gap-2 sm:grid-cols-2">
                <Input v-model="addSkuForm.skuCode" data-testid="add-sku-code" placeholder="SKU 编码" />
                <Input v-model="addSkuForm.skuName" data-testid="add-sku-name" placeholder="SKU 名称" />
                <MoneyInput v-model="addSkuForm.salePriceCents" :min-cents="1" data-testid="add-sku-price" />
                <Input v-model="addSkuForm.initialStock" type="number" min="0" data-testid="add-sku-stock" placeholder="初始库存" />
              </div>
              <p v-if="addSkuError" class="text-danger">{{ addSkuError }}</p>
              <div class="flex justify-end">
                <IdempotentButton size="sm" data-testid="add-sku-submit" :action="handleAddSku">
                  确认追加 SKU
                </IdempotentButton>
              </div>
            </div>

            <div v-if="detailLoading" class="space-y-2">
              <Skeleton class="h-14 w-full" />
              <Skeleton class="h-14 w-full" />
            </div>
            <div v-else-if="detailSkus.length > 0" class="space-y-2">
              <div
                v-for="sku in detailSkus"
                :key="sku.id"
                class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border p-3 text-xs"
              >
                <div>
                  <p class="font-medium text-foreground">{{ sku.skuName }}（{{ sku.skuCode }}）</p>
                  <p class="text-muted-foreground">
                    可用 {{ sku.availableQty }} · 预占 {{ sku.reservedQty }} · 已售 {{ sku.soldQty }}
                  </p>
                </div>
                <div class="flex items-center gap-2">
                  <MoneyText :cents="sku.salePriceCents" />
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    :data-testid="`sku-inventory-btn-${sku.skuCode}`"
                    @click="openSkuInventory(sku)"
                  >
                    <Boxes class="size-3.5" />
                    库存
                  </Button>
                </div>
              </div>
            </div>
            <p v-else class="rounded-lg border border-border bg-muted/30 p-3 text-xs text-muted-foreground">
              {{ detailStoreHint || '当前 SPU 暂无 SKU 明细。' }}
            </p>
          </div>

          <div
            v-if="activeInventorySku"
            data-testid="sku-inventory-panel"
            class="space-y-3 rounded-xl border border-border p-3 text-xs"
          >
            <div class="flex items-center justify-between">
              <span class="font-semibold text-foreground">
                库存管理：{{ activeInventorySku.skuName }} ({{ activeInventorySku.skuCode }})
              </span>
              <Badge v-if="inventoryView" variant="outline">
                可用 {{ inventoryView.availableQty }} · 预占 {{ inventoryView.reservedQty }}
              </Badge>
            </div>
            <div class="grid gap-2 sm:grid-cols-3">
              <Input
                v-model="adjustDelta"
                data-testid="inventory-delta-input"
                type="number"
                placeholder="增减数量 (+/-)"
              />
              <Input
                v-model="adjustRemark"
                data-testid="inventory-remark-input"
                placeholder="调整备注（可选）"
              />
              <IdempotentButton
                size="sm"
                data-testid="inventory-adjust-submit"
                :action="handleAdjustInventory"
              >
                幂等调库存
              </IdempotentButton>
            </div>
            <p v-if="adjustError" class="text-danger">{{ adjustError }}</p>
            <div v-if="inventoryLoading">
              <Skeleton class="h-12 w-full" />
            </div>
            <div v-else-if="inventoryLogs.length > 0" class="space-y-1.5">
              <p class="font-medium text-muted-foreground">最近库存流水</p>
              <div
                v-for="log in inventoryLogs"
                :key="log.id"
                class="flex items-center justify-between rounded border border-border/60 px-2.5 py-1.5"
              >
                <div>
                  <span class="font-mono font-medium">{{ log.changeType }}</span>
                  <span class="ml-2 text-muted-foreground">{{ log.remark || log.bizNo || '—' }}</span>
                </div>
                <div class="font-mono">
                  <span :class="log.deltaAvailable >= 0 ? 'text-primary' : 'text-danger'">
                    {{ log.deltaAvailable >= 0 ? `+${log.deltaAvailable}` : log.deltaAvailable }}
                  </span>
                </div>
              </div>
            </div>
          </div>

          <!-- S2 Guarantee Badges Binding -->
          <div v-if="guaranteeOptions.length > 0" class="space-y-3 rounded-xl border border-border p-3 text-xs">
            <div class="flex items-center justify-between">
              <span class="font-semibold text-foreground">商品保障服务标签</span>
              <Button type="button" size="sm" data-testid="merchant-bind-guarantees-btn" @click="handleBindGuarantees">
                保存保障标签
              </Button>
            </div>
            <div class="flex flex-wrap gap-3">
              <label
                v-for="g in guaranteeOptions"
                :key="g.id"
                class="flex items-center gap-1.5 cursor-pointer"
              >
                <input v-model="selectedGuaranteeIds" type="checkbox" :value="g.id" class="size-3.5 rounded border-border" />
                <span>{{ g.name }}</span>
              </label>
            </div>
          </div>

          <!-- S2 Shop Two-Level Custom Category Binding -->
          <div v-if="shopCategoryTree.length > 0" class="space-y-3 rounded-xl border border-border p-3 text-xs">
            <div class="flex items-center justify-between">
              <span class="font-semibold text-foreground">店铺两级自定义分类</span>
              <Button type="button" size="sm" data-testid="merchant-bind-shop-cats-btn" @click="handleBindShopCategories">
                保存店铺分类
              </Button>
            </div>
            <div class="space-y-2">
              <div v-for="root in shopCategoryTree" :key="root.id" class="space-y-1">
                <label class="flex items-center gap-1.5 font-medium cursor-pointer">
                  <input v-model="selectedShopCategoryIds" type="checkbox" :value="root.id" class="size-3.5 rounded border-border" />
                  <span>{{ root.name }}</span>
                </label>
                <div v-if="root.children.length > 0" class="ml-5 flex flex-wrap gap-3">
                  <label
                    v-for="child in root.children"
                    :key="child.id"
                    class="flex items-center gap-1.5 text-muted-foreground cursor-pointer"
                  >
                    <input v-model="selectedShopCategoryIds" type="checkbox" :value="child.id" class="size-3.5 rounded border-border" />
                    <span>{{ child.name }}</span>
                  </label>
                </div>
              </div>
            </div>
          </div>

          <!-- S2 Product Reviews & Merchant Reply -->
          <div class="space-y-2 rounded-xl border border-border p-3 text-xs">
            <p class="font-semibold text-foreground">买家评价与商家回复（{{ spuReviews.length }} 条）</p>
            <div v-if="spuReviews.length === 0" class="text-muted-foreground">暂无商品评价</div>
            <div v-else class="space-y-2">
              <div v-for="rev in spuReviews" :key="rev.reviewNo" class="space-y-1.5 rounded-lg border border-border p-2.5">
                <div class="flex items-center justify-between gap-2">
                  <span class="font-medium">{{ rev.memberNickname }} · {{ rev.skuName }}</span>
                  <Badge variant="outline">{{ rev.rating }} ★</Badge>
                </div>
                <p>{{ rev.content || '（无文字内容）' }}</p>
                <p v-if="rev.merchantReply" class="rounded bg-muted/50 px-2 py-1 text-muted-foreground">
                  商家回复：{{ rev.merchantReply }}
                </p>
                <div v-else class="flex items-center gap-2">
                  <Input v-model="reviewReplyDrafts[rev.reviewNo]" placeholder="输入商家回复" class="h-8 text-xs" />
                  <Button type="button" size="sm" @click="handleReplyReview(rev.reviewNo)">回复</Button>
                </div>
              </div>
            </div>
          </div>
        </DrawerBody>
      </DrawerContent>
    </Drawer>

    <!-- Shop 2-Level Custom Categories Dialog -->
    <Dialog v-model:open="shopCatDialogOpen">
      <DialogContent class="max-w-lg">
        <DialogHeader>
          <DialogTitle>店铺两级自定义分类管理</DialogTitle>
          <DialogDescription>创建一级或二级店铺自定义分类，支持在店铺主页按分类筛选在架商品。</DialogDescription>
        </DialogHeader>
        <div class="space-y-4">
          <div class="grid gap-2 sm:grid-cols-3">
            <Select v-model="shopCatForm.parentId">
              <option value="">作为一级分类</option>
              <option v-for="root in shopCategoryTree" :key="root.id" :value="root.id">
                挂在「{{ root.name }}」下（二级）
              </option>
            </Select>
            <Input v-model="shopCatForm.name" placeholder="分类名称" data-testid="shop-cat-name-input" />
            <Button type="button" data-testid="shop-cat-create-btn" @click="handleCreateShopCategory">
              添加分类
            </Button>
          </div>
          <p v-if="shopCatError" class="text-xs text-danger">{{ shopCatError }}</p>
          <div v-if="shopCategoryTree.length === 0" class="text-xs text-muted-foreground">暂无店铺自定义分类</div>
          <div v-else class="max-h-60 space-y-2 overflow-y-auto rounded-lg border border-border p-3 text-xs">
            <div v-for="root in shopCategoryTree" :key="root.id" class="space-y-1">
              <div class="flex items-center justify-between font-semibold">
                <span>L1 · {{ root.name }}</span>
                <StatusBadge :status="root.status" />
              </div>
              <div v-for="child in root.children" :key="child.id" class="ml-4 flex items-center justify-between text-muted-foreground">
                <span>└ L2 · {{ child.name }}</span>
                <StatusBadge :status="child.status" />
              </div>
            </div>
          </div>
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="shopCatDialogOpen = false">关闭</Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </div>
</template>
