<script setup lang="ts">
import { reactive, ref, shallowRef, watch } from 'vue'
import { ApiError } from '@ledgermall/api'
import {
  Button,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  IdempotentButton,
  Input,
  MediaPicker,
  Select,
  SkuDraftListEditor,
  SpecMatrixBuilder,
  toast,
  type SkuDraftItem,
} from '@ledgermall/ui'
import type { CategoryView, ItemType, ShippingTemplateDetailView, SpecTemplateView } from '@/api/adminClient'
import { getAdminApi } from '@/stores/auth'

const props = defineProps<{
  open: boolean
  categories: readonly CategoryView[]
  shippingTemplates: readonly ShippingTemplateDetailView[]
}>()

const emit = defineEmits<{
  'update:open': [value: boolean]
  created: []
}>()

const api = getAdminApi()
const createError = ref('')
const specTemplates = shallowRef<SpecTemplateView[]>([])
let templateLoaded = false
const form = reactive({
  merchantId: '',
  spuCode: '',
  categoryId: '',
  title: '',
  subtitle: '',
  mainImageUrl: '',
  itemType: 'PHYSICAL' as ItemType,
  shippingTemplateId: '',
  skus: [] as SkuDraftItem[],
})

function emptySkuDraft(): SkuDraftItem {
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

watch(
  () => props.open,
  (isOpen) => {
    if (!isOpen) return
    createError.value = ''
    form.merchantId = ''
    form.spuCode = ''
    form.categoryId = props.categories[0]?.id ?? ''
    form.title = ''
    form.subtitle = ''
    form.mainImageUrl = ''
    form.itemType = 'PHYSICAL'
    form.shippingTemplateId = ''
    form.skus = [emptySkuDraft()]
    if (!templateLoaded) {
      templateLoaded = true
      api.listSpecTemplates().then((items) => { specTemplates.value = items }).catch(() => { templateLoaded = false })
    }
  },
)

watch(
  () => props.categories,
  (cats) => {
    if (props.open && !form.categoryId && cats[0]) {
      form.categoryId = cats[0].id
    }
  },
)

async function saveSpecTemplate(body: { name: string; dimensions: Array<{ name: string; values: string[] }> }) {
  const created = await api.createSpecTemplate(body)
  specTemplates.value = [created, ...specTemplates.value]
  return created
}

async function previewSpecMatrix(body: Parameters<typeof api.previewSpecMatrix>[0]) {
  const res = await api.previewSpecMatrix(body)
  return {
    combinationCount: res.combinationCount,
    items: res.items.map((item) => ({
      specKey: item.specKey,
      spec: Object.fromEntries(Object.entries(item.spec).map(([k, v]) => [k, String(v)])),
    })),
  }
}

function applySpecMatrix(items: Array<{ spec: Record<string, string>; specKey: string }>) {
  const base = emptySkuDraft()
  form.skus = items.map((item, idx) => {
    const label = Object.values(item.spec).join(' / ')
    return {
      ...base,
      skuCode: `${form.spuCode.trim() || 'SKU'}-${idx + 1}`,
      skuName: label || `规格 ${idx + 1}`,
      specLabel: label,
      spec: item.spec,
      initialStock: '0',
    }
  })
  toast.info(`已套用 ${items.length} 个 SKU 规格草稿，可继续编辑价格与库存`)
}

function addDraftSku() {
  form.skus.push(emptySkuDraft())
}

function removeDraftSku(idx: number) {
  if (form.skus.length <= 1) return
  form.skus.splice(idx, 1)
}

async function handleCreateSpu() {
  createError.value = ''
  const spuCode = form.spuCode.trim()
  const title = form.title.trim()
  if (!spuCode || !title || !form.categoryId) {
    createError.value = '请填写 SPU 编码、商品标题并选择商品类目'
    return
  }
  const builtSkus = []
  for (const row of form.skus) {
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
      spec: row.spec ?? { option: row.specLabel.trim() || '默认' },
      salePriceCents: row.salePriceCents,
      marketPriceCents: row.marketPriceCents ?? 0,
      costPriceCents: row.costPriceCents ?? 0,
      weightGrams: Number.isFinite(weightGrams) && weightGrams >= 0 ? weightGrams : 0,
      warehouseCode: (row.warehouseCode ?? '').trim() || 'WH-MAIN',
      initialStock,
    })
  }

  try {
    await api.createSpu({
      merchantId: form.merchantId.trim() || null,
      spuCode,
      categoryId: form.categoryId,
      title,
      subtitle: form.subtitle.trim() || null,
      mainImageUrl: form.mainImageUrl || null,
      itemType: form.itemType,
      shippingTemplateId: form.shippingTemplateId || null,
      skus: builtSkus,
    })
    toast.success(`商品「${title}」创建成功`)
    emit('update:open', false)
    emit('created')
  } catch (error) {
    if (error instanceof ApiError) {
      createError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    createError.value = error instanceof Error ? error.message : '创建商品失败'
  }
}
</script>

<template>
  <Dialog :open="open" @update:open="emit('update:open', $event)">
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
            <Input v-model="form.spuCode" placeholder="SPU-2026-001" data-testid="spu-code-input" />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">商品类目 <span class="text-danger">*</span></label>
            <Select v-model="form.categoryId" data-testid="spu-category-select">
              <option value="" disabled>请选择类目</option>
              <option v-for="cat in categories" :key="cat.id" :value="cat.id">
                {{ cat.name }} ({{ cat.categoryCode }})
              </option>
            </Select>
          </div>
          <div class="space-y-1.5 sm:col-span-2">
            <label class="text-xs font-medium text-foreground">商品标题 <span class="text-danger">*</span></label>
            <Input v-model="form.title" placeholder="例如 降噪蓝牙耳机 Pro" data-testid="spu-title-input" />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">副标题</label>
            <Input v-model="form.subtitle" placeholder="可选卖点描述" />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">商品类型</label>
            <Select
              v-model="form.itemType"
              :options="[
                { label: '实物商品 (PHYSICAL)', value: 'PHYSICAL' },
                { label: '虚拟商品 (VIRTUAL)', value: 'VIRTUAL' },
              ]"
            />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">运费模板 (可选)</label>
            <Select v-model="form.shippingTemplateId">
              <option value="">默认免运费 / 不指定</option>
              <option v-for="tpl in shippingTemplates" :key="tpl.template.id" :value="tpl.template.id">
                {{ tpl.template.name }} ({{ tpl.template.templateCode }})
              </option>
            </Select>
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">归属商户 ID (留空为自营)</label>
            <Input v-model="form.merchantId" placeholder="自营留空，多商户填商户ID" />
          </div>
        </div>

        <MediaPicker v-model="form.mainImageUrl" :api="api" aria-label="商品主图" />
        <SpecMatrixBuilder
          :templates="specTemplates"
          :save-handler="saveSpecTemplate"
          :preview-handler="previewSpecMatrix"
          @apply="applySpecMatrix"
        />

        <SkuDraftListEditor
          :skus="form.skus"
          show-warehouse
          @add="addDraftSku"
          @remove="removeDraftSku"
        />

        <p
          v-if="createError"
          role="alert"
          class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
        >
          {{ createError }}
        </p>
      </div>

      <DialogFooter>
        <Button type="button" variant="outline" @click="emit('update:open', false)">取消</Button>
        <IdempotentButton data-testid="spu-create-submit" :action="handleCreateSpu">
          创建 SPU
        </IdempotentButton>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
