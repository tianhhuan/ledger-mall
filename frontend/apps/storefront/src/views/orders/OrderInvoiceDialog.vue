<script setup lang="ts">
import { computed, reactive, ref, shallowRef, watch } from 'vue'
import { Download, FileText } from '@lucide/vue'
import {
  Button,
  Dialog,
  DialogContent,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  Input,
  MoneyText,
  StatusBadge,
  UtcDateTime,
  toast,
} from '@ledgermall/ui'
import type { InvoiceRequestView, InvoiceTitleType, InvoiceTitleView } from '@/api/storefrontClient'
import { getStorefrontApi } from '@/stores/auth'

const props = defineProps<{
  open: boolean
  orderNo: string
  invoicableCents: number
  existingInvoice: InvoiceRequestView | null
}>()

const emit = defineEmits<{
  'update:open': [value: boolean]
  submitted: []
}>()

const api = getStorefrontApi()
const submitting = ref(false)
const titles = shallowRef<InvoiceTitleView[]>([])
const selectedTitleId = ref('')
const buyerEmail = ref('')

const customForm = reactive<{
  titleType: InvoiceTitleType
  titleName: string
  taxNo: string
}>({
  titleType: 'ENTERPRISE',
  titleName: '',
  taxNo: '',
})

const canApplyNew = computed(
  () => !props.existingInvoice || props.existingInvoice.status === 'REJECTED' || props.existingInvoice.status === 'RED_FLUSHED',
)

watch(
  () => props.open,
  async (val) => {
    if (!val) return
    try {
      const list = await api.listInvoiceTitles()
      titles.value = list
      const def = list.find((t) => t.isDefault) ?? list[0]
      selectedTitleId.value = def ? def.id : ''
    } catch {
      titles.value = []
    }
  },
)

async function handleSubmit() {
  if (!props.orderNo) return
  if (props.invoicableCents <= 0) {
    toast.error('当前订单无可开票金额')
    return
  }
  if (!selectedTitleId.value && !customForm.titleName.trim()) {
    toast.error('请选择发票抬头或填写抬头名称')
    return
  }
  if (!selectedTitleId.value && customForm.titleType === 'ENTERPRISE' && !customForm.taxNo.trim()) {
    toast.error('企业抬头必须填写税号')
    return
  }
  submitting.value = true
  try {
    await api.applyInvoice({
      orderNo: props.orderNo,
      titleId: selectedTitleId.value || undefined,
      titleType: selectedTitleId.value ? undefined : customForm.titleType,
      titleName: selectedTitleId.value ? undefined : customForm.titleName.trim(),
      taxNo: selectedTitleId.value ? undefined : customForm.taxNo.trim() || undefined,
      buyerEmail: buyerEmail.value.trim() || undefined,
      amountCents: props.invoicableCents,
    })
    toast.success('开票申请已提交')
    emit('submitted')
    emit('update:open', false)
  } catch (error) {
    toast.error(error instanceof Error ? error.message : '申请开票失败')
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <Dialog :open="open" @update:open="emit('update:open', $event)">
    <DialogContent class="sm:max-w-lg">
      <DialogHeader>
        <DialogTitle class="flex items-center gap-2">
          <FileText class="h-4 w-4" />
          电子发票管理
        </DialogTitle>
      </DialogHeader>

      <div v-if="existingInvoice && !canApplyNew" class="space-y-3 py-2 text-sm">
        <div class="flex items-center justify-between rounded-lg border p-3">
          <span class="text-muted-foreground">发票状态</span>
          <StatusBadge :status="existingInvoice.status" />
        </div>
        <div class="space-y-1.5 rounded-lg border p-3 text-xs">
          <p><span class="text-muted-foreground">发票申请单号：</span>{{ existingInvoice.invoiceNo }}</p>
          <p><span class="text-muted-foreground">发票抬头：</span>{{ existingInvoice.titleName }}</p>
          <p v-if="existingInvoice.taxNo"><span class="text-muted-foreground">税号：</span>{{ existingInvoice.taxNo }}</p>
          <p>
            <span class="text-muted-foreground">开票金额：</span>
            <MoneyText :cents="existingInvoice.amountCents" />
          </p>
          <p v-if="existingInvoice.invoiceNumber">
            <span class="text-muted-foreground">发票号码：</span>
            {{ existingInvoice.invoiceCode ? existingInvoice.invoiceCode + ' / ' : '' }}{{ existingInvoice.invoiceNumber }}
          </p>
          <p v-if="existingInvoice.issuedAt">
            <span class="text-muted-foreground">开具时间：</span>
            <UtcDateTime :value="existingInvoice.issuedAt" />
          </p>
          <p v-if="existingInvoice.redInvoiceNumber" class="text-destructive">
            <span class="text-muted-foreground">红字发票号码：</span>{{ existingInvoice.redInvoiceNumber }}
          </p>
        </div>
        <div v-if="existingInvoice.pdfUrl" class="flex justify-end gap-2">
          <a
            :href="existingInvoice.pdfUrl"
            target="_blank"
            rel="noopener noreferrer"
            class="inline-flex items-center gap-1.5 rounded-md bg-primary px-3 py-2 text-xs font-medium text-primary-foreground"
          >
            <Download class="h-3.5 w-3.5" />
            下载电子发票 PDF
          </a>
        </div>
      </div>

      <div v-else class="space-y-3 py-2">
        <p v-if="existingInvoice?.rejectReason" class="rounded bg-destructive/10 p-2 text-xs text-destructive">
          上次申请被驳回：{{ existingInvoice.rejectReason }}
        </p>
        <div class="flex items-center justify-between rounded-md bg-muted/50 px-3 py-2 text-sm">
          <span class="text-muted-foreground">可开票金额</span>
          <MoneyText :cents="invoicableCents" class="font-semibold" />
        </div>

        <div v-if="titles.length > 0" class="space-y-1.5">
          <label class="block text-sm font-medium">选择发票抬头</label>
          <select
            v-model="selectedTitleId"
            class="w-full rounded-md border bg-background px-3 py-2 text-sm"
          >
            <option v-for="t in titles" :key="t.id" :value="t.id">
              [{{ t.titleType === 'ENTERPRISE' ? '企业' : '个人' }}] {{ t.titleName }}
              {{ t.taxNo ? `(${t.taxNo})` : '' }}
            </option>
            <option value="">临时填写新抬头</option>
          </select>
        </div>

        <div v-if="!selectedTitleId" class="space-y-2.5 rounded-md border p-3">
          <div class="flex gap-2">
            <Button
              type="button"
              size="sm"
              :variant="customForm.titleType === 'ENTERPRISE' ? 'default' : 'outline'"
              @click="customForm.titleType = 'ENTERPRISE'"
            >
              企业
            </Button>
            <Button
              type="button"
              size="sm"
              :variant="customForm.titleType === 'PERSONAL' ? 'default' : 'outline'"
              @click="customForm.titleType = 'PERSONAL'"
            >
              个人
            </Button>
          </div>
          <Input v-model="customForm.titleName" placeholder="抬头名称 *" />
          <Input
            v-if="customForm.titleType === 'ENTERPRISE'"
            v-model="customForm.taxNo"
            placeholder="企业税号 *"
          />
        </div>

        <div class="space-y-1.5">
          <label class="block text-sm font-medium">接收邮箱（选填）</label>
          <Input v-model="buyerEmail" type="email" placeholder="example@company.com" />
        </div>
      </div>

      <DialogFooter>
        <Button variant="outline" @click="emit('update:open', false)">关闭</Button>
        <Button v-if="canApplyNew" :disabled="submitting" @click="handleSubmit">提交开票申请</Button>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
