<script setup lang="ts">
import { Plus, Trash2 } from '@lucide/vue'
import { Button, Input, MoneyInput } from '@ledgermall/ui'

export interface SkuDraftItem {
  skuCode: string
  skuName: string
  specLabel: string
  spec?: Record<string, string>
  salePriceCents: number | null
  marketPriceCents: number | null
  costPriceCents?: number | null
  weightGrams?: string
  warehouseCode?: string
  initialStock: string
}

withDefaults(
  defineProps<{
    skus: SkuDraftItem[]
    title?: string
    showWarehouse?: boolean
    showMarketPrice?: boolean
    minSalePriceCents?: number
    indexedTestIds?: boolean
  }>(),
  {
    title: 'SKU 规格列表',
    showWarehouse: false,
    showMarketPrice: false,
    minSalePriceCents: 0,
    indexedTestIds: false,
  },
)

const emit = defineEmits<{
  add: []
  remove: [index: number]
}>()
</script>

<template>
  <div class="space-y-2.5 border-t border-border pt-4">
    <div class="flex items-center justify-between">
      <span class="text-xs font-semibold text-foreground">{{ title }}</span>
      <Button type="button" variant="outline" size="sm" @click="emit('add')">
        <Plus class="size-3.5" />
        添加 SKU
      </Button>
    </div>

    <div
      v-for="(sku, idx) in skus"
      :key="idx"
      class="space-y-3 rounded-xl border border-border bg-muted/20 p-3.5"
    >
      <div class="flex items-center justify-between">
        <span class="text-xs font-medium text-muted-foreground">SKU #{{ idx + 1 }}</span>
        <Button
          v-if="skus.length > 1"
          type="button"
          variant="ghost"
          size="sm"
          class="h-7 px-2 text-xs text-danger"
          @click="emit('remove', idx)"
        >
          <Trash2 class="size-3.5" />
          移除
        </Button>
      </div>
      <div class="grid gap-3 sm:grid-cols-3">
        <div class="space-y-1">
          <label class="text-[11px] font-medium text-muted-foreground">SKU 编码 *</label>
          <Input
            v-model="sku.skuCode"
            placeholder="SKU-001"
            :data-testid="indexedTestIds ? `sku-code-${idx}` : 'sku-code-input'"
          />
        </div>
        <div class="space-y-1">
          <label class="text-[11px] font-medium text-muted-foreground">SKU 名称 *</label>
          <Input
            v-model="sku.skuName"
            placeholder="曜石黑"
            :data-testid="indexedTestIds ? `sku-name-${idx}` : 'sku-name-input'"
          />
        </div>
        <div v-if="!showMarketPrice" class="space-y-1">
          <label class="text-[11px] font-medium text-muted-foreground">规格值</label>
          <Input v-model="sku.specLabel" placeholder="标准版" />
        </div>
        <div v-else class="space-y-1">
          <label class="text-[11px] font-medium text-muted-foreground">初始库存 *</label>
          <Input
            v-model="sku.initialStock"
            inputmode="numeric"
            :data-testid="indexedTestIds ? `sku-stock-${idx}` : 'sku-stock-input'"
          />
        </div>
        <div class="space-y-1">
          <label class="text-[11px] font-medium text-muted-foreground">销售价 (元) *</label>
          <MoneyInput
            v-model="sku.salePriceCents"
            :min-cents="minSalePriceCents"
            :data-testid="indexedTestIds ? `sku-price-${idx}` : 'sku-price-input'"
          />
        </div>
        <div v-if="showMarketPrice" class="space-y-1">
          <label class="text-[11px] font-medium text-muted-foreground">划线价</label>
          <MoneyInput v-model="sku.marketPriceCents" />
        </div>
        <div v-if="showMarketPrice" class="space-y-1">
          <label class="text-[11px] font-medium text-muted-foreground">规格标签</label>
          <Input v-model="sku.specLabel" />
        </div>
        <div v-if="!showMarketPrice" class="space-y-1">
          <label class="text-[11px] font-medium text-muted-foreground">初始库存</label>
          <Input
            v-model="sku.initialStock"
            type="number"
            min="0"
            :data-testid="indexedTestIds ? `sku-stock-${idx}` : 'sku-stock-input'"
          />
        </div>
        <div v-if="showWarehouse" class="space-y-1">
          <label class="text-[11px] font-medium text-muted-foreground">仓库编码</label>
          <Input v-model="sku.warehouseCode" placeholder="WH-MAIN" />
        </div>
      </div>
    </div>
  </div>
</template>
