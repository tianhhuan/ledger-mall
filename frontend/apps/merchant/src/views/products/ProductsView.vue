<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { Eye, Package, Plus, RefreshCw, Send, Trash2 } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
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
  ItemType,
  SaleStatus,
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
const skuCache = new Map<string, AdminSkuView[]>()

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

const detailOpen = ref(false)
const detailSpu = shallowRef<SpuView | null>(null)
const detailSkus = shallowRef<AdminSkuView[]>([])
const detailStoreHint = ref('')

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

function emptySkuRow(index = 1): SkuDraftRow {
  return {
    skuCode: `SKU-${Date.now().toString().slice(-4)}-${index}`,
    skuName: `规格 ${index}`,
    specLabel: '标准版',
    salePriceCents: 10_000,
    marketPriceCents: 12_000,
    initialStock: '20',
  }
}

async function fetchCategories() {
  try {
    const tree = await api.listCategories()
    categoryOptions.value = flattenCategories(tree)
  } catch {
    // Non-fatal; allow manual categoryId fallback if needed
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
    errorMessage.value = error instanceof Error ? error.message : '加载本店商品失败'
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
  page.value = 1
  void fetchSpus()
}

function openCreateModal() {
  createError.value = ''
  createForm.spuCode = `SPU-${Date.now().toString().slice(-6)}`
  createForm.categoryId = categoryOptions.value[0]?.id ?? ''
  createForm.title = ''
  createForm.subtitle = ''
  createForm.itemType = 'PHYSICAL'
  createForm.shippingTemplateId = ''
  createForm.skus = [emptySkuRow(1)]
  createOpen.value = true
}

function addSkuRow() {
  createForm.skus.push(emptySkuRow(createForm.skus.length + 1))
}

function removeSkuRow(idx: number) {
  if (createForm.skus.length <= 1) return
  createForm.skus.splice(idx, 1)
}

async function handleCreateSpu() {
  createError.value = ''
  if (!createForm.spuCode.trim() || !createForm.categoryId.trim() || !createForm.title.trim()) {
    createError.value = '请完整填写 SPU 编码、所属类目与商品标题'
    return
  }
  if (createForm.skus.length === 0) {
    createError.value = '请至少添加一个 SKU 规格'
    return
  }

  const parsedSkus = []
  for (const row of createForm.skus) {
    if (!row.skuCode.trim() || !row.skuName.trim()) {
      createError.value = '每个 SKU 均须填写编码和名称'
      return
    }
    if (row.salePriceCents === null || row.salePriceCents <= 0) {
      createError.value = `SKU ${row.skuCode} 销售价必须大于 0`
      return
    }
    const stock = Number.parseInt(row.initialStock.trim() || '0', 10)
    if (!Number.isSafeInteger(stock) || stock < 0) {
      createError.value = `SKU ${row.skuCode} 初始库存必须是非负整数`
      return
    }
    parsedSkus.push({
      skuCode: row.skuCode.trim(),
      skuName: row.skuName.trim(),
      spec: { 规格: row.specLabel.trim() || row.skuName.trim() },
      salePriceCents: row.salePriceCents,
      marketPriceCents: row.marketPriceCents ?? 0,
      initialStock: stock,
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
    skuCache.set(detail.spu.id, detail.skus)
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

async function handlePublishSpu(spu: SpuView) {
  try {
    const updated = await api.publishSpu(spu.id)
    skuCache.set(updated.spu.id, updated.skus)
    toast.success(`商品 ${updated.spu.title} 已提交平台审核（${updated.spu.auditStatus}）`)
    await fetchSpus()
    if (detailSpu.value?.id === updated.spu.id) {
      detailSpu.value = updated.spu
      detailSkus.value = updated.skus
    }
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '提审商品失败')
  }
}

async function openDetail(spu: SpuView) {
  detailSpu.value = spu
  detailSkus.value = skuCache.get(spu.id) ?? []
  detailStoreHint.value = ''
  detailOpen.value = true

  if (detailSkus.value.length === 0 && spu.auditStatus === 'APPROVED' && spu.saleStatus === 'ON_SALE') {
    try {
      const storeDetail = await api.getStoreSpuDetail(spu.id)
      detailSkus.value = storeDetail.skus.map((s) => ({
        id: s.id,
        tenantId: spu.tenantId,
        merchantId: spu.merchantId,
        spuId: s.spuId,
        skuCode: s.skuCode,
        skuName: s.skuName,
        spec: s.spec,
        specHash: '',
        salePriceCents: s.salePriceCents,
        marketPriceCents: s.marketPriceCents,
        costPriceCents: 0,
        weightGrams: s.weightGrams,
        warehouseCode: 'DEFAULT',
        status: s.status,
        availableQty: s.availableQty,
        reservedQty: 0,
        soldQty: 0,
        version: 1,
        createdAt: spu.createdAt,
        updatedAt: spu.updatedAt,
      }))
    } catch {
      detailStoreHint.value = '在售 SKU 明细暂不可用'
    }
  }
}

function canPublish(spu: SpuView): boolean {
  return spu.auditStatus !== 'APPROVED' && spu.auditStatus !== 'PENDING'
}

onMounted(async () => {
  await Promise.all([fetchCategories(), fetchSpus()])
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-foreground">商品与库存管理</h1>
        <p class="mt-1 text-sm text-muted-foreground">
          创建归属当前商户的 SPU 与 SKU 并提审；商户 ID 严格由服务端从登录令牌自动绑定。
        </p>
      </div>

      <div class="flex items-center gap-2">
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
            { label: '草稿 / 未提审 (DRAFT)', value: 'DRAFT' },
            { label: '未提审 (NOT_SUBMITTED)', value: 'NOT_SUBMITTED' },
            { label: '待审核 (PENDING)', value: 'PENDING' },
            { label: '已通过 (APPROVED)', value: 'APPROVED' },
            { label: '已驳回 (REJECTED)', value: 'REJECTED' },
          ]"
        />
        <Select
          v-model="filters.saleStatus"
          :options="[
            { label: '全部上下架状态', value: '' },
            { label: '在售中 (ON_SALE)', value: 'ON_SALE' },
            { label: '已下架 (OFF_SALE)', value: 'OFF_SALE' },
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
                <StatusBadge :status="spu.saleStatus" />
              </TableCell>
              <TableCell class="text-xs">
                <UtcDateTime :value="spu.updatedAt" />
              </TableCell>
              <TableCell class="text-right">
                <div class="inline-flex items-center gap-2">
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
                    详情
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
      <DialogContent class="max-w-2xl">
        <DialogHeader>
          <DialogTitle>新建本店商品（SPU + SKU）</DialogTitle>
          <DialogDescription>
            商品提交后初始状态为未提审/草稿，需点击「提交审核」推进至 PENDING 等待平台审核上架。
          </DialogDescription>
        </DialogHeader>

        <div class="max-h-[65vh] space-y-4 overflow-y-auto pr-1">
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
              <label for="spu-ship-tpl" class="text-xs font-medium text-foreground">运费模板 ID（可选）</label>
              <Input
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
                <div class="space-y-1 sm:col-span-2">
                  <label class="text-[11px] font-medium text-muted-foreground">销售价（元，自动转整数分）*</label>
                  <MoneyInput v-model="row.salePriceCents" :min-cents="1" :data-testid="`sku-price-${idx}`" />
                </div>
                <div class="space-y-1">
                  <label class="text-[11px] font-medium text-muted-foreground">规格值</label>
                  <Input v-model="row.specLabel" placeholder="标准版" />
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

    <!-- Detail Drawer -->
    <Drawer v-model:open="detailOpen">
      <DrawerContent>
        <DrawerHeader>
          <DrawerTitle>{{ detailSpu?.title || '商品详情' }}</DrawerTitle>
          <DrawerDescription>
            SPU：{{ detailSpu?.spuCode }} · ID #{{ detailSpu?.id }}
          </DrawerDescription>
        </DrawerHeader>
        <DrawerBody class="space-y-4">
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
            <h3 class="text-sm font-semibold text-foreground">SKU 与库存快照</h3>
            <div v-if="detailSkus.length > 0" class="space-y-2">
              <div
                v-for="sku in detailSkus"
                :key="sku.id"
                class="flex items-center justify-between rounded-lg border border-border p-3 text-xs"
              >
                <div>
                  <p class="font-medium text-foreground">{{ sku.skuName }}（{{ sku.skuCode }}）</p>
                  <p class="text-muted-foreground">
                    可用 {{ sku.availableQty }} · 预占 {{ sku.reservedQty }} · 已售 {{ sku.soldQty }}
                  </p>
                </div>
                <MoneyText :cents="sku.salePriceCents" />
              </div>
            </div>
            <p v-else class="rounded-lg border border-border bg-muted/30 p-3 text-xs text-muted-foreground">
              {{ detailStoreHint || '新建或提审商品时已缓存的 SKU 会展示于此；商品审批上架后亦可实时拉取在售 SKU 库存。' }}
            </p>
          </div>
        </DrawerBody>
      </DrawerContent>
    </Drawer>
  </div>
</template>
