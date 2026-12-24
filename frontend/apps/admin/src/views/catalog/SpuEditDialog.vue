<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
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
  toast,
} from '@ledgermall/ui'
import type { CategoryView, ItemType, ShippingTemplateDetailView, SpuView } from '@/api/adminClient'
import { getAdminApi } from '@/stores/auth'

const props = defineProps<{
  open: boolean
  target: SpuView | null
  categories: readonly CategoryView[]
  shippingTemplates: readonly ShippingTemplateDetailView[]
}>()

const emit = defineEmits<{
  'update:open': [value: boolean]
  updated: [spuId: string]
}>()

const api = getAdminApi()
const editError = ref('')
const form = reactive({
  categoryId: '',
  title: '',
  subtitle: '',
  mainImageUrl: '',
  itemType: 'PHYSICAL' as ItemType,
  shippingTemplateId: '',
})

watch(
  () => [props.open, props.target] as const,
  ([isOpen, target]) => {
    if (!isOpen || !target) return
    editError.value = ''
    form.categoryId = target.categoryId
    form.title = target.title
    form.subtitle = target.subtitle ?? ''
    form.mainImageUrl = target.mainImageUrl ?? ''
    form.itemType = target.itemType
    form.shippingTemplateId = target.shippingTemplateId ?? ''
  },
)

async function handleEditSpu() {
  if (!props.target) return
  editError.value = ''
  if (!form.title.trim() || !form.categoryId) {
    editError.value = '请填写商品标题并选择类目'
    return
  }
  try {
    await api.updateSpu(props.target.id, {
      categoryId: form.categoryId,
      title: form.title.trim(),
      subtitle: form.subtitle.trim() || null,
      mainImageUrl: form.mainImageUrl || null,
      itemType: form.itemType,
      shippingTemplateId: form.shippingTemplateId || null,
      version: props.target.version,
    })
    toast.success('商品信息已更新')
    const spuId = props.target.id
    emit('update:open', false)
    emit('updated', spuId)
  } catch (error) {
    editError.value = error instanceof Error ? error.message : '更新商品失败'
  }
}
</script>

<template>
  <Dialog :open="open" @update:open="emit('update:open', $event)">
    <DialogContent>
      <DialogHeader>
        <DialogTitle class="text-base font-semibold">编辑 SPU 信息</DialogTitle>
        <DialogDescription class="text-xs text-muted-foreground">
          {{ target?.spuCode }}（仅草稿或已下架商品支持编辑，修改核心字段将重置审核状态）
        </DialogDescription>
      </DialogHeader>

      <div class="space-y-3">
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">商品类目 *</label>
          <Select v-model="form.categoryId">
            <option v-for="cat in categories" :key="cat.id" :value="cat.id">
              {{ cat.name }} ({{ cat.categoryCode }})
            </option>
          </Select>
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">商品标题 *</label>
          <Input v-model="form.title" />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">副标题</label>
          <Input v-model="form.subtitle" />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">商品类型</label>
          <Select
            v-model="form.itemType"
            :options="[
              { label: '实物商品 (PHYSICAL)', value: 'PHYSICAL' },
              { label: '虚拟商品 (VIRTUAL)', value: 'VIRTUAL' },
            ]"
          />
        </div>
        <div class="space-y-1">
          <label class="text-xs font-medium text-foreground">运费模板</label>
          <Select v-model="form.shippingTemplateId">
            <option value="">不指定</option>
            <option v-for="tpl in shippingTemplates" :key="tpl.template.id" :value="tpl.template.id">
              {{ tpl.template.name }}
            </option>
          </Select>
        </div>
        <p
          v-if="editError"
          role="alert"
          class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
        >
          {{ editError }}
        </p>
      </div>

      <MediaPicker v-model="form.mainImageUrl" :api="api" aria-label="商品主图" />
      <DialogFooter>
        <Button type="button" variant="outline" @click="emit('update:open', false)">取消</Button>
        <IdempotentButton :action="handleEditSpu">保存修改</IdempotentButton>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
