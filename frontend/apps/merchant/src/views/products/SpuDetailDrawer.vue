<script setup lang="ts">
import { reactive, ref, shallowRef, watch } from 'vue'
import { Boxes, Plus } from '@lucide/vue'
import { ApiError, createIdempotencyKey } from '@ledgermall/api'
import {
  Badge,
  Button,
  Drawer,
  DrawerBody,
  DrawerContent,
  DrawerDescription,
  DrawerHeader,
  DrawerTitle,
  GuaranteeSelectorPanel,
  IdempotentButton,
  Input,
  MoneyInput,
  MoneyText,
  ReviewManagementCenter,
  Skeleton,
  StatusBadge,
  toast,
} from '@ledgermall/ui'
import type {
  AdminSkuView,
  GuaranteeServiceView,
  InventoryLogView,
  InventoryView,
  ProductReviewView,
  ShopCategoryTreeNode,
  SpuDetailView,
  SpuView,
} from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'

const props = defineProps<{
  open: boolean
  initialSpu: SpuView | null
  externalDetail: SpuDetailView | null
  guaranteeOptions: readonly GuaranteeServiceView[]
  shopCategoryTree: readonly ShopCategoryTreeNode[]
}>()

const emit = defineEmits<{
  'update:open': [value: boolean]
  'request-edit': [spu: SpuView]
  'refresh-support': []
  'update:shopCategoryTree': [tree: ShopCategoryTreeNode[]]
  changed: []
}>()

const api = getMerchantApi()

const detailLoading = ref(false)
const detailSpu = shallowRef<SpuView | null>(null)
const detailSkus = shallowRef<AdminSkuView[]>([])
const detailStoreHint = ref('')

const selectedGuaranteeIds = ref<string[]>([])
const selectedShopCategoryIds = ref<string[]>([])
const spuReviews = shallowRef<ProductReviewView[]>([])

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

watch(
  () => props.externalDetail,
  (detail) => {
    if (detail && detailSpu.value?.id === detail.spu.id) {
      detailSpu.value = detail.spu
      detailSkus.value = detail.skus
    }
  },
)

watch(
  () => [props.open, props.initialSpu] as const,
  async ([isOpen, spu]) => {
    if (!isOpen || !spu) return
    detailSpu.value = spu
    detailSkus.value = []
    addSkuOpen.value = false
    activeInventorySku.value = null
    inventoryView.value = null
    inventoryLogs.value = []
    selectedShopCategoryIds.value = []
    spuReviews.value = []
    emit('refresh-support')
    await refreshDetail(spu.id)
  },
)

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

async function loadSpuReviews(spuId: string) {
  try {
    const res = await api.listReviews({ spuId, page: 1, pageSize: 20 })
    spuReviews.value = res.items
  } catch {
    spuReviews.value = []
  }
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
    emit('changed')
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

async function handleBindGuarantees() {
  if (!detailSpu.value) return
  try {
    const updated = await api.bindSpuGuarantees(detailSpu.value.id, selectedGuaranteeIds.value)
    detailSpu.value = updated.spu
    detailSkus.value = updated.skus
    toast.success('保障服务标签已保存')
    emit('changed')
  } catch (error) {
    toast.error(error instanceof ApiError ? error.message : '绑定保障标签失败')
  }
}

async function handleBindShopCategories() {
  if (!detailSpu.value) return
  try {
    const tree = await api.bindSpuShopCategories(detailSpu.value.id, selectedShopCategoryIds.value)
    emit('update:shopCategoryTree', tree)
    toast.success('店铺自定义分类绑定已保存')
  } catch (error) {
    toast.error(error instanceof ApiError ? error.message : '绑定店铺分类失败')
  }
}

async function handleReplyReview(reviewNo: string, replyText: string) {
  const reply = replyText.trim()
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
</script>

<template>
  <Drawer :open="open" @update:open="emit('update:open', $event)">
    <DrawerContent>
      <DrawerHeader>
        <DrawerTitle>{{ detailSpu?.title || '商品详情' }}</DrawerTitle>
        <DrawerDescription>SPU：{{ detailSpu?.spuCode }} · ID #{{ detailSpu?.id }}</DrawerDescription>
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
            @click="() => { if (detailSpu) emit('request-edit', detailSpu) }"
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

        <div v-if="activeInventorySku" data-testid="sku-inventory-panel" class="space-y-3 rounded-xl border border-border p-3 text-xs">
          <div class="flex items-center justify-between">
            <span class="font-semibold text-foreground">
              库存管理：{{ activeInventorySku.skuName }} ({{ activeInventorySku.skuCode }})
            </span>
            <Badge v-if="inventoryView" variant="outline">
              可用 {{ inventoryView.availableQty }} · 预占 {{ inventoryView.reservedQty }}
            </Badge>
          </div>
          <div class="grid gap-2 sm:grid-cols-3">
            <Input v-model="adjustDelta" data-testid="inventory-delta-input" type="number" placeholder="增减数量 (+/-)" />
            <Input v-model="adjustRemark" data-testid="inventory-remark-input" placeholder="调整备注（可选）" />
            <IdempotentButton size="sm" data-testid="inventory-adjust-submit" :action="handleAdjustInventory">
              幂等调库存
            </IdempotentButton>
          </div>
          <p v-if="adjustError" class="text-danger">{{ adjustError }}</p>
          <div v-if="inventoryLoading"><Skeleton class="h-12 w-full" /></div>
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

        <GuaranteeSelectorPanel
          v-if="guaranteeOptions.length > 0"
          v-model="selectedGuaranteeIds"
          title="商品保障服务标签"
          :options="guaranteeOptions"
          submit-test-id="merchant-bind-guarantees-btn"
          variant="merchant"
          @save="handleBindGuarantees"
        />

        <div v-if="shopCategoryTree.length > 0" class="space-y-3 rounded-xl border border-border p-3 text-xs">
          <div class="flex items-center justify-between">
            <span class="font-semibold text-foreground">店铺两级自定义分类</span>
            <Button type="button" size="sm" data-testid="merchant-bind-shop-cats-btn" @click="handleBindShopCategories">
              保存店铺分类
            </Button>
          </div>
          <div class="space-y-2">
            <div v-for="root in shopCategoryTree" :key="root.id" class="space-y-1">
              <label class="flex cursor-pointer items-center gap-1.5 font-medium">
                <input v-model="selectedShopCategoryIds" type="checkbox" :value="root.id" class="size-3.5 rounded border-border" />
                <span>{{ root.name }}</span>
              </label>
              <div v-if="root.children.length > 0" class="ml-5 flex flex-wrap gap-3">
                <label
                  v-for="child in root.children"
                  :key="child.id"
                  class="flex cursor-pointer items-center gap-1.5 text-muted-foreground"
                >
                  <input v-model="selectedShopCategoryIds" type="checkbox" :value="child.id" class="size-3.5 rounded border-border" />
                  <span>{{ child.name }}</span>
                </label>
              </div>
            </div>
          </div>
        </div>

        <ReviewManagementCenter
          v-if="detailSpu"
          title="买家评价与商家回复"
          variant="merchant"
          :list-reviews="api.listReviews"
          :reply-review="api.replyReview"
          :can-reply="true"
          :can-moderate="false"
          :show-filters="false"
          :fixed-spu-id="detailSpu.id"
          :page-size="20"
        />
      </DrawerBody>
    </DrawerContent>
  </Drawer>
</template>
