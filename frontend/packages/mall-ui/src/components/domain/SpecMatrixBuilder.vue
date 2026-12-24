<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Button, Card, Input, Select, toast } from '@ledgermall/ui'

export interface SpecDimensionDraft {
  name: string
  valuesText: string
}
export interface SpecMatrixItemDraft {
  spec: Record<string, string>
  specKey: string
}
export interface SpecTemplateOption {
  id: string
  name: string
  dimensions?: Array<{ name: string; values: string[] }>
}

const props = defineProps<{
  templates: readonly SpecTemplateOption[]
  saveHandler: (body: { name: string; dimensions: Array<{ name: string; values: string[] }> }) => Promise<unknown>
  previewHandler: (body: { templateId?: string; dimensions?: Array<{ name: string; values: string[] }> }) => Promise<{ items: SpecMatrixItemDraft[]; combinationCount: number }>
}>()

const emit = defineEmits<{
  apply: [items: SpecMatrixItemDraft[]]
}>()

const templateId = ref('')
const templateName = ref('')
const dimensions = ref<SpecDimensionDraft[]>([{ name: '颜色', valuesText: '黑,白' }])
const preview = ref<{ items: SpecMatrixItemDraft[]; combinationCount: number } | null>(null)
const error = ref('')
const busy = ref(false)

watch(
  () => props.templates,
  (tpls) => {
    if (!templateId.value && tpls[0]) templateId.value = tpls[0].id
  },
  { immediate: true },
)

function normalizedDimensions() {
  return dimensions.value
    .map((d) => ({
      name: d.name.trim(),
      values: d.valuesText.split(/[,，\n]+/).map((v) => v.trim()).filter(Boolean),
    }))
    .filter((d) => d.name || d.values.length > 0)
}
const canSave = computed(() => templateName.value.trim().length > 0 && normalizedDimensions().length > 0)

function addDimension() {
  dimensions.value.push({ name: '', valuesText: '' })
}
function removeDimension(index: number) {
  if (dimensions.value.length > 1) dimensions.value.splice(index, 1)
}

async function previewMatrix(useTemplate = false) {
  error.value = ''
  busy.value = true
  try {
    if (useTemplate) {
      if (!templateId.value) {
        error.value = '请选择规格模板'
        return
      }
      preview.value = await props.previewHandler({ templateId: templateId.value })
    } else {
      const dims = normalizedDimensions()
      if (dims.length === 0 || dims.some((d) => !d.name || d.values.length === 0)) {
        error.value = '请完整填写规格维度名称与候选值（逗号分隔）'
        return
      }
      preview.value = await props.previewHandler({ dimensions: dims })
    }
  } catch (e) {
    preview.value = null
    error.value = e instanceof Error ? e.message : '预览 SKU 矩阵失败'
  } finally {
    busy.value = false
  }
}

async function useTemplateDimensions() {
  const selected = props.templates.find((t) => t.id === templateId.value)
  if (!selected?.dimensions?.length) {
    error.value = '所选模板没有规格维度'
    return
  }
  error.value = ''
  dimensions.value = selected.dimensions.map((d) => ({ name: d.name, valuesText: d.values.join(',') }))
  preview.value = null
}

async function saveTemplate() {
  error.value = ''
  if (!canSave.value) {
    error.value = '请填写模板名称及至少一个完整规格维度'
    return
  }
  busy.value = true
  try {
    await props.saveHandler({ name: templateName.value.trim(), dimensions: normalizedDimensions() })
    toast.success('规格模板已保存（存量 SKU 不受影响）')
    templateName.value = ''
  } catch (e) {
    error.value = e instanceof Error ? e.message : '保存规格模板失败'
  } finally {
    busy.value = false
  }
}

function applyMatrix() {
  if (!preview.value?.items.length) {
    error.value = '请先预览 SKU 矩阵'
    return
  }
  emit('apply', preview.value.items)
}
</script>

<template>
  <Card class="border border-border bg-muted/20" data-testid="spec-matrix-builder">
    <div class="space-y-3 p-3">
      <div class="flex flex-wrap items-end gap-2">
        <div class="min-w-48 flex-1 space-y-1">
          <label class="text-[11px] font-medium text-muted-foreground">已保存规格模板</label>
          <Select v-model="templateId" data-testid="spec-template-select" :options="templates.map((t) => ({ label: t.name, value: t.id }))" />
        </div>
        <Button type="button" size="sm" variant="outline" data-testid="spec-template-load-dims" @click="useTemplateDimensions">载入模板维度</Button>
        <Button type="button" size="sm" data-testid="spec-template-preview-btn" :disabled="busy" @click="previewMatrix(true)">预览模板矩阵</Button>
      </div>
      <div class="space-y-2">
        <div v-for="(d, idx) in dimensions" :key="idx" class="flex items-center gap-2">
          <Input v-model="d.name" placeholder="维度名称（如 颜色）" :data-testid="`spec-dim-name-${idx}`" />
          <Input v-model="d.valuesText" placeholder="候选值，逗号分隔（黑,白）" :data-testid="`spec-dim-values-${idx}`" />
          <Button v-if="dimensions.length > 1" type="button" size="sm" variant="ghost" @click="removeDimension(idx)">移除</Button>
        </div>
        <div class="flex flex-wrap items-center gap-2">
          <Button type="button" size="sm" variant="outline" @click="addDimension">添加维度</Button>
          <Button type="button" size="sm" variant="outline" data-testid="spec-matrix-preview-btn" :disabled="busy" @click="previewMatrix(false)">预览 SKU 矩阵</Button>
          <Input v-model="templateName" class="max-w-48" placeholder="模板名称" data-testid="spec-template-name" />
          <Button type="button" size="sm" data-testid="spec-template-save-btn" :disabled="busy || !canSave" @click="saveTemplate">保存为模板</Button>
        </div>
      </div>
      <p v-if="error" class="text-xs text-danger" role="alert" data-testid="spec-matrix-error">{{ error }}</p>
      <div v-if="preview" class="rounded-lg border border-border bg-card p-3 text-xs" data-testid="spec-matrix-preview">
        <div class="flex items-center justify-between gap-2">
          <span>共预览 {{ preview.combinationCount }} 个 SKU 规格组合</span>
          <Button type="button" size="sm" data-testid="spec-matrix-apply-btn" @click="applyMatrix">应用到 SKU 草稿</Button>
        </div>
        <div class="mt-2 flex flex-wrap gap-1.5">
          <code v-for="item in preview.items" :key="item.specKey" class="rounded bg-muted px-1.5 py-0.5">{{ item.specKey }}</code>
        </div>
      </div>
    </div>
  </Card>
</template>
