<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { AlertTriangle } from '@lucide/vue'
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
  toast,
} from '@ledgermall/ui'
import type { ItemType, ShippingTemplateDetailView, SpuDetailView, SpuView } from '@/api/merchantClient'
import { getMerchantApi } from '@/stores/auth'
import type { FlatCategoryOption } from './SpuCreateDialog.vue'

const props = defineProps<{
  open: boolean
  editingSpu: SpuView | null
  categoryOptions: readonly FlatCategoryOption[]
  shippingTemplates: readonly ShippingTemplateDetailView[]
}>()

const emit = defineEmits<{
  'update:open': [value: boolean]
  updated: [detail: SpuDetailView]
  'request-shipping-templates': []
}>()

const api = getMerchantApi()
const editError = ref('')
const form = reactive({
  categoryId: '',
  title: '',
  subtitle: '',
  mainImageUrl: '',
  itemType: 'PHYSICAL' as ItemType,
  shippingTemplateId: '',
  version: 0,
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

watch(
  () => [props.open, props.editingSpu] as const,
  ([isOpen, spu]) => {
    if (!isOpen || !spu) return
    form.categoryId = spu.categoryId
    form.title = spu.title
    form.subtitle = spu.subtitle ?? ''
    form.mainImageUrl = spu.mainImageUrl ?? ''
    form.itemType = spu.itemType
    form.shippingTemplateId = spu.shippingTemplateId ?? ''
    form.version = spu.version
    editError.value = ''
    if (props.shippingTemplates.length === 0) {
      emit('request-shipping-templates')
    }
  },
)

async function handleUpdateSpu() {
  if (!props.editingSpu) return
  editError.value = ''
  if (!form.title.trim() || !form.categoryId.trim()) {
    editError.value = '商品标题与类目不能为空'
    return
  }
  try {
    const updated = await api.updateSpu(props.editingSpu.id, {
      categoryId: form.categoryId.trim(),
      title: form.title.trim(),
      subtitle: form.subtitle.trim() || null,
      mainImageUrl: form.mainImageUrl || null,
      itemType: form.itemType,
      shippingTemplateId: form.shippingTemplateId.trim() || null,
      attributes: props.editingSpu.attributes ?? null,
      version: form.version,
    })
    toast.success(
      props.editingSpu.saleStatus === 'FORCE_OFF_SHELF'
        ? `商品 ${updated.spu.title} 已整改保存并重置为未提审（OFF_SALE），可重新提审`
        : `商品 ${updated.spu.title} 更新成功`,
    )
    emit('update:open', false)
    emit('updated', updated)
  } catch (error) {
    if (error instanceof ApiError) {
      editError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    editError.value = error instanceof Error ? error.message : '更新商品失败'
  }
}
</script>

<template>
  <Dialog :open="open" @update:open="emit('update:open', $event)">
    <DialogContent class="max-w-lg">
      <DialogHeader>
        <DialogTitle>
          {{ editingSpu?.saleStatus === 'FORCE_OFF_SHELF' ? '违规商品整改编辑' : '编辑商品信息' }}
        </DialogTitle>
        <DialogDescription>
          SPU：{{ editingSpu?.spuCode }} (v{{ form.version }})。保存修改后将重置为 OFF_SALE + 未提审，需重新提审发布。
        </DialogDescription>
      </DialogHeader>

      <div class="space-y-3">
        <div
          v-if="editingSpu?.saleStatus === 'FORCE_OFF_SHELF'"
          class="flex items-start gap-2 rounded-lg border border-danger/30 bg-danger/10 p-3 text-xs text-danger"
        >
          <AlertTriangle class="mt-0.5 size-4 shrink-0" />
          <div>
            <p class="font-semibold">该商品已被平台强制下架</p>
            <p class="mt-0.5">平台备注：{{ editingSpu.auditRemark || '请按合规规范整改标题与属性后重提审核' }}</p>
          </div>
        </div>

        <div class="space-y-1.5">
          <label class="text-xs font-medium text-foreground">商品标题 *</label>
          <Input v-model="form.title" data-testid="edit-spu-title" />
        </div>
        <div class="space-y-1.5">
          <label class="text-xs font-medium text-foreground">副标题</label>
          <Input v-model="form.subtitle" data-testid="edit-spu-subtitle" />
        </div>
        <div class="grid gap-3 sm:grid-cols-2">
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">类目 *</label>
            <Select
              v-if="categoryOptions.length > 0"
              v-model="form.categoryId"
              :options="categoryOptions.map((c) => ({ label: c.label, value: c.id }))"
            />
            <Input v-else v-model="form.categoryId" />
          </div>
          <div class="space-y-1.5">
            <label class="text-xs font-medium text-foreground">运费模板</label>
            <Select
              v-if="shippingTemplates.length > 0"
              v-model="form.shippingTemplateId"
              :options="shippingTemplateOptions"
            />
            <Input v-else v-model="form.shippingTemplateId" />
          </div>
        </div>
        <p v-if="editError" class="rounded-md bg-danger/10 px-3 py-2 text-xs text-danger">
          {{ editError }}
        </p>
      </div>

      <MediaPicker v-model="form.mainImageUrl" :api="api" aria-label="商品主图" />
      <DialogFooter>
        <Button type="button" variant="outline" @click="emit('update:open', false)">取消</Button>
        <IdempotentButton data-testid="edit-spu-submit" :action="handleUpdateSpu">
          保存修改
        </IdempotentButton>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
