<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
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
  Select,
  Textarea,
  toast,
} from '@ledgermall/ui'
import type { SpuDetailView, SpuView } from '@/api/adminClient'
import { getAdminApi } from '@/stores/auth'

const props = defineProps<{
  open: boolean
  target: SpuView | null
  initialDecision?: 'APPROVED' | 'REJECTED'
}>()

const emit = defineEmits<{
  'update:open': [value: boolean]
  audited: [detail: SpuDetailView]
}>()

const api = getAdminApi()
const auditError = ref('')
const form = reactive({
  decision: 'APPROVED' as 'APPROVED' | 'REJECTED',
  auditRemark: '',
  autoOnSale: true,
})

watch(
  () => [props.open, props.target, props.initialDecision] as const,
  ([isOpen, target, decision]) => {
    if (!isOpen || !target) return
    auditError.value = ''
    form.decision = decision ?? 'APPROVED'
    form.auditRemark = ''
    form.autoOnSale = true
  },
)

async function handleAuditSubmit() {
  if (!props.target) return
  auditError.value = ''
  if (form.decision === 'REJECTED' && !form.auditRemark.trim()) {
    auditError.value = '驳回商品审核必须填写驳回原因'
    return
  }
  try {
    const res = await api.auditSpu(props.target.id, {
      decision: form.decision,
      auditRemark: form.auditRemark.trim() || null,
      autoOnSale: form.autoOnSale,
    })
    toast.success(form.decision === 'APPROVED' ? '商品审核通过' : '商品审核已驳回')
    emit('update:open', false)
    emit('audited', res)
  } catch (error) {
    if (error instanceof ApiError) {
      auditError.value = `${error.errorCode ? `[${error.errorCode}] ` : ''}${error.message}`
      return
    }
    auditError.value = error instanceof Error ? error.message : '审核操作失败'
  }
}
</script>

<template>
  <Dialog :open="open" @update:open="emit('update:open', $event)">
    <DialogContent>
      <DialogHeader>
        <DialogTitle class="text-base font-semibold">商品合规审核</DialogTitle>
        <DialogDescription class="text-xs text-muted-foreground">
          SPU：{{ target?.title }} ({{ target?.spuCode }})
        </DialogDescription>
      </DialogHeader>

      <div class="space-y-4">
        <div class="space-y-1.5">
          <label class="text-xs font-medium text-foreground">审核结论</label>
          <Select
            v-model="form.decision"
            data-testid="audit-decision-select"
            :options="[
              { label: '审核通过 (APPROVED)', value: 'APPROVED' },
              { label: '驳回 (REJECTED)', value: 'REJECTED' },
            ]"
          />
        </div>

        <label v-if="form.decision === 'APPROVED'" class="flex items-center gap-2 text-sm text-foreground">
          <input v-model="form.autoOnSale" type="checkbox" class="size-4 rounded border-input">
          审核通过后立即自动上架（ON_SALE）
        </label>

        <div class="space-y-1.5">
          <label class="text-xs font-medium text-foreground">
            审核备注 / 驳回原因
            <span v-if="form.decision === 'REJECTED'" class="text-danger">*</span>
          </label>
          <Textarea
            v-model="form.auditRemark"
            placeholder="请填写审核意见，驳回时必填"
            data-testid="audit-remark-input"
          />
        </div>

        <p
          v-if="auditError"
          role="alert"
          class="rounded-lg border border-danger/30 bg-danger/10 px-3 py-2 text-xs text-danger"
        >
          {{ auditError }}
        </p>
      </div>

      <DialogFooter>
        <Button type="button" variant="outline" @click="emit('update:open', false)">取消</Button>
        <IdempotentButton
          :variant="form.decision === 'REJECTED' ? 'destructive' : 'default'"
          data-testid="audit-submit-btn"
          :action="handleAuditSubmit"
        >
          {{ form.decision === 'APPROVED' ? '确认通过' : '确认驳回' }}
        </IdempotentButton>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
