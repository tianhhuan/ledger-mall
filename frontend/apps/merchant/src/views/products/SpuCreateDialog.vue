<script setup lang="ts">
import { computed, reactive, ref, shallowRef, watch } from 'vue'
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
import type { ItemType, ShippingTemplateDetailView, SpuDetailView, SpecTemplateView } from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'

export interface FlatCategoryOption {
  id: string
  name: string
  label: string
}

const props = defineProps<{
  open: boolean
  categoryOptions: readonly FlatCategoryOption[]
  shippingTemplates: readonly ShippingTemplateDetailView[]
}>()

const emit = defineEmits<{
  'update:open': [value: boolean]
  created: []
  'request-shipping-templates': []
}>()

const api = getMerchantApi()
const createError = ref('')
const specTemplates = shallowRef<SpecTemplateView[]>([])
let templateLoaded = false
const form = reactive({
  spuCode: '',
  categoryId: '',
  title: '',
  subtitle: '',
  mainImageUrl: '',
  itemType: 'PHYSICAL' as ItemType,
  shippingTemplateId: '',
  skus: [] as SkuDraftItem[],
})

const shippingTemplateOptions = computed(() => {
  const opts = [{ label: '留空则免运费/默认', value: '' }]
  for (const item of props.shippingTemplates) {
    opts.push({
      label: `${item.template.name} (${item.template.templateCode})`,
      value: item.template.id,
    })
  }
  return opts
})

function emptySkuRow(): SkuDraftItem {
  return {
    skuCode: '',
    skuName: '',
    specLabel: '默认',
    salePriceCents: 1990,
    marketPriceCents: 2490,
    initialStock: '50',
  }
}

watch(
  () => props.open,
  (isOpen) => {
    if (!isOpen) return
    createError.value = ''
    form.spuCode = ''
    form.categoryId = props.categoryOptions[0]?.id ?? ''
    form.title = ''
    form.subtitle = ''
    form.mainImageUrl = ''
    form.itemType = 'PHYSICAL'
    form.shippingTemplateId = ''
    form.skus = [emptySkuRow()]
    if (props.shippingTemplates.length === 0) {
      emit('request-shipping-templates')
    }
    if (!templateLoaded) {
      templateLoaded = true
      api.listSpecTemplates().then((items) => { specTemplates.value = items }).catch(() => { templateLoaded = false })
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
  const base = emptySkuRow()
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
  toast.info(`已套用 ${items.length} 个 SKU 规格草稿`)
}

function addSkuRow() {
  form.skus.push(emptySkuRow())
}

function removeSkuRow(idx: number) {
  if (form.skus.length > 1) {
    form.skus.splice(idx, 1)
  }
}

async function handleCreateSpu() {
  createError.value = ''
  if (!form.spuCode.trim() || !form.title.trim() || !form.categoryId.trim()) {
    createError.value = '请填写 SPU 编码、商品标题与类目'
    return
  }

  const parsedSkus = []
  for (const row of form.skus) {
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
      spec: row.spec ?? (row.specLabel.trim() ? { label: row.specLabel.trim() } : { label: row.skuName.trim() }),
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
      spuCode: form.spuCode.trim(),
      categoryId: form.categoryId.trim(),
      title: form.title.trim(),
      subtitle: form.subtitle.trim() || null,
      mainImageUrl: form.mainImageUrl || null,
      itemType: form.itemType,
      shippingTemplateId: form.shippingTemplateId.trim() || null,
      skus: parsedSkus,
    })
    toast.success(`商品 ${detail.spu.title} 创建成功，请点击「提交审核」发起平台审核`)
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
    <DialogContent class="max-w-2xl max-h-[85vh] overflow-y-auto">
      <DialogHeader>
        <DialogTitle>新建商品 (SPU &amp; SKU)</DialogTitle>
        <DialogDescription>创建商品草稿并初始化 SKU 库存，随后可提交审核。</DialogDescription>
      </DialogHeader>
      <div class="space-y-4">
        <div class="grid gap-3 sm:grid-cols-2">
          <div class="space-y-1.5">
            <label for="spu-code" class="text-xs font-medium text-foreground">SPU 编码 *</label>
            <Input id="spu-code" v-model="form.spuCode" data-testid="create-spu-code" />
          </div>
          <div class="space-y-1.5">
            <label for="spu-category" class="text-xs font-medium text-foreground">所属类目 *</label>
            <Select
              v-if="categoryOptions.length > 0"
              id="spu-category"
              v-model="form.categoryId"
              data-testid="create-spu-category"
              :options="categoryOptions.map((c) => ({ label: c.label, value: c.id }))"
            />
            <Input
              v-else
              id="spu-category"
              v-model="form.categoryId"
              data-testid="create-spu-category"
              placeholder="输入类目 ID"
            />
          </div>
          <div class="space-y-1.5 sm:col-span-2">
            <label for="spu-title" class="text-xs font-medium text-foreground">商品标题 *</label>
            <Input
              id="spu-title"
              v-model="form.title"
              data-testid="create-spu-title"
              placeholder="如 阿尔法严选智能台灯"
            />
          </div>
          <div class="space-y-1.5">
            <label for="spu-item-type" class="text-xs font-medium text-foreground">商品类型</label>
            <Select
              id="spu-item-type"
              v-model="form.itemType"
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
              v-model="form.shippingTemplateId"
              :options="shippingTemplateOptions"
            />
            <Input
              v-else
              id="spu-ship-tpl"
              v-model="form.shippingTemplateId"
              placeholder="留空则免运费/默认"
            />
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
          title="SKU 规格与初始库存"
          show-market-price
          :min-sale-price-cents="1"
          indexed-test-ids
          @add="addSkuRow"
          @remove="removeSkuRow"
        />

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
        <Button type="button" variant="outline" @click="emit('update:open', false)">取消</Button>
        <IdempotentButton data-testid="create-spu-submit" :action="handleCreateSpu">
          保存并创建商品
        </IdempotentButton>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
