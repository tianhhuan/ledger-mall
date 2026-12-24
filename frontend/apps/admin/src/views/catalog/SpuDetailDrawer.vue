<script setup lang="ts">
import { computed, reactive, ref, shallowRef, watch } from 'vue'
import { Plus, RefreshCw, ShieldAlert } from '@lucide/vue'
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
  Pagination,
  ReviewManagementCenter,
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
  type ProductReviewPanelItem,
} from '@ledgermall/ui'
import type {
  AdminSkuView,
  GuaranteeServiceView,
  InventoryLogView,
  InventoryView,
  ProductReviewView,
  SpuDetailView,
  SpuView,
} from '@/api/adminClient'
import { getAdminApi, useAuthStore } from '@/stores/auth'

const props = defineProps<{
  open: boolean
  spuId: string | null
  externalDetail: SpuDetailView | null
}>()

const emit = defineEmits<{
  'update:open': [value: boolean]
  'request-audit': [spu: SpuView]
  changed: []
}>()

const api = getAdminApi()
const auth = useAuthStore()

const canWrite = computed(() => auth.hasPermission('mall:product:write'))
const canAudit = computed(() => auth.hasPermission('mall:product:audit'))
const canReadInventory = computed(() => auth.hasPermission('mall:inventory:read'))
const canWriteInventory = computed(() => auth.hasPermission('mall:inventory:write'))
const canReadGuarantees = computed(() => auth.hasPermission('mall:guarantee:read'))
const canReadReviews = computed(() => auth.hasPermission('mall:review:read'))
const canWriteReviews = computed(() => auth.hasPermission('mall:review:write'))

const detailLoading = ref(false)
const spuDetail = shallowRef<SpuDetailView | null>(null)
const guaranteeOptions = shallowRef<GuaranteeServiceView[]>([])
const selectedGuaranteeIds = ref<string[]>([])
const spuReviews = shallowRef<ProductReviewView[]>([])

const addSkuOpen = ref(false)
const addSkuError = ref('')
const newSku = reactive({
  skuCode: '',
  skuName: '',
  specLabel: '默认',
  salePriceCents: 1990 as number | null,
  marketPriceCents: 1990 as number | null,
  costPriceCents: 0 as number | null,
  weightGrams: '500',
  warehouseCode: 'WH-MAIN',
  initialStock: '10',
})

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

watch(
  () => props.externalDetail,
  (detail) => {
    if (detail && spuDetail.value?.spu.id === detail.spu.id) {
      spuDetail.value = detail
    }
  },
)

watch(
  () => [props.open, props.spuId] as const,
  async ([isOpen, spuId]) => {
    if (!isOpen || !spuId) return
    selectedSku.value = null
    inventoryView.value = null
    inventoryLogs.value = []
    spuReviews.value = []
    addSkuOpen.value = false
    await Promise.all([loadGuaranteeOptions(), loadSpuDetail(spuId)])
  },
)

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
    await loadInventoryState()
    emit('changed')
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
    Object.assign(newSku, {
      skuCode: '',
      skuName: '',
      specLabel: '标准版',
      salePriceCents: 9900,
      marketPriceCents: 9900,
      costPriceCents: 0,
      weightGrams: '500',
      warehouseCode: 'WH-MAIN',
      initialStock: '50',
    })
    await loadSpuDetail(spuDetail.value.spu.id)
    emit('changed')
  } catch (error) {
    addSkuError.value = error instanceof Error ? error.message : '新增 SKU 失败'
  }
}

async function handleBindGuarantees() {
  if (!spuDetail.value) return
  try {
    const updated = await api.bindSpuGuarantees(spuDetail.value.spu.id, selectedGuaranteeIds.value)
    spuDetail.value = updated
    toast.success('商品保障服务标签已更新')
    emit('changed')
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '绑定保障服务失败')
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
    if (spuDetail.value) {
      await loadSpuReviews(spuDetail.value.spu.id)
    }
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '回复评价失败')
  }
}

async function handleToggleReviewStatus(review: ProductReviewPanelItem) {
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
</script>

<template>
  <Drawer :open="open" @update:open="emit('update:open', $event)">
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
              <Button v-if="canWrite" type="button" variant="outline" size="sm" @click="addSkuOpen = !addSkuOpen">
                <Plus class="size-3.5" />
                新增 SKU
              </Button>
              <Button
                v-if="canAudit && spuDetail.spu.auditStatus === 'PENDING'"
                type="button"
                size="sm"
                @click="emit('request-audit', spuDetail.spu)"
              >
                <ShieldAlert class="size-3.5" />
                去审核
              </Button>
            </div>
          </div>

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
                  <TableCell class="text-right"><MoneyText :cents="sku.salePriceCents" /></TableCell>
                  <TableCell class="text-right font-medium tabular-nums">{{ sku.availableQty }}</TableCell>
                  <TableCell class="text-right tabular-nums text-muted-foreground">{{ sku.reservedQty }}</TableCell>
                  <TableCell class="text-right tabular-nums text-muted-foreground">{{ sku.soldQty }}</TableCell>
                  <TableCell class="font-mono text-xs text-muted-foreground">{{ sku.warehouseCode }}</TableCell>
                </TableRow>
              </TableBody>
            </Table>
          </div>

          <div v-if="selectedSku && canReadInventory" class="space-y-4 border-t border-border pt-4">
            <div class="flex flex-wrap items-center justify-between gap-2">
              <div>
                <h3 class="text-sm font-semibold text-foreground">SKU 库存台账：{{ selectedSku.skuCode }}</h3>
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

            <div v-if="canWriteInventory" class="space-y-3 rounded-xl border border-border bg-background/60 p-4">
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
                <IdempotentButton size="sm" data-testid="inventory-adjust-submit" :action="handleAdjustInventory">
                  提交库存调整
                </IdempotentButton>
              </div>
            </div>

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
                    <TableCell colspan="6" class="py-6 text-center text-xs text-muted-foreground">暂无库存变动流水</TableCell>
                  </TableRow>
                  <TableRow v-for="log in inventoryLogs" :key="log.id">
                    <TableCell><Badge variant="outline">{{ log.changeType }}</Badge></TableCell>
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
                    <TableCell><UtcDateTime :value="log.createdAt" /></TableCell>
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

          <GuaranteeSelectorPanel
            v-model="selectedGuaranteeIds"
            :options="guaranteeOptions"
            :selected="spuDetail.spu.guarantees ?? []"
            :can-edit="canWrite"
            submit-test-id="admin-bind-guarantees-btn"
            variant="admin"
            @save="handleBindGuarantees"
          />

          <ReviewManagementCenter
            v-if="canReadReviews"
            title="商品评价管理"
            variant="admin"
            :list-reviews="api.listReviews"
            :reply-review="api.replyReview"
            :update-review-status="api.updateReviewStatus"
            :can-reply="canWriteReviews"
            :can-moderate="canWriteReviews"
            :show-filters="false"
            :fixed-spu-id="spuDetail.spu.id"
            :page-size="20"
          />
        </template>
      </DrawerBody>
    </DrawerContent>
  </Drawer>
</template>
