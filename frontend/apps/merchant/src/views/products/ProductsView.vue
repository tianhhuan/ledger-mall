<script setup lang="ts">
import { computed, onMounted, reactive, ref, shallowRef } from 'vue'
import { Edit, Eye, Package, Plus, RefreshCw, Send } from '@lucide/vue'
import { ApiError } from '@ledgermall/api'
import {
  Button,
  Card,
  CardContent,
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
  CategoryTreeNode,
  GuaranteeServiceView,
  SaleStatus,
  ShippingTemplateDetailView,
  ShopCategoryTreeNode,
  SpuDetailView,
  SpuView,
} from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'
import SpuCreateDialog, { type FlatCategoryOption } from './SpuCreateDialog.vue'
import SpuEditDialog from './SpuEditDialog.vue'
import ShopCategoriesDialog from './ShopCategoriesDialog.vue'
import SpuDetailDrawer from './SpuDetailDrawer.vue'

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

const shopCatDialogOpen = ref(false)
const createOpen = ref(false)
const editOpen = ref(false)
const editingSpu = shallowRef<SpuView | null>(null)
const detailOpen = ref(false)
const detailSpu = shallowRef<SpuView | null>(null)
const externalDetail = shallowRef<SpuDetailView | null>(null)

const filters = reactive({
  auditStatus: '' as '' | AuditStatus,
  saleStatus: '' as '' | SaleStatus,
  categoryId: '',
  keyword: '',
})

const categoryNameMap = computed(
  () => new Map(categoryOptions.value.map((item) => [item.id, item.name])),
)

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

function openEditModal(spu: SpuView) {
  editingSpu.value = spu
  editOpen.value = true
}

function openDetail(spu: SpuView) {
  detailSpu.value = spu
  detailOpen.value = true
}

async function handleSpuCreated() {
  page.value = 1
  await fetchSpus()
}

async function handleSpuUpdated(updated: SpuDetailView) {
  await fetchSpus()
  if (detailOpen.value && detailSpu.value?.id === updated.spu.id) {
    externalDetail.value = updated
  }
}

async function handlePublishSpu(spu: SpuView) {
  try {
    const updated = await api.publishSpu(spu.id)
    toast.success(`商品 ${updated.spu.title} 已提交平台审核（${updated.spu.auditStatus}）`)
    await fetchSpus()
    if (detailOpen.value && detailSpu.value?.id === updated.spu.id) {
      externalDetail.value = updated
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
      target === 'ON_SALE' ? `商品 ${updated.spu.title} 已上架销售` : `商品 ${updated.spu.title} 已下架`,
    )
    await fetchSpus()
    if (detailOpen.value && detailSpu.value?.id === updated.spu.id) {
      externalDetail.value = updated
    }
  } catch (error) {
    toast.error(error instanceof ApiError ? error.message : '切换上下架状态失败')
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
        <Button type="button" data-testid="open-create-spu-btn" @click="createOpen = true">
          <Plus />
          新建商品
        </Button>
      </div>
    </div>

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
              <TableCell class="text-xs">{{ categoryNameMap.get(spu.categoryId) || `#${spu.categoryId}` }}</TableCell>
              <TableCell class="text-xs">
                <MoneyText :cents="spu.minPriceCents" />
                <template v-if="spu.maxPriceCents !== spu.minPriceCents">
                  ~ <MoneyText :cents="spu.maxPriceCents" />
                </template>
              </TableCell>
              <TableCell><StatusBadge :status="spu.auditStatus" :data-testid="`spu-audit-${spu.spuCode}`" /></TableCell>
              <TableCell><StatusBadge :status="spu.saleStatus" :data-testid="`spu-sale-${spu.spuCode}`" /></TableCell>
              <TableCell class="text-xs"><UtcDateTime :value="spu.updatedAt" /></TableCell>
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

    <Pagination v-if="total > pageSize" v-model:page="page" :total="total" :page-size="pageSize" @update:page="fetchSpus" />

    <SpuCreateDialog
      v-model:open="createOpen"
      :category-options="categoryOptions"
      :shipping-templates="shippingTemplates"
      @created="handleSpuCreated"
      @request-shipping-templates="fetchShippingTemplates"
    />

    <SpuEditDialog
      v-model:open="editOpen"
      :editing-spu="editingSpu"
      :category-options="categoryOptions"
      :shipping-templates="shippingTemplates"
      @updated="handleSpuUpdated"
      @request-shipping-templates="fetchShippingTemplates"
    />

    <SpuDetailDrawer
      v-model:open="detailOpen"
      :initial-spu="detailSpu"
      :external-detail="externalDetail"
      :guarantee-options="guaranteeOptions"
      :shop-category-tree="shopCategoryTree"
      @request-edit="openEditModal"
      @refresh-support="fetchGuaranteesAndShopCategories"
      @update:shop-category-tree="shopCategoryTree = $event"
      @changed="fetchSpus"
    />

    <ShopCategoriesDialog
      v-model:open="shopCatDialogOpen"
      :shop-category-tree="shopCategoryTree"
      @update:shop-category-tree="shopCategoryTree = $event"
    />
  </div>
</template>
