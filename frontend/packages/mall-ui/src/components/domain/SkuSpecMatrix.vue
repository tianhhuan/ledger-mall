<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Check } from '@lucide/vue'
import { cn } from '../../lib/utils'
import {
  computeReachabilityMatrix,
  extractSpecDimensions,
  findExactReachableSku,
  isSkuInStock,
  normalizeSpecMap,
  pickInitialSelection,
  toggleSpecSelection,
  type SkuMatrixItem,
} from '../../lib/skuMatrix'

const props = defineProps<{
  skus: SkuMatrixItem[]
  modelValue?: string
}>()

const emit = defineEmits<{
  'update:modelValue': [skuId: string]
  'update:selection': [selection: Record<string, string>]
}>()

const dimensions = computed(() => extractSpecDimensions(props.skus))
const selectedSpecs = ref<Record<string, string>>({})

const reachabilityMatrix = computed(() =>
  computeReachabilityMatrix(props.skus, selectedSpecs.value, dimensions.value),
)

const matchedSku = computed(() =>
  findExactReachableSku(props.skus, selectedSpecs.value, dimensions.value),
)

watch(
  () => props.skus,
  (list) => {
    const dims = extractSpecDimensions(list)
    if (props.modelValue) {
      const preselected = list.find((s) => s.id === props.modelValue && isSkuInStock(s))
      if (preselected) {
        selectedSpecs.value = normalizeSpecMap(preselected.spec)
        return
      }
    }
    const init = pickInitialSelection(list, dims)
    selectedSpecs.value = init
    const matched = findExactReachableSku(list, init, dims)
    emit('update:modelValue', matched ? matched.id : '')
    emit('update:selection', init)
  },
  { immediate: true },
)

function handleOptionClick(key: string, value: string) {
  const next = toggleSpecSelection(props.skus, selectedSpecs.value, key, value)
  if (next === selectedSpecs.value) return
  selectedSpecs.value = next
  const matched = findExactReachableSku(props.skus, next, dimensions.value)
  emit('update:modelValue', matched ? matched.id : '')
  emit('update:selection', next)
}

function selectFlatSku(sku: SkuMatrixItem) {
  if (!isSkuInStock(sku)) return
  emit('update:modelValue', sku.id)
}
</script>

<template>
  <div class="space-y-4" data-testid="sku-spec-matrix">
    <template v-if="dimensions.length > 0">
      <div
        v-for="dim in dimensions"
        :key="dim.key"
        class="space-y-2"
        :data-testid="`spec-group-${dim.key}`"
      >
        <div class="flex items-center justify-between">
          <span class="text-xs font-semibold text-foreground">{{ dim.key }}</span>
          <span v-if="selectedSpecs[dim.key]" class="text-[11px] text-primary">
            已选：{{ selectedSpecs[dim.key] }}
          </span>
        </div>
        <div class="flex flex-wrap gap-2">
          <button
            v-for="val in dim.values"
            :key="val"
            type="button"
            :disabled="!reachabilityMatrix[dim.key]?.[val]"
            :aria-disabled="!reachabilityMatrix[dim.key]?.[val]"
            :aria-pressed="selectedSpecs[dim.key] === val"
            :data-testid="`spec-option-${dim.key}-${val}`"
            :class="cn(
              'inline-flex items-center gap-1.5 rounded-lg border px-3 py-1.5 text-xs font-medium transition-all',
              selectedSpecs[dim.key] === val
                ? 'border-primary bg-primary/10 text-primary shadow-sm ring-1 ring-primary/30'
                : reachabilityMatrix[dim.key]?.[val]
                  ? 'border-border bg-card text-foreground hover:border-primary/50 hover:bg-muted/50'
                  : 'cursor-not-allowed border-dashed border-border/60 bg-muted/40 text-muted-foreground/50 line-through opacity-55',
            )"
            @click="handleOptionClick(dim.key, val)"
          >
            <Check v-if="selectedSpecs[dim.key] === val" class="size-3" />
            <span>{{ val }}</span>
          </button>
        </div>
      </div>

      <p
        v-if="!matchedSku"
        class="text-xs text-muted-foreground"
        data-testid="spec-incomplete-hint"
      >
        请完整选择上方可用规格组合
      </p>
    </template>

    <template v-else>
      <div class="flex flex-wrap gap-2">
        <button
          v-for="sku in skus"
          :key="sku.id"
          type="button"
          :disabled="!isSkuInStock(sku)"
          :data-testid="`sku-option-${sku.id}`"
          :class="cn(
            'inline-flex items-center gap-1.5 rounded-lg border px-3 py-1.5 text-xs font-medium transition-all',
            modelValue === sku.id
              ? 'border-primary bg-primary/10 text-primary ring-1 ring-primary/30'
              : isSkuInStock(sku)
                ? 'border-border bg-card text-foreground hover:border-primary/50'
                : 'cursor-not-allowed border-dashed border-border/60 bg-muted/40 text-muted-foreground/50 line-through opacity-55',
          )"
          @click="selectFlatSku(sku)"
        >
          <span>{{ sku.skuName }}</span>
        </button>
      </div>
    </template>
  </div>
</template>
